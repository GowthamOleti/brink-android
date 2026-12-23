package club.cred.brink

import android.app.Application
import android.content.IntentFilter
import android.os.Looper
import androidx.mediarouter.media.MediaRouteDescriptor
import androidx.mediarouter.media.MediaRouteProvider
import androidx.mediarouter.media.MediaRouteProviderDescriptor
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkCastRouteTest {
    @Test fun controlDialogRequiresAnEnabledCastRouteForThisReceiver() {
        val category = CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
        val selector = MediaRouteSelector.Builder().addControlCategory(category).build()
        val context = RuntimeEnvironment.getApplication()
        val router = MediaRouter.getInstance(context)
        assertFalse(BrinkCast.controlsSelectedReceiver(router.defaultRoute, selector))
        val provider = object : MediaRouteProvider(context) {}
        fun route(name: String, receiverCategory: String, enabled: Boolean = true) =
            MediaRouteDescriptor.Builder(name, name).addControlFilter(IntentFilter().apply {
                addCategory(receiverCategory)
            }).setEnabled(enabled).build()

        try {
            router.addProvider(provider)
            provider.descriptor = MediaRouteProviderDescriptor.Builder()
                .addRoute(route("Brink receiver", category))
                .addRoute(route("Other receiver", CastMediaControlIntent.categoryForCast("12345678")))
                .addRoute(route("Unavailable Brink receiver", category, enabled = false))
                .build()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val routes = router.routes.associateBy { it.name }
            assertTrue(BrinkCast.controlsSelectedReceiver(routes.getValue("Brink receiver"), selector))
            assertFalse(BrinkCast.controlsSelectedReceiver(routes.getValue("Other receiver"), selector))
            assertFalse(BrinkCast.controlsSelectedReceiver(routes.getValue("Unavailable Brink receiver"), selector))
        } finally {
            router.removeProvider(provider)
        }
    }
}
