package club.cred.brink

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkAppLanguagesTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    @Before fun clearLanguage() { context.getSharedPreferences("brink-language", Context.MODE_PRIVATE).edit().clear().commit() }

    @Test fun onboardingFollowsDeviceLanguageWithoutSavingAnOverride() {
        fun device(tag: String) = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocales(LocaleList.forLanguageTags(tag)) }
        )
        val english = device("en-US")
        for (tag in listOf("te-IN", "hi-IN")) {
            val system = device(tag)
            val launch = BrinkAppLanguages.wrap(system)
            assertEquals("", BrinkAppLanguages.current(launch))
            for (label in listOf(R.string.brink_design_welcome_detail, R.string.brink_onboarding_topics)) {
                assertEquals(system.getString(label), launch.getString(label))
                assertNotEquals(english.getString(label), launch.getString(label))
            }
        }
    }

    @Test fun localeChangesSharedLabelsAndShortcutAndWidgetAliases() {
        val french = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocales(LocaleList.forLanguageTags("fr")) })
        assertNotEquals(context.getString(R.string.brink_ui_downloads_d5fdc1), french.getString(R.string.brink_ui_downloads_d5fdc1))
        assertEquals(french.getString(R.string.brink_ui_downloads_d5fdc1), french.getString(R.string.brink_shortcut_downloads))
        assertEquals(french.getString(R.string.brink_ui_up_next_f9730e), french.getString(R.string.brink_shortcut_up_next))
        assertNotEquals(context.getString(R.string.brink_ui_widget_description), french.getString(R.string.brink_ui_widget_description))
        assertEquals(french.getString(R.string.brink_ui_widget_description), french.getString(R.string.brink_widget_description))
        assertEquals("Brink", french.getString(R.string.app_name))
    }

    @Test fun launchLocalesAreSelectableOnOlderPhones() {
        val tags = BrinkAppLanguages.tags(context)
        assertTrue(tags.map { it.substringBefore('-') }.distinct().size >= 40)
        assertTrue(tags.containsAll(listOf("brx", "hi", "ja", "ks", "te", "yue", "zh-CN", "zh-HK", "zh-TW")))
        BrinkAppLanguages.apply(context, "zh-HK")
        val localized = BrinkAppLanguages.wrap(context)
        assertEquals("zh-HK", localized.resources.configuration.locales[0].toLanguageTag())
        assertNotEquals(context.getString(R.string.brink_search_languages), localized.getString(R.string.brink_search_languages))
    }

    @Test fun olderPhonesPersistTheSelectionAndCanReturnToTheDeviceLocale() {
        BrinkAppLanguages.apply(context, "fr")
        assertEquals("fr", BrinkAppLanguages.current(context))
        assertEquals("fr", BrinkAppLanguages.wrap(context).resources.configuration.locales[0].language)
        assertTrue(runCatching { BrinkAppLanguages.apply(context, "unsupported") }.isFailure)
        assertEquals("fr", BrinkAppLanguages.current(context))
        BrinkAppLanguages.apply(context, "")
        assertSame(context, BrinkAppLanguages.wrap(context))
    }

    @Test fun knownApplicationLabelsResolveButArbitraryPublisherTextIsPreserved() {
        val french = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocales(LocaleList.forLanguageTags("fr")) })
        assertEquals(french.getString(R.string.brink_ui_downloads_d5fdc1), brinkUiLabel(french, "Downloads"))
        assertEquals("Publisher's search episode", brinkUiLabel(french, "Publisher's search episode"))
    }
}
