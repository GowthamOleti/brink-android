package club.cred.brink

import android.app.Application
import android.content.res.Configuration
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkSharedLocalizationTest {
    @Test fun sharedActionsResolveInTheSelectedLanguage() {
        val english = locale("en")
        for (tag in listOf("de", "ar", "ja")) {
            val localized = locale(tag)
            assertNotEquals(english.getString(R.string.brink_ask_retry), localized.getString(R.string.brink_ask_retry))
            assertEquals(localized.getString(R.string.brink_ui_retry_942087), localized.getString(R.string.brink_ask_retry))
            assertEquals(localized.getString(R.string.brink_local_network_allow), localized.getString(R.string.brink_room_permission))
        }
    }

    @Test fun aliasesPreserveStringAndNumberArguments() {
        for (tag in listOf("en", "de", "ar", "ja")) {
            val localized = locale(tag)
            val queue = "Morning"
            assertEquals(localized.getString(R.string.brink_label_delete, queue), localized.getString(R.string.brink_queue_delete, queue))
            assertEquals(localized.getString(R.string.brink_bedtime_preset, 17), localized.getString(R.string.brink_commute_minutes, 17))
            assertEquals(localized.getString(R.string.brink_bedtime_preset, 17), localized.getString(R.string.brink_queue_minutes, 17))
        }
    }

    @Test fun localizedAlarmConflictFormatsBothArguments() {
        val english = locale("en").getString(R.string.brink_alarm_conflict_detail, "QA show", "21:40")
        for (tag in listOf("es", "es-MX", "es-419", "fr", "fr-CA")) {
            val text = locale(tag).getString(R.string.brink_alarm_conflict_detail, "QA show", "21:40")
            assertNotEquals(english, text)
            assertTrue(text.contains("QA show"))
            assertTrue(text.contains("21:40"))
        }
    }

    private fun locale(tag: String): android.content.Context {
        val app = RuntimeEnvironment.getApplication()
        val configuration = Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
        return app.createConfigurationContext(configuration)
    }
}
