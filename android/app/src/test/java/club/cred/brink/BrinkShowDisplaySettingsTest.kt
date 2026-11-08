package club.cred.brink

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrinkShowDisplaySettingsTest {
    @Test fun everyCombinationRoundTripsAndOldEmptySettingsUseDefaults() {
        for (sort in BrinkShowEpisodeSort.entries) for (grouping in BrinkShowEpisodeGrouping.entries) {
            val value = BrinkShowDisplaySettings(sort, grouping)
            assertEquals(value, BrinkShowDisplaySettingsCodec.decode(BrinkShowDisplaySettingsCodec.encode(value)))
        }
        assertEquals(BrinkShowDisplaySettings(), BrinkShowDisplaySettingsCodec.decode(JSONObject()))
        assertEquals(BrinkShowDisplaySettings(BrinkShowEpisodeSort.Oldest), BrinkShowDisplaySettingsCodec.decode(JSONObject().put("sort", "Oldest")))
    }

    @Test fun malformedKnownFieldsAndUnknownEnumValuesAreRejected() {
        for (key in listOf("sort", "grouping")) for (value in listOf<Any>(JSONObject.NULL, true, 1, JSONObject(), "unknown", "x".repeat(65))) {
            assertTrue("$key=$value", runCatching { BrinkShowDisplaySettingsCodec.decode(JSONObject().put(key, value)) }.isFailure)
        }
        // Unrelated future fields do not break additive compatibility.
        assertEquals(BrinkShowDisplaySettings(), BrinkShowDisplaySettingsCodec.decode(JSONObject().put("future", "value")))
    }
}
