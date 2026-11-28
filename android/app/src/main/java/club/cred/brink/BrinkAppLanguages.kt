package club.cred.brink

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/** Android 13+ owns per-app locales; older phones use one device-local appearance preference. */
internal object BrinkAppLanguages {
    val tags = listOf("", "en", "ar", "ca", "de", "el", "en-GB", "es", "es-MX", "fr", "fr-CA", "it", "ja", "ko", "nb", "nl", "pt-BR", "ru", "sv", "zh", "zh-TW")
    private fun preferences(context: Context) = context.getSharedPreferences("brink-language", Context.MODE_PRIVATE)
    fun current(context: Context): String = if (Build.VERSION.SDK_INT >= 33)
        context.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags().substringBefore(',')
    else preferences(context).getString("tag", "").orEmpty()
    fun label(tag: String, deviceLanguageLabel: String): String = if (tag.isEmpty()) deviceLanguageLabel else Locale.forLanguageTag(tag).let { it.getDisplayName(it) }
    fun wrap(context: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return context
        val tag = preferences(context).getString("tag", "").orEmpty().takeIf { it in tags } ?: ""
        if (tag.isEmpty()) return context
        val configuration = Configuration(context.resources.configuration).apply { setLocales(LocaleList.forLanguageTags(tag)) }
        return context.createConfigurationContext(configuration)
    }
    fun apply(context: Context, tag: String) {
        require(tag in tags)
        if (Build.VERSION.SDK_INT >= 33) context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
        else {
            preferences(context).edit().putString("tag", tag).apply()
            generateSequence(context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()?.recreate()
        }
    }
}
