package club.cred.brink

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.Locale

/** Public podcast directory, publisher feeds, and durable catalog cache. */
class BrinkRepository(context: Context) {
    private val app = context.applicationContext
    private val directoryCache = BrinkDirectoryCache<List<Show>>()
    private val episodeSearchCache = BrinkDirectoryCache<List<BrinkRemoteEpisode>>()
    private val chartCache = BrinkDirectoryCache<List<BrinkRankedShow>>(capacity = 24)
    private val fullFeedValidators by lazy { BrinkStorage.preferences(app, "brink-full-feed-validators") }
    private val downloadFeedValidators by lazy { BrinkStorage.preferences(app, "brink-download-feed-validators") }
    internal fun clearFullFeedValidators() { check(fullFeedValidators.commitChanges { clear() }) }
    private fun encoded(value: String) = URLEncoder.encode(value, "UTF-8")
    internal fun normalizedFeedUrl(raw: String): String = https(raw)
    private fun https(raw: String): String {
        val uri = URI(raw.trim())
        brinkRequire(uri.scheme.equals("https", true) || uri.scheme.equals("http", true), R.string.brink_ui2_feed_url_scheme)
        brinkRequire(!uri.host.isNullOrBlank() && uri.userInfo == null, R.string.brink_ui2_feed_url_invalid)
        val origin = URI("https", null, uri.host, if (uri.port == 80) -1 else uri.port, null, null, null)
        return URI(origin.toString() + uri.rawPath + uri.rawQuery?.let { "?$it" }.orEmpty()).toASCIIString()
    }
    private fun fetch(raw: String, register: (HttpURLConnection) -> Unit = {}): String =
        readResponse(raw, register) { connection ->
            brinkRequire(connection.contentLengthLong <= GENERIC_RESPONSE_BYTES, R.string.brink_ui2_feed_too_large)
            connection.inputStream.use { input ->
                BrinkBoundedFeedInputStream(input, GENERIC_RESPONSE_BYTES).reader(Charsets.UTF_8).use { it.readText() }
            }
        }

    private val onboardingLanguages = BrinkOnboardingLanguages { url ->
        cancellablePublisherRequest { register ->
            val bytes = 32_768L
            readResponse(url, register, connectMs = 2_000, readMs = 2_000, range = "bytes=0-${bytes - 1}") { connection ->
                connection.inputStream.use { input ->
                    BrinkBoundedFeedInputStream(input, bytes, truncate = true).reader(Charsets.UTF_8)
                        .use(BrinkFeedParser::channelLanguage)
                }
            }
        }
    }

    internal suspend fun verifiedOnboardingShows(shows: List<Show>, code: String, limit: Int) =
        onboardingLanguages.filter(shows, code, limit)

    private fun readResponse(raw: String, register: (HttpURLConnection) -> Unit, connectMs: Int = 12_000,
        readMs: Int = 18_000, range: String? = null, consume: (HttpURLConnection) -> String): String {
        var target = publisherRequestUrl(raw)
        repeat(6) {
            val connection = URI(target).toURL().openConnection() as HttpURLConnection
            connection.connectTimeout = connectMs
            connection.readTimeout = readMs
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "Brink-Android/1.0")
            connection.setRequestProperty("Accept", "application/json, application/rss+xml, application/atom+xml, text/*;q=0.9, */*;q=0.5")
            if (range != null) connection.setRequestProperty("Range", range)
            try {
                register(connection)
                val status = connection.responseCode
                if (status in 300..399) {
                    val location = connection.getHeaderField("Location") ?: brinkFail(R.string.brink_ui2_feed_redirect_missing)
                    target = publisherRequestUrl(URI(target).resolve(location).toString())
                } else {
                    brinkCheck(status in 200..299, R.string.brink_ui2_feed_http_status, status)
                    return consume(connection)
                }
            } finally { connection.disconnect() }
        }
        brinkFail(R.string.brink_ui2_feed_too_many_redirects)
    }
    private fun fetchFeed(raw: String, original: Show, register: (HttpURLConnection) -> Unit,
        catalogFingerprint: (() -> String)? = null, existingIdLookup: ((String, String, String) -> String?)? = null,
        updatedFingerprint: ((Sequence<String>) -> String)? = null, checkCurrent: () -> Unit = {},
        openConnection: (String) -> HttpURLConnection = { URI(it).toURL().openConnection() as HttpURLConnection },
        refreshGenreMetadata: Boolean = false,
        response: FeedResponse = FeedResponse.Legacy,
        catalogVersion: String? = null,
        publish: ((Show, BrinkFeedEpisodeSpool, (String?) -> Unit) -> Unit)? = null,
        retainBody: ((Episode) -> Boolean)? = null,
        headerOnly: Boolean = false,
    ): Show {
        var target = https(raw)
        val validators = when (response) {
            FeedResponse.Legacy -> app.getSharedPreferences("brink-feed-validators", Context.MODE_PRIVATE)
            FeedResponse.Full -> fullFeedValidators
            FeedResponse.NewReleases -> downloadFeedValidators
        }
        val cacheKey = BrinkFeedParser.stableId(if (response == FeedResponse.Legacy) target else "${original.id}|$target")
        fun fingerprint(ids: Sequence<String>): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            ids.distinct().sorted().forEach { digest.update(it.toByteArray(Charsets.UTF_8)); digest.update(0) }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        val prior = runCatching { JSONObject(validators.getString(cacheKey, "")!!) }.getOrNull()
            ?.takeIf { !refreshGenreMetadata || it.optBoolean("genresParsed") }
            ?.takeIf {
                if (catalogVersion != null && it.has("idVersion")) return@takeIf it.optString("idVersion") == catalogVersion
                val beforeFingerprint = catalogFingerprint?.invoke() ?: original.episodes.takeIf { episodes -> episodes.isNotEmpty() }
                    ?.let { episodes -> fingerprint(episodes.asSequence().map(Episode::id)) }
                beforeFingerprint != null && it.optString("catalog") == beforeFingerprint
            }
        /** Parses a feed document and, for catalogue responses, publishes it with its validators. */
        fun consume(reader: java.io.Reader, truncated: () -> Boolean, etag: String, modified: String): Show {
            val stage = publish?.let { BrinkFeedEpisodeSpool.open(app.cacheDir) }
            stage.use { spool ->
                // A link preview reads only the show; it never holds the feed's entries.
                if (headerOnly) return BrinkFeedParser.parseEpisodes(reader, original, null, truncated) { checkCurrent() }
                val parsed = if (spool == null) BrinkFeedParser.parse(reader, original, existingIdLookup, truncated, retainBody ?: { true })
                    else BrinkFeedParser.parseEpisodes(reader, original, existingIdLookup, truncated) { episode ->
                        checkCurrent()
                        spool.append(boundedEpisode(episode))
                    }
                checkCurrent()
                if (response != FeedResponse.Legacy && publish == null) return parsed
                val parsedIds = spool?.ids?.asSequence() ?: parsed.episodes.asSequence().map(Episode::id)
                val afterFingerprint = updatedFingerprint?.invoke(parsedIds)
                    ?: fingerprint(parsedIds + original.episodes.asSequence().map(Episode::id))
                checkCurrent()
                val entry = JSONObject().put("etag", etag.take(2048))
                    .put("modified", modified.take(256))
                    .put("catalog", afterFingerprint)
                    .put("genresParsed", true)
                    .put("at", System.currentTimeMillis())
                val remember = { version: String? ->
                    if (version != null) entry.put("idVersion", version)
                    saveFeedValidator(validators, cacheKey, entry)
                }
                if (publish == null) remember(null) else publish(parsed, checkNotNull(spool), remember)
                return parsed
            }
        }
        // A YouTube show's feed URL is its identity only. Its uploads come from Brink's backend through the YouTube Data
        // API and are read as a feed document, so the show is stored and merged like any other.
        if (BrinkYouTubeFeedUrl.isFeedUrl(target)) {
            val source = BrinkYouTubeFeedUrl.sourceId(target) ?: brinkFail(R.string.brink_ui2_feed_url_invalid)
            val uploads = BrinkYouTubeCatalog.uploads(source, checkCurrent)
            return java.io.StringReader(BrinkYouTubeCatalog.rss(uploads)).use { consume(it, { false }, "", "") }
        }
        repeat(6) {
            checkCurrent()
            val connection = openConnection(target)
            connection.connectTimeout = 12_000
            connection.readTimeout = 18_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "Brink-Android/1.0")
            connection.setRequestProperty("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml;q=0.9")
            BrinkFeedCredentials.authorization(app, target)?.let { connection.setRequestProperty("Authorization", it) }
            val sentTag = prior?.optString("etag")
            BrinkFeedValidators.ifNoneMatch(sentTag)?.let { connection.setRequestProperty("If-None-Match", it) }
            prior?.optString("modified")?.takeIf { it.isNotBlank() }?.let { connection.setRequestProperty("If-Modified-Since", it) }
            try {
                register(connection)
                val status = connection.responseCode
                // Some hosts (NPR) ignore If-None-Match yet return the same tag; return before reading the body.
                if (prior != null && (status == HttpURLConnection.HTTP_NOT_MODIFIED ||
                        status == HttpURLConnection.HTTP_OK && BrinkFeedValidators.sameEntity(sentTag, connection.getHeaderField("ETag")))) {
                    checkCurrent()
                    return original
                }
                if (status in 300..399) {
                    val location = connection.getHeaderField("Location") ?: brinkFail(R.string.brink_ui2_feed_redirect_missing)
                    target = https(URI(target).resolve(location).toString())
                } else {
                    if (status == HttpURLConnection.HTTP_UNAUTHORIZED) throw BrinkFeedAuthRequired(https(raw))
                    brinkCheck(status in 200..299, R.string.brink_ui2_feed_http_status, status)
                    val charsetName = Regex("charset\\s*=\\s*['\"]?([^;\\s'\"]+)", RegexOption.IGNORE_CASE)
                        .find(connection.contentType.orEmpty())?.groupValues?.get(1)
                    val charset = charsetName?.let { runCatching { java.nio.charset.Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
                    return connection.inputStream.use { input ->
                        val bounded = BrinkBoundedFeedInputStream(input, truncate = true)
                        bounded.reader(charset).use { reader ->
                            consume(reader, bounded::truncated, connection.getHeaderField("ETag").orEmpty(),
                                connection.getHeaderField("Last-Modified").orEmpty())
                        }
                    }
                }
            } finally { connection.disconnect() }
        }
        brinkFail(R.string.brink_ui2_feed_too_many_redirects)
    }
    private fun saveFeedValidator(validators: SharedPreferences, key: String, entry: JSONObject) {
        synchronized(feedValidatorLock) {
            check(validators.commitChanges {
                putString(key, entry.toString())
                val entries = validators.all
                // Under the cap nothing is pruned, so don't parse every entry. Over it, read each entry's
                // age once rather than on every sort comparison.
                val excess = entries.size - FEED_VALIDATOR_CAP
                if (excess > 0) entries.entries.asSequence().filter { it.key != key }
                    .map { it.key to (runCatching { JSONObject(it.value as String).optLong("at") }.getOrDefault(0)) }
                    .sortedBy { it.second }.take(excess).forEach { remove(it.first) }
            }) { "Feed validators could not be saved" }
        }
    }
    internal fun cachedHeaders(): List<Show> = BrinkStorage.transaction(app) {
        BrinkCatalogStore.headers(app) ?: run {
            BrinkCatalogStore.save(app, BrinkCatalog.load(app))
            checkNotNull(BrinkCatalogStore.headers(app))
        }
    }
    fun cachedShows(): List<Show> { cachedHeaders(); return checkNotNull(BrinkCatalogStore.load(app)) }
    fun saveShows(shows: List<Show>) { BrinkCatalogStore.save(app, shows) }
    fun episodeDetails(id: String): Episode? = BrinkCatalogStore.episode(app, id)
    suspend fun refresh(show: Show): Show = cancellablePublisherRequest { register ->
        brinkRequire(show.feedUrl.isNotBlank(), R.string.brink_ui2_show_no_feed)
        val fetched = fetchFeed(show.feedUrl, show, register, refreshGenreMetadata = show.genres.isEmpty())
        if (fetched === show) return@cancellablePublisherRequest show
        val updated = boundedShow(fetched)
        // Retain older pages so user library IDs remain resolvable after a feed trims its history.
        updated.copy(episodes = (updated.episodes + show.episodes).distinctBy { it.id }.sortedByDescending { it.publishedAt })
    }

    // Bound new publisher text to the limits accepted by portable backups.
    private fun boundedShow(fetched: Show): Show = fetched.copy(title = boundedPublisherText(fetched.title, 20_000),
        publisher = boundedPublisherText(fetched.publisher, 20_000), category = boundedPublisherText(fetched.category, 20_000),
        description = boundedPublisherText(fetched.description, 500_000), episodes = fetched.episodes.map(::boundedEpisode))

    private fun boundedEpisode(episode: Episode): Episode = episode.copy(
        title = boundedPublisherText(episode.title, 20_000), showTitle = boundedPublisherText(episode.showTitle, 20_000),
        description = boundedPublisherText(episode.description, 500_000), notesHtml = boundedPublisherText(episode.notesHtml, 200_000))
    internal suspend fun refreshCatalogShow(showId: String, commit: Boolean = true,
        openConnection: (String) -> HttpURLConnection = { URI(it).toURL().openConnection() as HttpURLConnection },
    ): Show? {
        val task = kotlinx.coroutines.currentCoroutineContext()
        return cancellablePublisherRequest { register ->
            val (original, fetched) = fetchSavedShow(showId, register, FeedResponse.Full, checkActive = { task.ensureActive() },
                openConnection = openConnection, commitCatalog = commit)
            fetched.takeUnless { it === original }
        }
    }
    /** Metadata-only automation refresh with all saved IDs indexed on bounded temporary disk. */
    internal suspend fun refreshSavedShow(showId: String,
        openConnection: (String) -> HttpURLConnection = { URI(it).toURL().openConnection() as HttpURLConnection },
    ): Show {
        val task = kotlinx.coroutines.currentCoroutineContext()
        return cancellablePublisherRequest { register ->
            val (original, fetched) = fetchSavedShow(showId, register, FeedResponse.Legacy, checkActive = { task.ensureActive() },
                openConnection = openConnection)
            if (fetched === original) original else boundedShow(fetched).let { bounded ->
                bounded.copy(episodes = (bounded.episodes + original.episodes).distinctBy { it.id }.sortedByDescending { it.publishedAt })
            }
        }
    }

    /** Downloads publish new releases only, under the worker's current subscription and restore guard. */
    internal suspend fun refreshDownloadFeed(showId: String, canPublish: () -> Boolean,
        openConnection: (String) -> HttpURLConnection = { URI(it).toURL().openConnection() as HttpURLConnection },
    ) {
        val task = kotlinx.coroutines.currentCoroutineContext()
        cancellablePublisherRequest { register ->
            fetchSavedShow(showId, register, FeedResponse.NewReleases, checkActive = { task.ensureActive() },
                openConnection = openConnection, commitCatalog = true, canPublish = canPublish)
        }
    }

    private enum class FeedResponse { Legacy, Full, NewReleases }

    private fun fetchSavedShow(showId: String, register: (HttpURLConnection) -> Unit, response: FeedResponse,
        checkActive: () -> Unit,
        openConnection: (String) -> HttpURLConnection = { URI(it).toURL().openConnection() as HttpURLConnection },
        commitCatalog: Boolean = false,
        canPublish: () -> Boolean = { true },
    ): Pair<Show, Show> {
        val includeRecent = response == FeedResponse.Legacy
        val epoch = BrinkStorage.restoreEpoch()
        val (original, key, revision) = BrinkStorage.transaction(app) {
            val header = BrinkCatalogStore.header(app, showId)
            val recent = if (includeRecent) BrinkCatalogStore.showPreviewPage(app, showId, 0, 128).episodes else emptyList()
            val version = BrinkCatalogStore.showEpisodeVersion(app, showId)
            Triple(BrinkCatalogCodec.show(header, recent), FeedIdentityVersion(BrinkStorage.databaseGeneration, epoch, showId, version),
                BrinkStorage.playbackRevision().library)
        }
        brinkRequire(original.feedUrl.isNotBlank(), R.string.brink_ui2_show_no_feed)
        // Shows refresh several at a time, so the library revision moves whenever another show commits. Only this
        // show's saved episodes, which the identity index and the merge are built from, have to be unchanged; any
        // other catalogue write used to fail this refresh after its whole feed had been downloaded and parsed.
        var accepted = revision
        fun checkCurrent() {
            checkActive()
            brinkCheck(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch(), R.string.brink_ui2_refresh_library_changed)
            val now = BrinkStorage.playbackRevision().library
            if (now != accepted) {
                brinkCheck(BrinkStorage.databaseGeneration == key.database && key.episodeVersion.isNotEmpty() &&
                    BrinkCatalogStore.showEpisodeVersion(app, showId) == key.episodeVersion, R.string.brink_ui2_refresh_library_changed)
                accepted = now
            }
        }
        val identity = lazy { BrinkEpisodeIdentityIndex.buildSaved(app, showId, checkActive, ::checkCurrent) }
        // Metadata-only automation (release alerts, auto-queue) appends only unsaved entries, so an entry
        // matching a saved ID never needs its body. Dropping those keeps hourly workers, which share the
        // process with playback, from holding a whole feed's text in memory.
        val savedMatches = if (includeRecent) HashSet<String>() else null
        var boundedRefresh: Show? = null
        val publish: ((Show, BrinkFeedEpisodeSpool, (String?) -> Unit) -> Unit)? = if (!commitCatalog) null else { show, spool, remember ->
            val bounded = boundedShow(show)
            BrinkStorage.transaction(app) {
                checkCurrent()
                if (!canPublish()) return@transaction
                if (response == FeedResponse.NewReleases) BrinkCatalogStore.addFeedReleases(app, bounded, spool, ::checkCurrent)
                else BrinkCatalogStore.upsertFeed(app, bounded, spool, ::checkCurrent)
                // An append-only reader may discard edits to existing rows. A full validator
                // is authoritative only when those rows and the validator commit together.
                checkCurrent()
                remember(BrinkCatalogStore.showEpisodeVersion(app, showId))
                checkCurrent()
            }
            boundedRefresh = bounded
        }
        try {
            val fetched = fetchFeed(original.feedUrl, original, register,
                catalogFingerprint = {
                    savedFeedFingerprints.get(key) ?: identity.value.fingerprint().also { savedFeedFingerprints.put(key, it) }
                },
                existingIdLookup = { raw, normalized, guid ->
                    identity.value.existingId(raw, normalized, guid)?.also { savedMatches?.add(it) }
                },
                retainBody = savedMatches?.let { saved -> { episode: Episode -> episode.id !in saved } },
                updatedFingerprint = { ids ->
                    val index = identity.value
                    // A refresh can change the saved ID set only after the caller publishes it.
                    if (!commitCatalog && savedFeedFingerprints.get(key) == null) savedFeedFingerprints.put(key, index.fingerprint())
                    index.fingerprintIncluding(ids)
                },
                checkCurrent = ::checkCurrent, openConnection = openConnection,
                refreshGenreMetadata = response == FeedResponse.Full && original.genres.isEmpty(), response = response,
                catalogVersion = key.episodeVersion.takeUnless { includeRecent },
                publish = publish)
            if (fetched !== original && (commitCatalog || includeRecent) && epoch == BrinkStorage.restoreEpoch() && !BrinkStorage.restoring) {
                val refreshed = boundedRefresh ?: fetched
                // A failed notification must never fail an otherwise successful catalog refresh.
                runCatching { BrinkLiveAlerts.refresh(app, refreshed) }
            }
            return original to (boundedRefresh ?: if (!includeRecent && fetched !== original) boundedShow(fetched) else fetched)
        } finally { if (identity.isInitialized()) identity.value.close() }
    }

    /**
     * The ID [addFeed] gives a feed's episode: the parser hashes the stored feed URL with the guid, or the audio URL
     * when there is none. Null for an unusable feed URL. Apple's audio URL can differ from the enclosure, so callers
     * still match the stored episode and follow its real ID.
     */
    internal fun expectedEpisodeId(feedUrl: String, guid: String, audio: String): String? =
        runCatching { https(feedUrl) }.getOrNull()?.let { BrinkRemoteEpisodes.expectedId(it, guid, audio) }

    /** Pocket Casts "Import OPML from URL": bounded download, then the same OPML parser as file import. */
    internal suspend fun opmlFeeds(url: String): BrinkOpmlRead {
        val task = kotlinx.coroutines.currentCoroutineContext()
        return cancellablePublisherRequest { register ->
            val xml = fetch(url, register)
            BrinkImportFiles.readOpml(xml.reader(), checkActive = { task.ensureActive() })
        }
    }
    /**
     * The saved show for a feed however its link is spelled, a followed copy first. An exact URL match let a feed
     * added from Search (http) and again from a link or OPML file (https, a trailing slash) become two shows.
     */
    private fun savedShowForFeed(url: String): Show? =
        BrinkFeedIdentity.find(cachedHeaders(), url, BrinkStorage.stringSet(app, "brink-native", "followed"))
    /** Stores a publisher feed and returns its header. Consumers resolve needed episodes from the catalog. */
    internal suspend fun addFeed(url: String, refreshExisting: Boolean = true,
        openConnection: (String) -> HttpURLConnection = { URI(it).toURL().openConnection() as HttpURLConnection },
    ): Show {
        val task = kotlinx.coroutines.currentCoroutineContext()
        val epoch = BrinkStorage.restoreEpoch()
        val normalized = https(url)
        fun checkCurrent() {
            task.ensureActive()
            brinkCheck(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch(), R.string.brink_ui2_refresh_library_changed)
        }
        val existing = withContext(Dispatchers.IO) { savedShowForFeed(normalized) }
        checkCurrent()
        if (existing != null) {
            val header = if (refreshExisting) refreshCatalogShow(existing.id, openConnection = openConnection) ?: existing else existing
            checkCurrent()
            return header
        }
        val original = Show("feed-" + BrinkFeedParser.stableId(normalized), "Podcast", "", "Podcast", "",
            R.drawable.brink_podcast_placeholder, emptyList(), normalized)
        return cancellablePublisherRequest { register ->
            var saved = original
            fetchFeed(normalized, original, register, checkCurrent = ::checkCurrent, openConnection = openConnection,
                response = FeedResponse.Full, publish = { header, spool, remember ->
                    BrinkStorage.transaction(app) {
                        checkCurrent()
                        saved = if (BrinkCatalogStore.containsShow(app, header.id))
                            BrinkCatalogCodec.show(BrinkCatalogStore.header(app, header.id), emptyList())
                        else boundedShow(header).also {
                            BrinkCatalogStore.upsertFeed(app, it, spool, ::checkCurrent)
                            checkCurrent()
                            remember(BrinkCatalogStore.showEpisodeVersion(app, it.id))
                        }
                        checkCurrent()
                    }
                })
            saved
        }
    }
    /**
     * The show at a pasted feed link, without following or saving it: a followed show from the library, or the feed's
     * header. Throws [BrinkFeedAuthRequired] for a password-protected feed without a working password, and
     * [BrinkYouTubeCatalog.LookupException] when a YouTube show can't be read.
     */
    internal suspend fun previewFeed(url: String): Show {
        val task = kotlinx.coroutines.currentCoroutineContext()
        val normalized = https(url)
        withContext(Dispatchers.IO) { savedShowForFeed(normalized) }?.let { return it }
        val original = Show("feed-" + BrinkFeedParser.stableId(normalized), "Podcast", "", "Podcast", "",
            R.drawable.brink_podcast_placeholder, emptyList(), normalized)
        return cancellablePublisherRequest { register ->
            fetchFeed(normalized, original, register, checkCurrent = { task.ensureActive() }, response = FeedResponse.Full,
                headerOnly = true)
        }
    }
    /** Chosen Discover/search storefront (Settings → Region); device region by default. */
    private fun storefront(): String = runCatching { BrinkLibrarySettingsStore(app).storefront() }.getOrDefault("in")
    private fun searchCacheKey(query: String, region: String) = "$region|40|${BrinkSearchPolicy.requestKey(query)}"
    internal fun cachedSearch(query: String, region: String): List<Show>? = directoryCache.get(searchCacheKey(query, region))
    internal fun clearDirectoryCache() { directoryCache.clear(); episodeSearchCache.clear() }
    internal fun cachedEpisodeSearch(query: String, region: String): List<BrinkRemoteEpisode>? = episodeSearchCache.get(searchCacheKey(query, region))
    /** Pocket Casts-style global episode search through Apple's public directory (no key, no Brink backend). */
    suspend fun searchEpisodes(query: String, region: String = storefront()): List<BrinkRemoteEpisode> {
        if (query.trim().length < 2) return emptyList()
        cachedEpisodeSearch(query, region)?.let { return it }
        val results = cancellablePublisherRequest { register -> BrinkRemoteEpisodes.parse(fetch(BrinkRemoteEpisodes.url(query, region), register)) }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        episodeSearchCache.put(searchCacheKey(query, region), results)
        return results
    }
    suspend fun search(query: String, knownShows: List<Show>? = null, region: String = storefront()): List<Show> {
        if (query.trim().isEmpty()) return emptyList()
        cachedSearch(query, region)?.let { return it }
        val results = cancellablePublisherRequest { register ->
            directory("https://itunes.apple.com/search?term=${encoded(query.trim())}&media=podcast&entity=podcast&limit=40&country=$region", register, knownShows)
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        directoryCache.put(searchCacheKey(query, region), results)
        return results
    }
    suspend fun discover(country: String = storefront(), knownShows: List<Show>? = null, force: Boolean = false): List<Show> {
        val region = country.lowercase(Locale.ROOT).takeIf { it.matches(Regex("[a-z]{2}")) } ?: "in"
        val known = knownShows.orEmpty()
        val knownByFeed = BrinkFeedIdentity.ids(known).let { ids -> val byId = known.associateBy(Show::id); ids.mapValues { byId.getValue(it.value) } }
        return podcastChart(region, force = force).map { row -> BrinkFeedIdentity.key(row.show.feedUrl)?.let(knownByFeed::get) ?: row.show }
    }
    internal suspend fun onboardingChart(topic: BrinkOnboardingTopic, language: BrinkOnboardingLanguage, expanded: Boolean): List<Show> {
        val region = language.storefront
        val limit = if (expanded) BrinkOnboardingPolicy.ExpandedShelfSize else BrinkOnboardingPolicy.ShelfSize
        val shows = mutableListOf<Show>()
        suspend fun request(load: suspend () -> List<Show>) {
            try { shows += load() }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { /* Keep any results from the other sources. */ }
        }
        fun candidates() = BrinkOnboardingPolicy.candidates(shows.asSequence(), limit)
        if (language.code != "en") {
            // A country chart cannot distinguish languages that share a storefront.
            request { search(topic.query, emptyList(), region) }
            val original = BrinkOnboardingPolicy.allTopics.first { it.name == topic.name }
            val fallback = "${language.searchName} ${original.query}"
            if (!fallback.equals(topic.query, ignoreCase = true) && candidates().size < limit) {
                request { search(fallback, emptyList(), region) }
            }
            return candidates()
        }
        if (topic.pinned.isNotEmpty()) request {
            val key = "onboarding-pinned:$region:${topic.name}"
            directoryCache.get(key) ?: cancellablePublisherRequest { register ->
                onboardingLookup(region, topic.pinned.map(Int::toString), register)
            }.also { directoryCache.put(key, it) }
        }
        if (topic.pinned.isEmpty() || expanded) {
            for (genre in topic.genres) request { podcastChart(region, genre).map(BrinkRankedShow::show) }
        }
        if (candidates().size < limit) request { search(topic.query, emptyList(), region) }
        return candidates()
    }
    private fun onboardingLookup(region: String, ids: List<String>, register: (HttpURLConnection) -> Unit): List<Show> {
        if (ids.isEmpty()) return emptyList()
        val rank = ids.withIndex().associate { it.value to it.index }
        return directory("https://itunes.apple.com/lookup?id=${ids.joinToString(",")}&entity=podcast&country=$region",
            register, emptyList())
            .sortedBy { rank[it.id.removePrefix("itunes-")] }
    }
    internal fun cachedPodcastChart(region: String, genre: Int?) = chartCache.peek("$region:$genre")

    internal suspend fun podcastChart(region: String, genre: Int? = null, force: Boolean = false): List<BrinkRankedShow> {
        require(region.length == 2 && region.all { it in 'a'..'z' })
        val key = "$region:$genre"
        if (!force) chartCache.get(key)?.let { return it }
        val results = cancellablePublisherRequest { register ->
            val genrePath = genre?.let { "/genre=$it" }.orEmpty()
            val ranks = try {
                BrinkPodcastCharts.legacyRanks(fetch("https://itunes.apple.com/$region/rss/toppodcasts/limit=24$genrePath/json", register))
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (genre != null) throw failure
                emptyMap()
            }.ifEmpty {
                if (genre != null) emptyMap() else BrinkPodcastCharts.currentRanks(
                    fetch("https://rss.marketingtools.apple.com/api/v2/$region/podcasts/top/25/podcasts.json", register))
            }
            if (ranks.isEmpty()) return@cancellablePublisherRequest emptyList()
            val lookup = directoryRows("https://itunes.apple.com/lookup?id=${ranks.keys.joinToString(",")}&entity=podcast&country=$region",
                register, emptyList())
            BrinkPodcastCharts.ranked(ranks, lookup)
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (results.isNotEmpty()) chartCache.put(key, results)
        return results
    }
    private fun directory(url: String, register: (HttpURLConnection) -> Unit = {}, knownShows: List<Show>? = null): List<Show> =
        directoryRows(url, register, knownShows).distinctBy(Show::feedUrl)

    private fun directoryRows(url: String, register: (HttpURLConnection) -> Unit, knownShows: List<Show>?): List<Show> {
        val rows = JSONObject(fetch(url, register)).optJSONArray("results") ?: JSONArray()
        // Matched by feed identity, not the exact URL: Apple often lists http:// for a feed saved as https://, and an
        // unmatched row got its own "itunes-" ID that a follow then added beside the saved show.
        val known = knownShows ?: cachedHeaders()
        val byId = known.associateBy(Show::id)
        val cached = BrinkFeedIdentity.ids(known, BrinkStorage.stringSet(app, "brink-native", "followed"))
        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.getJSONObject(index)
            val feed = row.optString("feedUrl").takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: return@mapNotNull null
            val old = BrinkFeedIdentity.key(feed)?.let(cached::get)?.let(byId::get)
            Show(old?.id ?: "itunes-${row.optLong("collectionId")}", row.optString("collectionName"), row.optString("artistName"),
                row.optJSONArray("genres")?.optString(0) ?: "Podcast", old?.description.orEmpty(), old?.artwork ?: R.drawable.brink_podcast_placeholder,
                old?.episodes.orEmpty(), feed, row.optString("artworkUrl600").ifBlank { row.optString("artworkUrl100") },
                genres = BrinkShowGenres.fromJson(row.optJSONArray("genres")).ifEmpty { old?.genres.orEmpty() })
        }
    }
    fun encodeShows(shows: List<Show>): JSONArray = JSONArray().apply { shows.forEach { put(writeShow(it)) } }
    fun decodeShows(data: JSONArray): List<Show> = List(data.length()) { readShow(data.getJSONObject(it)) }
    fun parseOpml(xml: String): List<String> = BrinkFeedParser.parseOpml(xml)

    suspend fun chapters(summary: Episode): List<Chapter> = cancellablePublisherRequest { register ->
        val episode = if (summary.detailsLoaded) summary else episodeDetails(summary.id)
            ?: brinkFail(R.string.brink_ui2_episode_details_unavailable)
        val duration = episode.durationSeconds.coerceIn(0L, Long.MAX_VALUE / 1000) * 1000
        val inline = BrinkChapterTimeline(episode.chapters, duration).chapters
        if (inline.isNotEmpty() && !BrinkChapterArtworkPolicy.needsRemoteArtwork(inline)) return@cancellablePublisherRequest inline
        val fallback = { BrinkNotesChapterPolicy.resolve(inline, episode.notesHtml, episode.description, duration) }
        val chapterUrl = BrinkChapterArtworkPolicy.resolveUrl(episode.chaptersUrl, episode.feedUrl)
        if (chapterUrl == null) return@cancellablePublisherRequest fallback()
        try {
            val publisher = BrinkChapterTimeline(parseChapters(fetch(chapterUrl, register), chapterUrl), duration).chapters
            BrinkNotesChapterPolicy.resolve(BrinkChapterArtworkPolicy.enrich(inline, publisher), episode.notesHtml, episode.description, duration)
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failure: Exception) { fallback().takeIf { it.isNotEmpty() } ?: throw failure }
    }

    suspend fun transcript(episode: Episode): List<TranscriptCue> = readTranscript(episode, null).cues

    internal suspend fun readTranscript(episode: Episode, onProof: ((BrinkStudioCache.Entry) -> Unit)?): BrinkLoadedTranscript {
        var failure: Exception? = null
        val publisher = try { publisherTranscript(episode) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { failure = error; null }
        if (!publisher.isNullOrEmpty() && !BrinkTranscriptSources.untimed(publisher)) {
            return BrinkLoadedTranscript(publisher, BrinkTranscriptSource.Publisher)
        }
        val cloud = try { BrinkCloudTranscripts.transcript(app, episode) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { failure = failure ?: error; null }
        if (cloud?.proof != null) onProof?.invoke(cloud)
        val reading = if (publisher.isNullOrEmpty() && cloud != null) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                BrinkCloudTranscripts.present(cloud.words, emptyList())
            }
        } else null
        BrinkCloudTranscripts.choose(publisher, reading)?.let { return it }
        failure?.let { throw it }
        return BrinkLoadedTranscript(emptyList(), BrinkTranscriptSource.Publisher)
    }

    internal suspend fun publisherTranscript(episode: Episode): List<TranscriptCue> = cancellablePublisherRequest { register ->
        val identity = BrinkFeedParser.stableId(episode.id)
        val file = File(app.cacheDir, "transcript-v2-$identity.json")
        val legacy = File(app.cacheDir, "transcript-$identity.json")
        var lastFailure: Exception? = null
        // Playback can still hold an older preview when a feed refresh has added a link.
        // Catalogs saved before links were ranked keep feed order, so rank them here as well.
        val sources = BrinkTranscriptSources.ordered(episode.transcriptUrls.filter(String::isNotBlank).ifEmpty {
            BrinkCatalogStore.preview(app, episode.id)?.transcriptUrls.orEmpty().filter(String::isNotBlank)
        })
        var untimedCache: List<TranscriptCue>? = null
        if (file.exists()) {
            val cached = try { parseTranscript(BrinkTranscriptCache.read(file)) }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (failure: Exception) { lastFailure = failure; null }
            if (!cached.isNullOrEmpty()) {
                // An untimed copy saved from an HTML link while a timed link was listed: try the timed links, and
                // keep the saved copy (offline too) unless one of them gives a transcript that follows playback.
                if (!BrinkTranscriptSources.untimed(cached) || sources.none(BrinkTranscriptSources::timed)) return@cancellablePublisherRequest cached
                untimedCache = cached
            }
        }
        for (source in if (untimedCache != null) sources.filter(BrinkTranscriptSources::timed) else sources) {
            try {
                val cues = parseTranscript(fetch(source, register))
                if (untimedCache != null && BrinkTranscriptSources.untimed(cues)) continue
                if (cues.isNotEmpty()) {
                    BrinkTranscriptCache.write(file, cues)
                    legacy.delete()
                    return@cancellablePublisherRequest cues
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { lastFailure = failure }
        }
        untimedCache?.let { return@cancellablePublisherRequest it }
        // Old caches lost nested word clocks. Refresh them once, but retain offline reading
        // if the publisher is unavailable rather than destroying an existing transcript.
        if (legacy.exists()) {
            val cached = runCatching { parseTranscript(BrinkTranscriptCache.read(legacy)) }.getOrNull()
            if (!cached.isNullOrEmpty()) return@cancellablePublisherRequest cached
        }
        if (lastFailure != null) throw IllegalStateException("Publisher transcript could not load. Try again later.", lastFailure)
        emptyList()
    }
    private data class FeedIdentityVersion(val database: Long, val epoch: Long, val showId: String, val episodeVersion: String)

    companion object {
        /**
         * One validator per followed show. A cap of 255, evicting the oldest, meant a refresh of a larger library (which
         * visits shows in the same order every time) dropped each validator just before it was next needed: past 255
         * shows no feed was ever conditional, and every refresh downloaded and parsed every feed. Entries are ~300 bytes.
         */
        internal const val FEED_VALIDATOR_CAP = BrinkLibrarySettings.MAX_SHOWS
        // Short digests; sized past large libraries for the same reason as [FEED_VALIDATOR_CAP].
        private val savedFeedFingerprints = android.util.LruCache<FeedIdentityVersion, String>(1024)
        internal const val GENERIC_RESPONSE_BYTES = 2L * 1024 * 1024
        private val feedValidatorLock = Any()

        internal fun boundedPublisherText(value: String, maxLength: Int): String {
            require(maxLength >= 0)
            if (value.length <= maxLength) return value
            val end = if (maxLength > 0 && Character.isHighSurrogate(value[maxLength - 1]) &&
                Character.isLowSurrogate(value[maxLength])) maxLength - 1 else maxLength
            return value.substring(0, end)
        }

        /** Explicit old backup shape only; normal catalog IO uses metadata/episode rows. */
        internal fun writeShow(show: Show): JSONObject = BrinkCatalogCodec.legacyShow(show)
        internal fun readShow(row: JSONObject): Show = BrinkCatalogCodec.legacyShow(row)

        // Rebuilding from decoded path/query changes signed URLs and escaped separators.
        internal fun publisherRequestUrl(raw: String): String {
            val uri = URI(raw.trim())
            brinkRequire(uri.scheme.equals("https", true) || uri.scheme.equals("http", true), R.string.brink_ui2_feed_url_scheme)
            brinkRequire(!uri.host.isNullOrBlank() && uri.userInfo == null, R.string.brink_ui2_feed_url_invalid)
            val origin = URI("https", null, uri.host, if (uri.port == 80) -1 else uri.port, null, null, null)
            return URI(origin.toString() + uri.rawPath + (uri.rawQuery?.let { "?$it" } ?: "")).toASCIIString()
        }

        private val chapterClock = Regex("""[0-9]+(?::[0-5][0-9]){1,2}(?:[.,][0-9]+)?""")

        internal fun parseChapters(raw: String, baseUrl: String = ""): List<Chapter> {
            val json = raw.removePrefix("\uFEFF").trimStart()
            val rows = if (json.startsWith("[")) JSONArray(json) else JSONObject(json).getJSONArray("chapters")
            return (0 until rows.length()).mapNotNull { index ->
                val row = rows.optJSONObject(index) ?: return@mapNotNull null
                val key = if (row.has("startTime")) "startTime" else "start"
                val value = row.optString(key).trim()
                val startMs = if (chapterClock.matches(value)) BrinkFeedParser.timeMs(value) else {
                    val seconds = row.optDouble(key, -1.0)
                    if (!seconds.isFinite() || seconds < 0 || seconds > Long.MAX_VALUE / 1000.0) return@mapNotNull null
                    (seconds * 1000).toLong()
                }
                val image = sequenceOf("img", "image", "imageUrl", "imageurl").mapNotNull { key ->
                    val value = row.opt(key)
                    val url = when (value) {
                        is String -> value
                        is JSONObject -> value.optString("url").ifBlank { value.optString("src") }
                        else -> ""
                    }
                    BrinkChapterArtworkPolicy.resolveUrl(url, baseUrl)
                }.firstOrNull()
                Chapter(startMs, row.optString("title").ifBlank { "Chapter ${index + 1}" }, row.optString("url"), image.orEmpty())
            }.sortedBy { it.startMs }.distinctBy { it.startMs }
        }

        fun parseTranscript(raw: String): List<TranscriptCue> {
            val text = raw.trim().removePrefix("\uFEFF")
            if (text.startsWith("{") || text.startsWith("[")) {
                val json = if (text.startsWith("[")) JSONArray(text) else JSONObject(text).let { root ->
                    root.optJSONArray("words") ?: root.optJSONArray("segments") ?: root.optJSONArray("transcript") ?: root.optJSONObject("transcript")?.let { it.optJSONArray("words") ?: it.optJSONArray("segments") } ?: JSONArray()
                }
                return BrinkTranscriptWordTiming.json(json)
            }
            val timing = Regex("(?m)^\\s*((?:\\d+:)?\\d{1,2}:\\d{2}[.,]\\d{1,3})\\s*-->\\s*((?:\\d+:)?\\d{1,2}:\\d{2}[.,]\\d{1,3})[^\\r\\n]*[\\r\\n]+")
            val matches = timing.findAll(text).toList()
            if (matches.isNotEmpty()) return matches.flatMapIndexed { index, match ->
                val end = if (index + 1 < matches.size) matches[index + 1].range.first else text.length
                val body = text.substring(match.range.last + 1, end).trim().replace(Regex("\\n\\s*\\d+\\s*$"), "")
                BrinkTranscriptWordTiming.vtt(BrinkFeedParser.timeMs(match.groupValues[1]), BrinkFeedParser.timeMs(match.groupValues[2]), body)
            }
            val words = BrinkFeedParser.clean(text)
            return if (words.isBlank()) emptyList() else listOf(TranscriptCue(0, 0, words))
        }
    }
}
