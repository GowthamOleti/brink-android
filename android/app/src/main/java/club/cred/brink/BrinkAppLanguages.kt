package club.cred.brink

import androidx.core.content.edit

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import org.xmlpull.v1.XmlPullParser
import java.util.Locale

/** Android 13+ owns per-app locales; older phones use one device-local appearance preference. */
internal object BrinkAppLanguages {
    private const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"
    @Volatile private var localeTags: List<String>? = null

    fun tags(context: Context): List<String> = localeTags ?: synchronized(this) {
        localeTags ?: context.resources.getXml(R.xml.brink_locales).use { parser ->
            buildList {
                while (parser.next() != XmlPullParser.END_DOCUMENT) {
                    if (parser.eventType == XmlPullParser.START_TAG && parser.name == "locale") {
                        parser.getAttributeValue(ANDROID_NAMESPACE, "name")?.let(::add)
                    }
                }
            }
        }.also { localeTags = it }
    }

    private fun preferences(context: Context) = context.getSharedPreferences("brink-language", Context.MODE_PRIVATE)

    fun current(context: Context): String {
        val tag = if (Build.VERSION.SDK_INT >= 33) {
            context.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags().substringBefore(',')
        } else {
            preferences(context).getString("tag", "").orEmpty()
        }
        return if (tag.isEmpty()) tag else Locale.forLanguageTag(tag).toLanguageTag()
    }

    fun label(tag: String, locale: Locale): String = when {
        tag == "zh" && locale.language == "zh" -> "简体中文"
        tag == "zh" && locale.language == "en" -> "Chinese (Simplified)"
        else -> Locale.forLanguageTag(tag).getDisplayName(locale)
    }

    fun nativeLabel(tag: String): String = when (tag) {
        // Older Android ICU data may only know the ISO code for these languages.
        "awa" -> "अवधी"
        "bho" -> "भोजपुरी"
        "brx" -> "बर’"
        "doi" -> "डोगरी"
        "fur" -> "Furlan"
        "kha" -> "Ka Ktien Khasi"
        "kok" -> "कोंकणी"
        "ks" -> "کٲشُر"
        "ks-Deva" -> "कॉशुर"
        "ltg" -> "Latgalīšu volūda"
        "lus" -> "Mizo ṭawng"
        "mai" -> "मैथिली"
        "mni-Beng" -> "মৈতৈলোন্"
        "mni-Mtei" -> "ꯃꯤꯇꯩ ꯂꯣꯟ"
        "new" -> "नेपाल भाषा"
        "rom" -> "Romani čhib"
        "sat" -> "ᱥᱟᱱᱛᱟᱲᱤ"
        "sd-Deva" -> "सिन्धी"
        "szl" -> "Ślōnskŏ gŏdka"
        "tcy" -> "ತುಳು"
        "yue" -> "廣東話"
        else -> label(tag, Locale.forLanguageTag(tag))
    }

    fun wrap(context: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return context
        val tag = current(context)
        if (tag.isEmpty() || tag !in tags(context)) return context
        val configuration = Configuration(context.resources.configuration).apply { setLocales(LocaleList.forLanguageTags(tag)) }
        return context.createConfigurationContext(configuration)
    }

    fun migrateLegacySelection(context: Context) {
        if (Build.VERSION.SDK_INT < 33) return
        val preferences = preferences(context)
        val tag = preferences.getString("tag", null) ?: return
        val manager = context.getSystemService(LocaleManager::class.java)
        if (tag.isNotEmpty() && tag in tags(context) && manager.applicationLocales.isEmpty) {
            manager.applicationLocales = LocaleList.forLanguageTags(tag)
        }
        preferences.edit { remove("tag") }
    }

    fun apply(context: Context, tag: String) {
        require(tag.isEmpty() || tag in tags(context))
        if (Build.VERSION.SDK_INT >= 33) context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
        else {
            preferences(context).edit { putString("tag", tag) }
            generateSequence(context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()?.recreate()
        }
    }
}
