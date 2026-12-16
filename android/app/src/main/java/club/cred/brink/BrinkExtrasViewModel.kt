package club.cred.brink

import androidx.core.content.edit

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.text.Html
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.net.HttpURLConnection
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URL
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.coroutines.coroutineContext

internal data class NewsArticle(val id: String, val title: String, val url: String, val source: String,
    val category: String, val summary: String, val publishedAt: Long) {
    fun json() = JSONObject().put("id", id).put("title", title).put("url", url).put("source", source)
        .put("category", category).put("summary", summary).put("publishedAt", publishedAt)
    companion object {
        fun fromJson(json: JSONObject) = NewsArticle(json.getString("id"), json.getString("title"),
            json.getString("url"), json.getString("source"), json.getString("category"),
            json.optString("summary"), json.optLong("publishedAt"))
    }
}
internal data class BrinkNewsSource(val name: String, val category: String, val url: String)
internal val brinkNewsSources = listOf(
    BrinkNewsSource("BBC World", "World", "https://feeds.bbci.co.uk/news/world/rss.xml"),
    BrinkNewsSource("The Guardian", "World", "https://www.theguardian.com/world/rss"),
    BrinkNewsSource("The Verge", "Tech", "https://www.theverge.com/rss/index.xml"),
    BrinkNewsSource("Ars Technica", "Tech", "https://feeds.arstechnica.com/arstechnica/index"),
    BrinkNewsSource("TechCrunch", "AI", "https://techcrunch.com/category/artificial-intelligence/feed/"),
    BrinkNewsSource("BBC Business", "Business", "https://feeds.bbci.co.uk/news/business/rss.xml"),
    BrinkNewsSource("BBC Science", "Science", "https://feeds.bbci.co.uk/news/science_and_environment/rss.xml"),
    BrinkNewsSource("BBC Sport", "Sports", "https://feeds.bbci.co.uk/sport/rss.xml"),
    BrinkNewsSource("BBC Health", "Health", "https://feeds.bbci.co.uk/news/health/rss.xml"),
    BrinkNewsSource("BBC Entertainment", "Entertainment", "https://feeds.bbci.co.uk/news/entertainment_and_arts/rss.xml"),
)
internal val brinkTopics = BrinkOnboardingPolicy.allTopics.map(BrinkOnboardingTopic::name) + "AI"
internal data class BrinkExtrasState(
    val loaded: Boolean = false, val onboardingComplete: Boolean = false, val displayName: String = "", val topics: Set<String> = emptySet(),
    val articles: List<NewsArticle> = emptyList(), val savedArticles: List<NewsArticle> = emptyList(),
    val followedPublishers: Set<String> = emptySet(), val loading: Boolean = false, @androidx.annotation.StringRes val error: Int? = null,
    val refreshedAt: Long = 0, val photo: String? = null,
)

class BrinkExtrasViewModel(application: Application) : AndroidViewModel(application) {
    // Creating an unopened family can wait behind a catalog transaction. Never do that in the
    // ViewModel constructor (which Compose invokes on main), or from an onCleared lazy getter.
    private var preferences: SharedPreferences? = null
    private val mutableState = MutableStateFlow(BrinkExtrasState())
    internal val state = mutableState.asStateFlow()
    private val importingPhoto = MutableStateFlow(false)
    internal val photoLoading = importingPhoto.asStateFlow()
    private var reloadJob: Job? = null
    private var reloadRequested = false
    private var cleared = false
    private var mutationGeneration = 0L
    private val pendingWrites = mutableSetOf<Long>()
    private var writeError: Int? = null
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> requestReload() }

    init {
        viewModelScope.launch {
            try {
                preferences = withContext(Dispatchers.IO) { BrinkStorage.preferences(application, "brink-extras") }
                preferences?.registerOnSharedPreferenceChangeListener(listener)
                requestReload()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { profileLoadFailed() }
        }
    }

    private fun profileLoadFailed() {
        // A failed read must not send an existing listener through onboarding and overwrite it.
        mutableState.update { it.copy(loaded = true, onboardingComplete = true,
            error = R.string.brink_ui2_profile_load_failed) }
    }

    /** Multiple keys commit together. Read one coherent profile snapshot rather than once per key. */
    private fun requestReload() {
        if (cleared) return
        reloadRequested = true
        val prefs = preferences ?: return
        if (reloadJob?.isActive == true || pendingWrites.isNotEmpty()) return
        reloadJob = viewModelScope.launch {
            while (reloadRequested && pendingWrites.isEmpty()) {
                reloadRequested = false
                val generation = mutationGeneration
                val epoch = BrinkStorage.restoreEpoch()
                try {
                    val fresh = withContext(Dispatchers.IO) {
                        BrinkStorage.transaction(getApplication()) { profileState(prefs) }
                    }
                    if (epoch == BrinkStorage.restoreEpoch() && generation == mutationGeneration && pendingWrites.isEmpty()) {
                        mutableState.value = fresh.copy(error = writeError)
                    } else reloadRequested = true
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { profileLoadFailed() }
            }
        }
    }

    private fun mutate(optimistic: (BrinkExtrasState) -> BrinkExtrasState = { it }, onCommitted: () -> Unit = {}, onFailure: () -> Unit = {},
        epoch: Long = BrinkStorage.restoreEpoch(),
        action: (SharedPreferences) -> Unit) {
        val prefs = preferences ?: return
        if (!mutableState.value.loaded || BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch() || cleared) return
        val ticket = ++mutationGeneration
        pendingWrites += ticket
        writeError = null
        mutableState.update { optimistic(it).copy(loading = true, error = null) }
        val result = BrinkPersistenceExecutor.mutate(getApplication(), epoch) { action(prefs) }
        viewModelScope.launch {
            try {
                result.awaitDurably()
                if (epoch == BrinkStorage.restoreEpoch()) onCommitted()
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (epoch == BrinkStorage.restoreEpoch()) {
                    writeError = R.string.brink_ui2_profile_save_failed
                    onFailure()
                }
            } finally {
                pendingWrites -= ticket
                if (!cleared && pendingWrites.isEmpty()) {
                    mutableState.update { it.copy(loading = false, error = writeError) }
                    requestReload()
                }
            }
        }
    }

    fun completeOnboarding(name: String, topics: Set<String>, onCommitted: () -> Unit) {
        val cleaned = name.trim().take(60)
        val selected = topics.toSet()
        mutate(onCommitted = onCommitted) {
            check(it.commitChanges { putString("displayName", cleaned).putStringSet("topics", selected)
                .putBoolean("onboardingComplete", true) })
        }
    }
    fun updateName(name: String) {
        val cleaned = name.trim().take(60)
        mutate(optimistic = { it.copy(displayName = cleaned) }) { it.commitChanges { putString("displayName", cleaned) } }
    }
    internal fun updatePhoto(uri: Uri?, onFailure: () -> Unit) {
        if (!state.value.loaded || importingPhoto.value || BrinkStorage.restoring) return
        val epoch = BrinkStorage.restoreEpoch()
        importingPhoto.value = true
        viewModelScope.launch {
            try {
                val photo = if (uri == null) null else withContext(Dispatchers.IO) { BrinkProfilePhoto.import(getApplication(), uri) }
                mutate(optimistic = { it.copy(photo = photo) }, onFailure = onFailure, epoch = epoch) {
                    check(it.commitChanges { putString(BrinkProfilePhoto.KEY, photo) })
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (epoch == BrinkStorage.restoreEpoch()) onFailure() }
            finally { importingPhoto.value = false }
        }
    }
    internal fun setTopics(topics: Set<String>) {
        val selected = topics.toSet()
        mutate(optimistic = { it.copy(topics = selected) }) { it.commitChanges { putStringSet("topics", selected) } }
    }
    internal fun save(article: NewsArticle) {
        // Compatibility only: preserve legacy saved stories without decoding them at launch.
        mutate { prefs ->
            val saved = articlesFrom(prefs.getString("savedArticles", "[]"))
            val next = if (saved.any { it.id == article.id }) saved.filterNot { it.id == article.id } else listOf(article) + saved
            prefs.commitChanges { putString("savedArticles", JSONArray(next.map { it.json() }).toString()) }
        }
    }
    internal fun followPublisher(name: String) {
        mutate { prefs -> prefs.commitChanges { putStringSet("publishers", toggle(prefs.getStringSet("publishers", emptySet()).orEmpty(), name)) } }
    }
    /** News is removed. A legacy refresh entry point now only retries local profile hydration. */
    fun refresh() {
        if (preferences == null) {
            viewModelScope.launch {
                try {
                    preferences = withContext(Dispatchers.IO) { BrinkStorage.preferences(getApplication(), "brink-extras") }
                    preferences?.registerOnSharedPreferenceChangeListener(listener)
                    requestReload()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { profileLoadFailed() }
            }
        } else requestReload()
    }
    override fun onCleared() {
        cleared = true
        preferences?.unregisterOnSharedPreferenceChangeListener(listener)
    }

    internal companion object {
        /** Read only profile keys so legacy savedArticles blobs are never copied on reload. */
        fun profileState(prefs: SharedPreferences): BrinkExtrasState = BrinkExtrasState(
            loaded = true,
            onboardingComplete = prefs.getBoolean("onboardingComplete", false),
            displayName = prefs.getString("displayName", null).orEmpty(),
            topics = prefs.getStringSet("topics", emptySet()).orEmpty().toSet(),
            followedPublishers = prefs.getStringSet("publishers", emptySet()).orEmpty().toSet(),
            refreshedAt = prefs.getLong("refreshedAt", 0L),
            photo = prefs.getString(BrinkProfilePhoto.KEY, null),
        )
        /** UI needs profile fields only. Legacy article JSON stays available to backup/export. */
        fun profileState(values: Map<String, *>): BrinkExtrasState {
            @Suppress("UNCHECKED_CAST")
            val topics = (values["topics"] as Set<String>?).orEmpty().toSet()
            @Suppress("UNCHECKED_CAST")
            val publishers = (values["publishers"] as Set<String>?).orEmpty().toSet()
            return BrinkExtrasState(loaded = true,
                onboardingComplete = values["onboardingComplete"]?.let { it as Boolean } ?: false,
                displayName = values["displayName"]?.let { it as String }.orEmpty(), topics = topics,
                followedPublishers = publishers, refreshedAt = values["refreshedAt"]?.let { it as Long } ?: 0,
                photo = values[BrinkProfilePhoto.KEY] as? String)
        }
    }
}

private suspend fun <T> java.util.concurrent.CompletableFuture<T>.awaitDurably(): T = kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
    whenComplete { value, failure ->
        if (continuation.isActive) {
            if (failure == null) continuation.resumeWith(Result.success(value))
            else continuation.resumeWith(Result.failure(failure.cause ?: failure))
        }
    }
}

internal fun articlesFrom(raw: String?): List<NewsArticle> = runCatching {
    val array = JSONArray(raw ?: "[]")
    List(array.length().coerceAtMost(1000)) { NewsArticle.fromJson(array.getJSONObject(it)) }
}.getOrDefault(emptyList())

/** RSS/Atom content is publisher-supplied; reader never claims it is a full article. */
internal suspend fun fetchNewsFeed(source: BrinkNewsSource): List<NewsArticle> {
    val connection = URL(source.url).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 7_000; connection.readTimeout = 7_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "BrinkAndroid/1.0 RSS")
        check(connection.responseCode in 200..299) { "Publisher unavailable" }
        val bytes = connection.inputStream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                coroutineContext.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                check(output.size() + count <= 2 * 1024 * 1024) { "Feed is too large" }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        check(bytes.size <= 2 * 1024 * 1024) { "Feed is too large" }
        coroutineContext.ensureActive()
        return parseNewsFeed(bytes.toString(Charsets.UTF_8), source)
    } finally { connection.disconnect() }
}
internal fun parseNewsFeed(xml: String, source: BrinkNewsSource): List<NewsArticle> {
    require(!xml.contains("<!DOCTYPE", true) && !xml.contains("<!ENTITY", true)) { "Unsupported feed declaration" }
    val parser = XmlPullParserFactory.newInstance().newPullParser()
    parser.setInput(xml.reader())
    val articles = mutableListOf<NewsArticle>()
    var fields: MutableMap<String, StringBuilder>? = null
    var field: String? = null
    var itemDepth = 0
    while (parser.eventType != XmlPullParser.END_DOCUMENT && articles.size < 35) {
        when (parser.eventType) {
            XmlPullParser.START_TAG -> {
                val name = parser.name.substringAfter(':').lowercase()
                if (name == "item" || name == "entry") { fields = mutableMapOf(); itemDepth = parser.depth }
                else if (fields != null && parser.depth == itemDepth + 1) {
                    field = name
                    if (name == "link") parser.getAttributeValue(null, "href")?.let { href ->
                        val rel = parser.getAttributeValue(null, "rel")
                        if (rel == null || rel == "alternate") fields?.getOrPut("link") { StringBuilder() }?.append(href)
                    }
                }
            }
            XmlPullParser.TEXT, XmlPullParser.CDSECT -> field?.let { fields?.getOrPut(it) { StringBuilder() }?.append(parser.text) }
            XmlPullParser.END_TAG -> {
                if (fields != null && parser.depth == itemDepth) {
                    val values = fields.orEmpty().mapValues { it.value.toString().trim() }
                    val title = newsPlainText(values["title"].orEmpty())
                    val link = values["link"].orEmpty()
                    if (title.isNotEmpty() && runCatching { URI(link).scheme in listOf("https", "http") }.getOrDefault(false)) {
                        val date = values["pubdate"] ?: values["published"] ?: values["updated"].orEmpty()
                        val timestamp = runCatching { ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
                            .recoverCatching { java.time.Instant.parse(date).toEpochMilli() }.getOrDefault(0)
                        val summary = newsPlainText(values["encoded"] ?: values["content"] ?: values["description"] ?: values["summary"].orEmpty()).take(24_000)
                        articles += NewsArticle(link, title, link, source.name, source.category, summary, timestamp)
                    }
                    fields = null; field = null
                } else if (parser.depth == itemDepth + 1) field = null
            }
        }
        parser.next()
    }
    return articles
}
internal fun newsPlainText(raw: String): String = Html.fromHtml(raw, Html.FROM_HTML_MODE_COMPACT).toString().trim()

object BrinkExtrasBackup {
    fun export(context: Context): JSONObject {
        val prefs = BrinkStorage.preferences(context, "brink-extras")
        return JSONObject().put("displayName", prefs.getString("displayName", ""))
            .put("topics", JSONArray(prefs.getStringSet("topics", emptySet()).orEmpty().toList()))
            .put("publishers", JSONArray(prefs.getStringSet("publishers", emptySet()).orEmpty().toList()))
            .put("savedArticles", JSONArray(prefs.getString("savedArticles", "[]")))
            .put("onboardingComplete", prefs.getBoolean("onboardingComplete", false))
            .put(BrinkProfilePhoto.KEY, prefs.getString(BrinkProfilePhoto.KEY, null))
    }
    fun validate(data: JSONObject) {
        BrinkProfilePhoto.fromBackup(data)
        validateProfile(data)
    }

    private fun validateProfile(data: JSONObject) {
        require(!data.has("displayName") || data.get("displayName") is String) { "Invalid profile name in backup" }
        for (key in listOf("topics", "publishers")) {
            if (!data.has(key)) continue
            val array = data.getJSONArray(key)
            require(array.length() <= 200) { "Too many $key in backup" }
            for (index in 0 until array.length()) require(array.get(index) is String && array.getString(index).length <= 100) { "Invalid $key in backup" }
        }
        if (data.has("onboardingComplete")) require(data.get("onboardingComplete") is Boolean) { "Invalid onboarding preference" }
        if (data.has("savedArticles")) {
            val articles = data.getJSONArray("savedArticles")
            require(articles.length() <= 1000) { "Too many saved stories in backup" }
            for (index in 0 until articles.length()) {
                val item = articles.getJSONObject(index)
                for (key in listOf("id", "title", "url", "source", "category")) require(item.get(key) is String) { "Invalid saved story" }
                require(item.optString("summary").length <= 24_000) { "Saved story is too large" }
                require(runCatching { URI(item.getString("url")).scheme in listOf("http", "https") }.getOrDefault(false)) { "Invalid story link" }
                NewsArticle.fromJson(item)
            }
        }
    }
    fun restore(context: Context, data: JSONObject) {
        val photo = BrinkProfilePhoto.fromBackup(data)
        validateProfile(data)
        fun set(key: String): Set<String> = data.optJSONArray(key)?.let { array ->
            (0 until array.length()).map { array.getString(it).take(100) }.toSet()
        }.orEmpty()
        val saved = articlesFrom(data.optJSONArray("savedArticles")?.toString())
        BrinkStorage.preferences(context, "brink-extras").edit { putString("displayName", data.optString("displayName").take(60)).putStringSet("topics", set("topics"))
            .putString(BrinkProfilePhoto.KEY, photo)
            .putStringSet("publishers", set("publishers")).putString("savedArticles", JSONArray(saved.map { it.json() }).toString())
            .putBoolean("onboardingComplete", data.optBoolean("onboardingComplete", true)) }
    }
}
