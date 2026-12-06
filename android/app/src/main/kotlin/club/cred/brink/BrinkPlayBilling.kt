package club.cred.brink

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewModelScope
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClient.ProductType
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.acknowledgePurchase
import com.android.billingclient.api.queryProductDetails
import com.android.billingclient.api.queryPurchasesAsync
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

internal enum class BrinkPlusPlan(
    @StringRes val label: Int,
    @StringRes val cadence: Int,
    @StringRes val disclosure: Int,
    val basePlan: String? = null,
    val period: String? = null,
) {
    Monthly(R.string.brink_plus_monthly, R.string.brink_plus_billed_monthly, R.string.brink_plus_monthly_disclosure, "monthly", "P1M"),
    Yearly(R.string.brink_plus_yearly, R.string.brink_plus_billed_yearly, R.string.brink_plus_yearly_disclosure, "yearly", "P1Y"),
    Lifetime(R.string.brink_plus_lifetime, R.string.brink_plus_billed_once, R.string.brink_plus_lifetime_disclosure);

    val productId: String get() = if (basePlan == null) BRINK_PLUS_LIFETIME else BRINK_PLUS_SUBSCRIPTION
    val productType: String get() = if (basePlan == null) ProductType.INAPP else ProductType.SUBS
}

internal const val BRINK_PLUS_SUBSCRIPTION = "brink_plus"
private const val BRINK_PLUS_LIFETIME = "brink_plus_lifetime"
private const val BRINK_PLUS_BUY_OPTION = "buy"
private val brinkPlusProductTypes = listOf(ProductType.SUBS, ProductType.INAPP)

internal data class BrinkPlayBillingState(
    val configured: Boolean,
    val prices: Map<BrinkPlusPlan, String> = emptyMap(),
    val refreshing: Boolean = false,
    val checkout: Boolean = false,
    val ownershipChecked: Boolean = false,
    val active: Boolean = false,
    val hasSubscription: Boolean = false,
    val suspended: Boolean = false,
    val pending: Boolean = false,
    @StringRes val message: Int? = null,
) {
    val canPurchase: Boolean get() = configured && ownershipChecked && !active && !pending && !suspended && !refreshing && !checkout
}

internal class BrinkPlayBillingViewModel(application: Application) : AndroidViewModel(application) {
    private val packageName = application.packageName
    private val publicKey = brinkPlayPurchaseKey(BuildConfig.PLAY_BILLING_PUBLIC_KEY)
    private val operations = Mutex()
    private val ownership = mutableMapOf<String, List<BrinkPlayPurchase>>()
    private val mutableState = MutableStateFlow(BrinkPlayBillingState(configured = publicKey != null))
    val state = mutableState.asStateFlow()
    private var client: BillingClient? = null
    private var checkoutRecovery: Job? = null

    fun refresh(restore: Boolean = false) {
        if (publicKey == null || mutableState.value.refreshing) return
        mutableState.value = mutableState.value.copy(refreshing = true, ownershipChecked = false,
            message = if (restore) null else mutableState.value.message)
        viewModelScope.launch {
            operations.withLock {
                val billing = connection()
                if (billing == null) {
                    mutableState.value = mutableState.value.copy(refreshing = false, prices = emptyMap(),
                        message = R.string.brink_plus_play_unavailable)
                    return@withLock
                }
                val checked = refreshOwnership(billing, afterRestore = restore)
                val offers = brinkPlusProductTypes.flatMap { fetchOffers(billing, it) }
                val status = mutableState.value
                mutableState.value = status.copy(
                    refreshing = false,
                    prices = offers.associate { it.plan to it.price },
                    message = when {
                        !checked -> R.string.brink_plus_check_failed
                        restore && status.active -> R.string.brink_plus_restored
                        restore && !status.pending && !status.suspended -> R.string.brink_plus_no_purchase
                        else -> null
                    },
                )
            }
        }
    }

    fun purchase(activity: ComponentActivity, plan: BrinkPlusPlan, canPresent: () -> Boolean) {
        val before = mutableState.value
        val displayedPrice = before.prices[plan] ?: return
        if (!before.canPurchase) return
        mutableState.value = before.copy(checkout = true, message = null)
        viewModelScope.launch {
            operations.withLock {
                val billing = connection()
                val checked = billing != null && refreshOwnership(billing)
                val status = mutableState.value
                if (!checked || status.active || status.pending || status.suspended) {
                    mutableState.value = status.copy(checkout = false,
                        message = R.string.brink_plus_check_failed.takeUnless { checked })
                    return@withLock
                }
                val current = fetchOffers(checkNotNull(billing), plan.productType)
                val offer = current.firstOrNull { it.plan == plan }
                if (offer?.price != displayedPrice) {
                    val prices = status.prices.filterKeys { it.productType != plan.productType } +
                        current.associate { it.plan to it.price }
                    mutableState.value = mutableState.value.copy(prices = prices, checkout = false,
                        message = R.string.brink_plus_price_changed)
                    return@withLock
                }
                if (activity.isFinishing || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !canPresent()) {
                    mutableState.value = mutableState.value.copy(checkout = false)
                    return@withLock
                }
                val params = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(offer.details).setOfferToken(offer.token).build(),
                )).build()
                val code = billing.launchBillingFlow(activity, params).responseCode
                if (code != BillingResponseCode.OK) {
                    finishCheckout(billing, code, emptyList())
                } else {
                    // The store normally delivers a callback. Reconcile if it disappears without one.
                    checkoutRecovery = viewModelScope.launch {
                        delay(120_000)
                        operations.withLock {
                            val checkedAfterCheckout = refreshOwnership(billing)
                            mutableState.value = mutableState.value.copy(checkout = false,
                                message = R.string.brink_plus_check_failed.takeUnless { checkedAfterCheckout })
                        }
                    }
                }
            }
        }
    }

    private suspend fun connection(): BillingClient? {
        val existing = client ?: BillingClient.newBuilder(getApplication<Application>())
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
            .enableAutoServiceReconnection()
            .setListener { result, purchases ->
                viewModelScope.launch {
                    operations.withLock {
                        client?.let { finishCheckout(it, result.responseCode, purchases.orEmpty()) }
                    }
                }
            }
            .build()
            .also { client = it }
        if (existing.isReady) return existing

        val result = suspendCancellableCoroutine<BillingResult> { continuation ->
            existing.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) { continuation.resume(result) }
                // Auto-reconnection handles later requests after setup.
                override fun onBillingServiceDisconnected() = Unit
            })
        }
        return existing.takeIf { result.responseCode == BillingResponseCode.OK }
    }

    private suspend fun fetchOffers(billing: BillingClient, type: String): List<BrinkPlayOffer> {
        val plans = BrinkPlusPlan.entries.filter { it.productType == type }
        val products = plans.map { it.productId }.distinct().map { id ->
            QueryProductDetailsParams.Product.newBuilder().setProductId(id).setProductType(type).build()
        }
        val result = billing.queryProductDetails(QueryProductDetailsParams.newBuilder().setProductList(products).build())
        if (result.billingResult.responseCode != BillingResponseCode.OK) return emptyList()
        return plans.mapNotNull { plan ->
            result.productDetailsList?.firstOrNull { it.productId == plan.productId }?.let { brinkPlayOffer(plan, it) }
        }
    }

    private suspend fun refreshOwnership(billing: BillingClient, afterRestore: Boolean = false): Boolean {
        var checked = true
        val verified = mutableListOf<BrinkPlayPurchase>()
        for (type in brinkPlusProductTypes) {
            val request = QueryPurchasesParams.newBuilder().setProductType(type)
            if (type == ProductType.SUBS) request.includeSuspendedSubscriptions(true)
            val result = billing.queryPurchasesAsync(request.build())
            if (result.billingResult.responseCode != BillingResponseCode.OK) {
                checked = false
                continue
            }
            val product = if (type == ProductType.SUBS) BRINK_PLUS_SUBSCRIPTION else BRINK_PLUS_LIFETIME
            val matches = result.purchasesList.filter { product in it.products }
            val purchases = verify(matches)
            if (matches.size != purchases.size) checked = false else ownership[type] = purchases
            verified += purchases
        }
        publishOwnership(checked)
        acknowledge(billing, verified)
        if (checked) reportPurchases(verified, afterRestore)
        return checked
    }

    private suspend fun finishCheckout(billing: BillingClient, code: Int, purchases: List<Purchase>) {
        checkoutRecovery?.cancel()
        checkoutRecovery = null
        val message = when (code) {
            BillingResponseCode.OK -> {
                val verified = verify(purchases)
                if (verified.isEmpty()) {
                    if (purchases.isEmpty()) refreshOwnership(billing)
                    R.string.brink_plus_check_failed.takeUnless { mutableState.value.active || mutableState.value.pending }
                } else {
                    // Grant access before acknowledgement. Later successful Play queries reconcile revocations.
                    for ((type, updated) in verified.groupBy { it.type }) {
                        val tokens = updated.map { it.receipt.purchaseToken }.toSet()
                        ownership[type] = ownership[type].orEmpty().filterNot { it.receipt.purchaseToken in tokens } + updated
                    }
                    publishOwnership(mutableState.value.ownershipChecked)
                    acknowledge(billing, verified)
                    reportPurchases(ownership.values.flatten())
                    null
                }
            }
            BillingResponseCode.ITEM_ALREADY_OWNED ->
                R.string.brink_plus_already_owned.also { refreshOwnership(billing) }
            BillingResponseCode.USER_CANCELED -> null
            else -> R.string.brink_plus_checkout_failed
        }
        mutableState.value = mutableState.value.copy(checkout = false, message = message)
    }

    private suspend fun verify(purchases: List<Purchase>): List<BrinkPlayPurchase> = withContext(Dispatchers.Default) {
        val key = publicKey ?: return@withContext emptyList()
        purchases.mapNotNull { brinkVerifyPlayPurchase(key, packageName, it) }
    }

    private fun publishOwnership(checked: Boolean) {
        val records = ownership.values.flatten()
        mutableState.value = mutableState.value.copy(
            ownershipChecked = checked,
            active = records.any { it.active },
            hasSubscription = records.any { it.type == ProductType.SUBS && it.purchased },
            suspended = records.any { it.purchased && it.receipt.isSuspended },
            pending = records.any { it.receipt.purchaseState == Purchase.PurchaseState.PENDING },
        )
        BrinkPlusAccess.reportPlay(mutableState.value.active, checked)
    }

    private suspend fun acknowledge(billing: BillingClient, purchases: List<BrinkPlayPurchase>) {
        // Play queries on resume and Restore Purchases retry any acknowledgement that failed.
        for (purchase in purchases.distinctBy { it.receipt.purchaseToken }) {
            if (!purchase.active || purchase.receipt.isAcknowledged) continue
            val params = AcknowledgePurchaseParams.newBuilder().setPurchaseToken(purchase.receipt.purchaseToken).build()
            when (billing.acknowledgePurchase(params).responseCode) {
                BillingResponseCode.NETWORK_ERROR, BillingResponseCode.SERVICE_DISCONNECTED,
                BillingResponseCode.SERVICE_UNAVAILABLE -> {
                    delay(500)
                    billing.acknowledgePurchase(params)
                }
            }
        }
    }

    private fun reportPurchases(purchases: List<BrinkPlayPurchase>, afterRestore: Boolean = false) {
        if (BuildConfig.REVENUECAT_GOOGLE_PUBLIC_SDK_KEY.isEmpty()) return
        val tokens = purchases.asSequence().filter { it.active }.map { it.receipt.purchaseToken }.toSet()
        if (tokens.isEmpty()) return
        viewModelScope.launch(Dispatchers.Main) {
            BrinkRevenueCatObserver.sync(getApplication(), tokens, afterRestore)
        }
    }

    override fun onCleared() { client?.endConnection() }
}

internal data class BrinkPlayPurchase(val type: String, val receipt: Purchase) {
    val purchased: Boolean get() = receipt.purchaseState == Purchase.PurchaseState.PURCHASED
    val active: Boolean get() = purchased && !receipt.isSuspended
}

private data class BrinkPlayOffer(
    val plan: BrinkPlusPlan,
    val price: String,
    val details: ProductDetails,
    val token: String,
)

private fun brinkPlayOffer(plan: BrinkPlusPlan, details: ProductDetails): BrinkPlayOffer? {
    if (plan.basePlan == null) {
        val offer = details.oneTimePurchaseOfferDetailsList?.firstOrNull {
            it.purchaseOptionId == BRINK_PLUS_BUY_OPTION && it.offerId == null &&
                it.rentalDetails == null && it.preorderDetails == null
        } ?: return null
        val token = offer.offerToken ?: return null
        return BrinkPlayOffer(plan, offer.formattedPrice, details, token)
    }
    val offer = details.subscriptionOfferDetails?.firstOrNull {
        it.basePlanId == plan.basePlan && it.offerId == null && it.installmentPlanDetails == null
    } ?: return null
    val price = offer.pricingPhases.pricingPhaseList.singleOrNull()?.takeIf {
        it.billingPeriod == plan.period && it.recurrenceMode == ProductDetails.RecurrenceMode.INFINITE_RECURRING
    } ?: return null
    return BrinkPlayOffer(plan, price.formattedPrice, details, offer.offerToken)
}

internal fun brinkPlayPurchaseKey(encoded: String): PublicKey? = encoded.takeIf(String::isNotEmpty)?.let {
    runCatching { KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(it))) }.getOrNull()
}

internal fun brinkVerifyPlayPurchase(key: PublicKey, packageName: String, purchase: Purchase): BrinkPlayPurchase? {
    val type = when (purchase.products.singleOrNull()) {
        BRINK_PLUS_SUBSCRIPTION -> ProductType.SUBS
        BRINK_PLUS_LIFETIME -> ProductType.INAPP
        else -> return null
    }
    if (purchase.packageName != packageName || purchase.purchaseToken.isBlank()) return null
    if (purchase.purchaseState != Purchase.PurchaseState.PURCHASED && purchase.purchaseState != Purchase.PurchaseState.PENDING) return null
    val signatureMatches = runCatching {
        Signature.getInstance("SHA1withRSA").run {
            initVerify(key)
            update(purchase.originalJson.toByteArray(Charsets.UTF_8))
            verify(Base64.getDecoder().decode(purchase.signature))
        }
    }.getOrDefault(false)
    return if (signatureMatches) BrinkPlayPurchase(type, purchase) else null
}
