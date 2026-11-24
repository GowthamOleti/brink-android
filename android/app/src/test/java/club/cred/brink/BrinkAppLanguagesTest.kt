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

    @Test fun localeChangesSharedLabelsAndShortcutAliasesWithEnglishFallbackForNewCopy() {
        val french = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocales(LocaleList.forLanguageTags("fr")) })
        assertNotEquals(context.getString(R.string.brink_ui_downloads_d5fdc1), french.getString(R.string.brink_ui_downloads_d5fdc1))
        assertEquals(french.getString(R.string.brink_ui_downloads_d5fdc1), french.getString(R.string.brink_shortcut_downloads))
        assertEquals(french.getString(R.string.brink_ui_up_next_f9730e), french.getString(R.string.brink_shortcut_up_next))
        assertEquals(context.getString(R.string.brink_ui_widget_description), french.getString(R.string.brink_widget_description))
        assertEquals("Brink", french.getString(R.string.app_name))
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
