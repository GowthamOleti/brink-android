package club.cred.brink

import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE
import androidx.work.NetworkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkDownloadNetworkedRunTest {
    @Test fun wifiOnlyFollowUpsWaitForUnmeteredNetworks() {
        assertEquals(NetworkType.UNMETERED, BrinkDownloadAutomation.networkedRunType(wifiOnly = true))
        assertEquals(NetworkType.CONNECTED, BrinkDownloadAutomation.networkedRunType(wifiOnly = false))
    }

    @Test fun backgroundRunsHandNetworkWorkToAConstrainedJob() {
        // Open app or playing service: sockets work, so download straight away.
        assertFalse(BrinkDownloadAutomation.needsNetworkedRun(true, networked = false, importance = IMPORTANCE_FOREGROUND))
        assertFalse(BrinkDownloadAutomation.needsNetworkedRun(true, networked = false, importance = IMPORTANCE_FOREGROUND_SERVICE))
        // A background job saw a validated network but DNS and connects failed on the Pixel 7.
        assertTrue(BrinkDownloadAutomation.needsNetworkedRun(true, networked = false, importance = IMPORTANCE_SERVICE))
        assertTrue(BrinkDownloadAutomation.needsNetworkedRun(true, networked = false, importance = IMPORTANCE_CACHED))
        // Offline or on mobile data with Wi-Fi-only downloads: wait for the right network instead of the next hour.
        assertTrue(BrinkDownloadAutomation.needsNetworkedRun(false, networked = false, importance = IMPORTANCE_FOREGROUND))
    }

    @Test fun aNetworkedRunNeverHandsOffAgain() {
        // Data Saver or a captive Wi-Fi leaves the follow-up without a usable network; it must end there.
        assertFalse(BrinkDownloadAutomation.needsNetworkedRun(false, networked = true, importance = IMPORTANCE_SERVICE))
        assertFalse(BrinkDownloadAutomation.needsNetworkedRun(true, networked = true, importance = IMPORTANCE_CACHED))
    }
}
