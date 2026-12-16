package club.cred.brink

import kotlinx.coroutines.delay

/** An opt-in deadline in this Play artifact only. Store entitlements are never created or changed. */
internal object BrinkClosedBeta {
    val enabled: Boolean get() = BuildConfig.CLOSED_BETA_UNTIL_MS != 0L
    fun expired(now: Long = System.currentTimeMillis()): Boolean =
        hasExpired(BuildConfig.CLOSED_BETA_UNTIL_MS, now)

    suspend fun awaitExpiry() {
        if (!enabled) return
        while (!expired()) delay((BuildConfig.CLOSED_BETA_UNTIL_MS - System.currentTimeMillis()).coerceIn(1L, 60_000L))
    }

    fun hasExpired(until: Long, now: Long): Boolean = until > 0L && now >= until
}
