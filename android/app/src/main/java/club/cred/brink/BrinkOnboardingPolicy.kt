package club.cred.brink

internal enum class BrinkOnboardingPage { Welcome, Intro, Import, Topics, Suggestions, Setup }

internal data class BrinkOnboardingTopic(
    val name: String,
    val query: String,
    val genres: List<Int>,
    val pinned: List<Int> = emptyList(),
)

internal object BrinkOnboardingPolicy {
    const val MinimumTopics = 3
    const val RequiredFollows = 6
    private const val PersonalizationFollows = 3
    const val ShelfSize = 6
    const val ExpandedShelfSize = 12
    const val SetupCoverLimit = 7

    // The topic labels, genre order, and publisher collection IDs are shared with iOS TopicCatalog.
    private val catalog = listOf(
        BrinkOnboardingTopic("True Crime", "true crime", listOf(1488)),
        BrinkOnboardingTopic("Design", "design", listOf(1402)),
        BrinkOnboardingTopic("Product", "product management", listOf(1491), listOf(1627920305, 1447100407, 1219400787, 1227971746)),
        BrinkOnboardingTopic("Tech", "technology", listOf(1318)),
        BrinkOnboardingTopic("Startups", "startups", listOf(1321), listOf(1150510297, 1236907421, 958230465, 1141877104)),
        BrinkOnboardingTopic("Cybersecurity", "cybersecurity", listOf(1318), listOf(1296350485, 216478078, 79016499, 1195001633)),
        BrinkOnboardingTopic("Space", "space astronomy", listOf(1533), listOf(325404506, 91689834, 1262594123, 1607574926)),
        BrinkOnboardingTopic("Climate", "climate change", listOf(1533), listOf(1459416461, 1548554104, 1593204897, 663379413)),
        BrinkOnboardingTopic("Markets", "stock markets", listOf(1412)),
        BrinkOnboardingTopic("Crypto", "cryptocurrency", listOf(1412), listOf(1499409058, 1123922160, 1434060078, 1482455669)),
        BrinkOnboardingTopic("Policy", "public policy", listOf(1527)),
        BrinkOnboardingTopic("World", "world news", listOf(1489)),
        BrinkOnboardingTopic("Business", "business", listOf(1321)),
        BrinkOnboardingTopic("Science", "science", listOf(1533)),
        BrinkOnboardingTopic("Health", "health", listOf(1512)),
        BrinkOnboardingTopic("Sports", "sports", listOf(1545)),
        BrinkOnboardingTopic("Entertainment", "entertainment", listOf(1309, 1303)),
        BrinkOnboardingTopic("Lame Jokes", "comedy jokes", listOf(1303)),
        BrinkOnboardingTopic("Gaming", "gaming", listOf(1502)),
    )
    val topics = listOf("Tech", "Design", "Product", "True Crime").let { featured ->
        featured.map { name -> catalog.first { it.name == name } } +
            catalog.filterNot { it.name in featured }.sortedBy(BrinkOnboardingTopic::name)
    }

    val allTopics = topics + listOf(
        BrinkOnboardingTopic("History", "history", listOf(1487)),
        BrinkOnboardingTopic("Comedy", "comedy", listOf(1303)),
        BrinkOnboardingTopic("Music", "music", listOf(1310)),
        BrinkOnboardingTopic("News", "news", listOf(1489)),
    )

    // Editorial starting points, independent of the listener's country. Keep selected
    // extras visible after a language change so the listener can still remove them.
    fun topicsFor(language: String, selected: Collection<String> = emptyList()): List<BrinkOnboardingTopic> {
        val featured = when (language) {
            "en" -> emptyList()
            "hi", "mr", "gu", "pa", "ur" -> listOf("Comedy", "News", "Business", "Sports", "History")
            "te", "ta", "kn", "ml" -> listOf("Entertainment", "Music", "Comedy", "History", "News")
            "bn", "as", "or", "ne" -> listOf("History", "Music", "News", "Entertainment")
            "es", "pt" -> listOf("Comedy", "Sports", "Music", "True Crime", "News")
            "fr", "it" -> listOf("History", "News", "Comedy", "Science")
            "de", "nl" -> listOf("News", "True Crime", "Science", "History")
            "ja", "ko", "zh", "yue" -> listOf("Music", "Gaming", "Tech", "Entertainment", "Comedy")
            "ar", "fa", "tr" -> listOf("History", "News", "Business", "Health", "Music")
            else -> listOf("News", "Music", "History", "Comedy")
        }
        val first = featured.map { name -> allTopics.first { it.name == name } }
        return first + allTopics.filter { it.name !in featured && (it in topics || it.name in selected) }
    }

    fun directoryQuery(topic: BrinkOnboardingTopic, languageName: String, label: String): String =
        if (languageName.isEmpty()) topic.query else "$languageName ${label.ifBlank { topic.query }}"

    fun followTarget(replay: Boolean) = if (replay) PersonalizationFollows else RequiredFollows

    /** Like iOS since 12-12, neither topics nor follows have a minimum: setup can finish with an empty library. */
    @Suppress("UNUSED_PARAMETER")
    fun canFinish(replay: Boolean, followedCount: Int, skippedFollows: Boolean = false) = true

    /** First run offers "Continue without following" only when nothing can be picked: offline, or no suggestions loaded. */
    fun offersFollowSkip(replay: Boolean, offline: Boolean, loading: Boolean, hasSuggestions: Boolean) =
        !replay && !loading && (offline || !hasSuggestions)

    fun suggestionTopics(selected: List<String>, choices: List<BrinkOnboardingTopic> = topics): List<BrinkOnboardingTopic> =
        choices.filter { it.name in selected }.ifEmpty { choices.take(4) }

    fun firstPage(replay: Boolean, signedInWithGoogle: Boolean) = when {
        replay -> BrinkOnboardingPage.Topics
        signedInWithGoogle -> BrinkOnboardingPage.Intro
        else -> BrinkOnboardingPage.Welcome
    }

    fun back(page: BrinkOnboardingPage, replay: Boolean): BrinkOnboardingPage? = when (page) {
        BrinkOnboardingPage.Intro -> BrinkOnboardingPage.Welcome
        BrinkOnboardingPage.Import -> BrinkOnboardingPage.Intro
        BrinkOnboardingPage.Topics -> if (replay) null else BrinkOnboardingPage.Import
        BrinkOnboardingPage.Suggestions -> BrinkOnboardingPage.Topics
        BrinkOnboardingPage.Welcome, BrinkOnboardingPage.Setup -> null
    }

    fun mergeTopics(previous: Set<String>, selected: List<String>, replay: Boolean, choices: List<BrinkOnboardingTopic> = topics): Set<String> =
        (if (replay) previous - choices.map { it.name }.toSet() else previous) + selected

    fun candidates(shows: Sequence<Show>, limit: Int): List<Show> = shows
        .filter { (it.feedUrl.startsWith("https://") || it.feedUrl.startsWith("http://")) && it.title.isNotBlank() }
        .distinctBy(Show::feedUrl)
        .take(limit)
        .map { it.copy(episodes = emptyList(), description = "", podroll = emptyList(), publisherFeeds = emptyList()) }
        .toList()

    fun remaining(followed: Set<String>, picks: Collection<String>, target: Int) =
        (target - (followed.size + picks.asSequence().distinct().count { it !in followed })).coerceAtLeast(0)

    fun canContinueWithCurrentLibrary(loading: Boolean, followed: Set<String>, candidates: List<Show>, picks: List<String>) =
        !loading && remaining(followed, candidates.map(Show::feedUrl) + picks, PersonalizationFollows) > 0

    fun imported(progress: BrinkSubscriptionImportProgress) = progress.added + progress.alreadyFollowed > 0
}

internal enum class BrinkOnboardingImportKind { Opml, Screenshots, Picks, CurrentLibrary }

internal sealed interface BrinkOnboardingImport {
    data object Idle : BrinkOnboardingImport
    data object Reading : BrinkOnboardingImport
    data object ReadingScreenshots : BrinkOnboardingImport
    data class Review(val urls: List<String>, val titles: Map<String, String>, val skipped: BrinkOpmlSkips = BrinkOpmlSkips()) : BrinkOnboardingImport
    data class ReviewScreenshots(val result: BrinkScreenshotReview) : BrinkOnboardingImport
    data class Applying(val kind: BrinkOnboardingImportKind) : BrinkOnboardingImport
    data class Done(val kind: BrinkOnboardingImportKind, val progress: BrinkSubscriptionImportProgress) : BrinkOnboardingImport
    data class Failed(val detail: String?, val notice: BrinkNotice? = null) : BrinkOnboardingImport
}
