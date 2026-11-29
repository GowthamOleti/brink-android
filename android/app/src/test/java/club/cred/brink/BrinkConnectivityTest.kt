package club.cred.brink

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, manifest = Config.NONE)
class BrinkConnectivityTest {
    @Test
    fun captiveNetworkAndHandoffFollowAndroidValidation() {
        val application = RuntimeEnvironment.getApplication()
        val manager = requireNotNull(application.getSystemService(ConnectivityManager::class.java))
        val shadow = shadowOf(manager)
        shadow.setActiveNetworkInfo(null)
        BrinkConnectivity.observe(application)
        val callback = shadow.networkCallbacks.single()
        assertEquals(false, BrinkConnectivity.online.value)

        val wifi = ShadowNetwork.newInstance(101)
        val cellular = ShadowNetwork.newInstance(102)
        val captive = ShadowNetworkCapabilities.newInstance()
        val validated = ShadowNetworkCapabilities.newInstance()
        shadowOf(validated).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

        callback.onCapabilitiesChanged(wifi, captive)
        assertEquals(false, BrinkConnectivity.online.value)
        callback.onCapabilitiesChanged(wifi, validated)
        assertEquals(true, BrinkConnectivity.online.value)
        callback.onCapabilitiesChanged(wifi, captive)
        assertEquals(false, BrinkConnectivity.online.value)
        callback.onCapabilitiesChanged(wifi, validated)
        assertEquals(true, BrinkConnectivity.online.value)
        callback.onCapabilitiesChanged(cellular, validated)
        callback.onLost(wifi)
        assertEquals(true, BrinkConnectivity.online.value)
        callback.onLost(cellular)
        assertEquals(false, BrinkConnectivity.online.value)
    }
}
