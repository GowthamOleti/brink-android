package club.cred.brink.wear

import org.junit.Assert.assertEquals
import org.junit.Test

class BrinkWatchSettingsTest {
    @Test fun connectionStateTakesPrecedenceOverCachedPhoneCapabilities() {
        assertEquals(BrinkWatchSyncAvailability.FindingPhone,
            BrinkWatchSyncAvailability.resolve(BrinkPhoneLink.Searching, true, true))
        for (link in listOf(BrinkPhoneLink.NoPhone, BrinkPhoneLink.Unreachable)) {
            assertEquals(BrinkWatchSyncAvailability.PhoneUnavailable,
                BrinkWatchSyncAvailability.resolve(link, true, true))
        }
    }

    @Test fun connectedPhoneWithoutPeerProtocolNeedsUpdate() {
        assertEquals(BrinkWatchSyncAvailability.PhoneIncompatible,
            BrinkWatchSyncAvailability.resolve(BrinkPhoneLink.Connected, false, true))
    }

    @Test fun connectedPhoneOnlyNeedsManualSyncWhenThereAreSavedEpisodes() {
        assertEquals(BrinkWatchSyncAvailability.NoSavedEpisodes,
            BrinkWatchSyncAvailability.resolve(BrinkPhoneLink.Connected, true, false))
        assertEquals(BrinkWatchSyncAvailability.Ready,
            BrinkWatchSyncAvailability.resolve(BrinkPhoneLink.Connected, true, true))
    }
}
