package club.cred.brink

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

/**
 * A snackbar message kept as a resource and resolved when it is shown, so it follows the app language (including an
 * in-app language change on Android 12 and lower, where the application context keeps its start-up locale).
 * Parts are joined with " · ", for messages such as "3 downloads updated · protected downloads kept". An argument that is
 * itself a [Part] is resolved first, so a sentence can hold counted phrases ("imported: 3 shows, 2 playlists and 1 bookmark").
 */
data class BrinkNotice(val parts: List<Part>, val action: Action? = null) {
    /** One snackbar button, such as "Manage"; [run] is called on the main thread if the listener taps it. */
    class Action(@StringRes val label: Int, val run: () -> Unit)
    fun withAction(@StringRes label: Int, run: () -> Unit) = copy(action = Action(label, run))
    sealed interface Part {
        fun resolve(context: Context): String
    }
    data class Text(@StringRes val text: Int, val args: List<Any> = emptyList()) : Part {
        override fun resolve(context: Context): String = context.getString(text, *args.resolved(context))
    }
    data class Plural(@PluralsRes val plural: Int, val quantity: Int, val args: List<Any> = listOf(quantity)) : Part {
        override fun resolve(context: Context): String = context.resources.getQuantityString(plural, quantity, *args.resolved(context))
    }
    fun resolve(context: Context): String = parts.joinToString(" · ") { it.resolve(context) }

    companion object {
        fun text(@StringRes text: Int, vararg args: Any) = BrinkNotice(listOf(Text(text, args.toList())))
        fun plural(@PluralsRes plural: Int, quantity: Int, vararg args: Any) =
            BrinkNotice(listOf(Plural(plural, quantity, if (args.isEmpty()) listOf(quantity) else args.toList())))
    }
    /** A null [other] adds nothing, for optional clauses: `done + skipped.takeIf { count > 0 }`. */
    operator fun plus(other: BrinkNotice?) = if (other == null) this else BrinkNotice(parts + other.parts, action ?: other.action)
}

private fun List<Any>.resolved(context: Context): Array<Any> = Array(size) { (this[it] as? BrinkNotice.Part)?.resolve(context) ?: this[it] }

/**
 * A failure the listener reads (a snackbar, a settings row, a car screen). [notice] resolves in the app language when it
 * is shown. [BrinkUserFailure] leaves [Throwable.message] null, so a site that only reads the message shows its own
 * fallback resource; other failures may keep an English message for logs only.
 */
internal interface BrinkLocalizedFailure { val notice: BrinkNotice }

internal open class BrinkUserFailure(override val notice: BrinkNotice, cause: Throwable? = null) :
    IllegalStateException(null as String?, cause), BrinkLocalizedFailure {
    constructor(@StringRes text: Int, vararg args: Any) : this(BrinkNotice.text(text, *args))
}

/** [BrinkUserFailure] for argument checks, where callers tell a bad request apart from a failed one. */
internal class BrinkUserArgumentFailure(override val notice: BrinkNotice) : IllegalArgumentException(null as String?), BrinkLocalizedFailure {
    constructor(@StringRes text: Int, vararg args: Any) : this(BrinkNotice.text(text, *args))
}

/** [check] with a listener-facing [text]. */
@OptIn(kotlin.contracts.ExperimentalContracts::class)
internal inline fun brinkCheck(value: Boolean, @StringRes text: Int, vararg args: Any) {
    kotlin.contracts.contract { returns() implies value }
    if (!value) throw BrinkUserFailure(text, *args)
}

/** [require] with a listener-facing [text]. */
@OptIn(kotlin.contracts.ExperimentalContracts::class)
internal inline fun brinkRequire(value: Boolean, @StringRes text: Int, vararg args: Any) {
    kotlin.contracts.contract { returns() implies value }
    if (!value) throw BrinkUserArgumentFailure(text, *args)
}

/** [error] with a listener-facing [text]. */
internal fun brinkFail(@StringRes text: Int, vararg args: Any): Nothing = throw BrinkUserFailure(text, *args)

/** The listener-facing notice of this failure or one of its causes, if it has one. */
internal fun Throwable.brinkNotice(): BrinkNotice? =
    generateSequence(this) { it.cause }.take(8).firstNotNullOfOrNull { (it as? BrinkLocalizedFailure)?.notice }

/**
 * The text to show for this failure: its notice in the app language, else null so the caller shows its own fallback
 * resource. [Throwable.message] is never shown: it is English (or a Kotlin built-in such as "Check failed.") and kept
 * for logs only.
 */
internal fun Throwable.userMessage(context: Context): String? = brinkNotice()?.resolve(context)

/**
 * Text kept in preferences and shown later (a backup problem). A notice is stored by resource name, so it reads in the
 * language in use when it is shown, and still resolves after an app update. Other text is kept as written.
 */
internal object BrinkStoredText {
    private const val PREFIX = "notice:"

    fun encode(context: Context, notice: BrinkNotice): String = PREFIX + org.json.JSONArray().apply {
        notice.parts.forEach { put(part(context, it)) }
    }

    fun resolve(context: Context, stored: String?): String? {
        if (stored == null || !stored.startsWith(PREFIX)) return stored
        return runCatching {
            val parts = org.json.JSONArray(stored.removePrefix(PREFIX))
            BrinkNotice(List(parts.length()) { part(context, parts.getJSONObject(it)) }).resolve(context)
        }.getOrNull()
    }

    private fun part(context: Context, part: BrinkNotice.Part): org.json.JSONObject = when (part) {
        is BrinkNotice.Text -> org.json.JSONObject().put("s", context.resources.getResourceEntryName(part.text)).put("a", args(context, part.args))
        is BrinkNotice.Plural -> org.json.JSONObject().put("p", context.resources.getResourceEntryName(part.plural))
            .put("q", part.quantity).put("a", args(context, part.args))
        else -> org.json.JSONObject().put("t", part.resolve(context))
    }

    private fun args(context: Context, args: List<Any>) = org.json.JSONArray().apply {
        args.forEach { put(if (it is BrinkNotice.Part) part(context, it) else it) }
    }

    @android.annotation.SuppressLint("DiscouragedApi")
    private fun part(context: Context, json: org.json.JSONObject): BrinkNotice.Part {
        fun id(name: String, type: String) = context.resources.getIdentifier(name, type, context.packageName).also { require(it != 0) }
        val raw = json.optJSONArray("a") ?: org.json.JSONArray()
        val args = List(raw.length()) { index -> (raw.get(index) as? org.json.JSONObject)?.let { part(context, it) } ?: raw.get(index) }
        return when {
            json.has("s") -> BrinkNotice.Text(id(json.getString("s"), "string"), args)
            json.has("p") -> BrinkNotice.Plural(id(json.getString("p"), "plurals"), json.getInt("q"), args)
            else -> Verbatim(json.getString("t"))
        }
    }

    private data class Verbatim(val text: String) : BrinkNotice.Part {
        override fun resolve(context: Context): String = text
    }
}
