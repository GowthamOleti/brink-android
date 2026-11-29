package club.cred.brink

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The hand-curated baseline profile matches classes by name. A page whose file class it misses runs in the interpreter
 * until the phone compiles it days later: Library → Downloads, Bookmarks and Playlists took 45–133 ms for their first
 * frame on a Pixel 7 against 30–52 ms compiled. Renaming a file must not drop its page out of the profile.
 */
class BrinkBaselineProfileTest {
    private val rules = File("src/main/baseline-prof.txt").readLines()
        .mapNotNull { Regex("""^HSPL(club/cred/brink/[^;]+);""").find(it.trim())?.groupValues?.get(1) }
        .map { rule -> Regex(rule.split("*").joinToString("[^/]*") { Regex.escape(it) }) }

    @Test fun everydayPagesAreCompiledAheadOfTime() {
        // Kotlin file classes (and objects) behind Library and its cards, Home, Up Next, show pages and the player.
        val pages = mapOf(
            "BrinkLibraryScreen.kt" to "BrinkLibraryScreenKt", "BrinkLibraryCollections.kt" to "BrinkLibraryCollectionsKt",
            "BrinkFoldersUI.kt" to "BrinkFoldersUIKt", "BrinkDownloadsScreen.kt" to "BrinkDownloadsScreenKt",
            "BrinkBookmarksScreen.kt" to "BrinkBookmarksScreenKt", "BrinkBookmarkComponents.kt" to "BrinkBookmarkComponentsKt",
            "BrinkPlaylists.kt" to "BrinkPlaylistsKt", "BrinkPlaylistGrid.kt" to "BrinkPlaylistGridKt",
            "BrinkSavedEpisodeCollection.kt" to "BrinkSavedEpisodeCollectionKt", "BrinkShowCover.kt" to "BrinkShowCoverKt",
            "BrinkSkeleton.kt" to "BrinkSkeletonKt", "thirdparty/PocketCastsUi.kt" to "thirdparty/PocketCastsUiKt",
            "BrinkInboxHome.kt" to "BrinkInboxHomeKt", "BrinkUpNext.kt" to "BrinkUpNextKt", "BrinkScreens.kt" to "BrinkScreensKt",
            "BrinkMotion.kt" to "BrinkMotionKt",
        )
        val sources = File("src/main/java/club/cred/brink")
        val gone = pages.keys.filterNot { File(sources, it).isFile }
        assertTrue("Update this list: no such source file $gone", gone.isEmpty())
        val missing = pages.values.filterNot { type -> rules.any { it.matches("club/cred/brink/$type") } }
        assertTrue("Not compiled by baseline-prof.txt: $missing", missing.isEmpty())
    }
}
