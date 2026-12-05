package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class BrinkStorefrontCountryTest {
    @Test fun networkCountryWinsOverSimAndLocale() {
        assertEquals("in", BrinkStorefrontCountry.resolve(network = "IN", sim = "us", locale = "US"))
    }

    @Test fun simThenLocaleFillInWhenTheNetworkIsUnknown() {
        assertEquals("gb", BrinkStorefrontCountry.resolve(network = "", sim = "gb", locale = "US"))
        assertEquals("de", BrinkStorefrontCountry.resolve(network = null, sim = " ", locale = "DE"))
    }

    @Test fun unservedOrMalformedHintsAreSkippedThenIndiaIsTheLastResort() {
        assertEquals("fr", BrinkStorefrontCountry.resolve(network = "aq", sim = "usa", locale = "FR"))
        assertEquals("in", BrinkStorefrontCountry.resolve(network = "ir", sim = null, locale = ""))
        assertEquals(BrinkStorefrontCountry.FALLBACK, BrinkStorefrontCountry.resolve(null, null, null))
    }

    @Test fun aChosenRegionStillWinsAndBlankFollowsTheHints() {
        assertEquals("jp", BrinkLibrarySettings(region = "jp").storefront(Locale.US, network = "in", sim = "in"))
        assertEquals("in", BrinkLibrarySettings().storefront(Locale.US, network = "in", sim = "us"))
        assertEquals("us", BrinkLibrarySettings().storefront(Locale.US, network = null, sim = null))
    }

    @Test fun everySettingsRegionIsAServedStorefront() {
        assertTrue(BrinkStorefrontCountry.supported.containsAll(BrinkRegions.codes))
        assertTrue(BrinkStorefrontCountry.supported.all { it.matches(Regex("[a-z]{2}")) })
    }
}
