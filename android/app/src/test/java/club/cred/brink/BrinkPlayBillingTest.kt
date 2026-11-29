package club.cred.brink

import com.android.billingclient.api.BillingClient.ProductType
import com.android.billingclient.api.Purchase
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkPlayBillingTest {
    private val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val packageName = "com.brinkpod.app"

    @Test fun signedReceiptMustBelongToThisPackageAndCatalog() {
        val key = requireNotNull(brinkPlayPurchaseKey(Base64.getEncoder().encodeToString(keyPair.public.encoded)))
        val payload = receipt()
        val signature = sign(payload)

        assertTrue(requireNotNull(brinkVerifyPlayPurchase(key, packageName, Purchase(payload, signature))).active)
        assertNull(brinkVerifyPlayPurchase(key, "club.cred.brink", Purchase(payload, signature)))
        assertNull(brinkVerifyPlayPurchase(key, packageName, Purchase(payload.replace("token-1", "token-2"), signature)))
        val otherProduct = receipt(product = "unrelated")
        assertNull(brinkVerifyPlayPurchase(key, packageName, Purchase(otherProduct, sign(otherProduct))))
        assertNull(brinkPlayPurchaseKey("invalid-key"))
    }

    @Test fun verifiedPendingAndSuspendedPurchasesDoNotGrantAccess() {
        val pending = receipt(purchaseState = 4)
        val suspended = receipt(product = BRINK_PLUS_SUBSCRIPTION, suspended = true)
        val pendingPurchase = brinkVerifyPlayPurchase(keyPair.public, packageName, Purchase(pending, sign(pending)))
        val suspendedPurchase = brinkVerifyPlayPurchase(keyPair.public, packageName, Purchase(suspended, sign(suspended)))

        assertNotNull(pendingPurchase)
        assertFalse(requireNotNull(pendingPurchase).active)
        assertEquals(ProductType.SUBS, requireNotNull(suspendedPurchase).type)
        assertFalse(suspendedPurchase.active)
    }

    @Test fun checkoutRequiresVerifiedOwnershipAndNoExistingOrUnsettledPurchase() {
        val verified = BrinkPlayBillingState(configured = true, ownershipChecked = true)
        assertTrue(verified.canPurchase)
        assertFalse(verified.copy(ownershipChecked = false).canPurchase)
        assertFalse(verified.copy(active = true).canPurchase)
        assertFalse(verified.copy(pending = true).canPurchase)
        assertFalse(verified.copy(suspended = true).canPurchase)
        assertFalse(verified.copy(checkout = true).canPurchase)
    }

    private fun receipt(product: String = "brink_plus_lifetime", purchaseState: Int = 0, suspended: Boolean = false): String =
        """{"packageName":"$packageName","productId":"$product","purchaseToken":"token-1","purchaseState":$purchaseState,"suspended":$suspended}"""

    private fun sign(payload: String): String {
        val signature = Signature.getInstance("SHA1withRSA").apply {
            initSign(keyPair.private)
            update(payload.toByteArray(Charsets.UTF_8))
        }
        return Base64.getEncoder().encodeToString(signature.sign())
    }
}
