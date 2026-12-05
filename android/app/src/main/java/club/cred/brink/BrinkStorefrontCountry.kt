package club.cred.brink

import android.content.Context
import android.telephony.TelephonyManager
import java.util.Locale

/**
 * Picks the Apple directory storefront when the listener has not chosen a region. Every hint here works without
 * location permission. The mobile network's country (where the phone is now) comes first, then the SIM's, then the
 * locale's. A phone set to English (United States) in India now gets India's charts, not US charts. A hint Apple
 * Podcasts does not serve, or a blank one on Wi-Fi-only devices, is skipped.
 */
internal object BrinkStorefrontCountry {
    /** The previous fixed storefront, kept as the last resort. */
    const val FALLBACK = "in"

    /**
     * Countries Apple lists for Apple Podcasts (support.apple.com/118205). The codes are lowercase ISO 3166-1 alpha-2,
     * as the chart and search URLs take them.
     */
    val supported: Set<String> = setOf(
        // United States and Canada
        "us", "ca",
        // Latin America and the Caribbean
        "ai", "ag", "ar", "bs", "bb", "bz", "bm", "bo", "br", "vg", "ky", "cl", "co", "cr", "dm", "do", "ec", "sv", "gd",
        "gt", "gy", "hn", "jm", "mx", "ms", "ni", "pa", "py", "pe", "kn", "lc", "vc", "sr", "tt", "tc", "uy", "ve",
        // Europe, Russia and Central Asia
        "al", "at", "by", "be", "ba", "bg", "hr", "cy", "cz", "dk", "ee", "fi", "fr", "ge", "de", "gr", "hu", "is", "ie",
        "it", "kz", "xk", "kg", "lv", "lt", "lu", "mt", "md", "me", "nl", "mk", "no", "pl", "pt", "ro", "ru", "rs", "sk",
        "si", "es", "se", "ch", "tj", "tm", "ua", "gb", "uz",
        // Africa
        "dz", "ao", "bj", "bw", "bf", "cm", "cv", "td", "cd", "cg", "ci", "sz", "ga", "gh", "gm", "gw", "ke", "lr", "mg",
        "mw", "ml", "mr", "mu", "ma", "mz", "na", "ne", "ng", "rw", "st", "sn", "sc", "sl", "za", "tz", "tn", "ug", "zm",
        "zw",
        // Asia-Pacific
        "au", "bt", "bn", "kh", "cn", "fj", "hk", "in", "id", "jp", "la", "mo", "my", "mv", "fm", "mn", "mm", "nr", "np",
        "nz", "pk", "pw", "pg", "ph", "sg", "sb", "kr", "lk", "tw", "th", "to", "vu", "vn",
        // Middle East and Türkiye
        "af", "am", "az", "bh", "eg", "iq", "il", "jo", "kw", "lb", "ly", "om", "qa", "sa", "tr", "ae", "ye",
    )

    /** The first served storefront among the network, SIM and locale countries, else [FALLBACK]. */
    fun resolve(network: String?, sim: String?, locale: String?): String =
        sequenceOf(network, sim, locale).firstNotNullOfOrNull { storefront(it) } ?: FALLBACK

    /** A lowercase storefront for one country hint. Null when the hint is blank, malformed or not served. */
    fun storefront(country: String?): String? =
        country?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.length == 2 && it in supported }
}

/**
 * Telephony country hints for [BrinkStorefrontCountry]. Neither read needs a permission. They are read once per
 * process (the first settings store primes them on its worker), so search keystrokes never make a binder call.
 * Before priming, and in JVM tests, both are null and the locale decides.
 */
internal object BrinkDeviceCountry {
    private class Hints(val network: String?, val sim: String?)

    @Volatile private var hints: Hints? = null

    val network: String? get() = hints?.network
    val sim: String? get() = hints?.sim

    fun prime(context: Context) {
        if (hints != null) return
        val telephony = runCatching { context.applicationContext.getSystemService(TelephonyManager::class.java) }.getOrNull()
        // Each read is guarded alone: on devices without a radio or SIM, newer Android throws instead of returning "".
        hints = Hints(
            network = runCatching { telephony?.networkCountryIso }.getOrNull(),
            sim = runCatching { telephony?.simCountryIso }.getOrNull(),
        )
    }
}
