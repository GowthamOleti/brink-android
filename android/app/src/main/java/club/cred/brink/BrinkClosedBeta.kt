package club.cred.brink

import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** An opt-in deadline in this Play artifact only. Store entitlements are never created or changed. */
internal object BrinkClosedBeta {
    val enabled: Boolean get() = BuildConfig.CLOSED_BETA_UNTIL_MS != 0L
    fun expired(now: Long = System.currentTimeMillis()): Boolean =
        hasExpired(BuildConfig.CLOSED_BETA_UNTIL_MS, now)

    fun expiryInIndia(locale: Locale, until: Long = BuildConfig.CLOSED_BETA_UNTIL_MS): String =
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(locale)
            .withZone(ZoneId.of("Asia/Kolkata"))
            .format(Instant.ofEpochMilli(until))

    suspend fun awaitExpiry() {
        if (!enabled) return
        while (!expired()) delay((BuildConfig.CLOSED_BETA_UNTIL_MS - System.currentTimeMillis()).coerceIn(1L, 60_000L))
    }

    fun hasExpired(until: Long, now: Long): Boolean = until > 0L && now >= until
}
