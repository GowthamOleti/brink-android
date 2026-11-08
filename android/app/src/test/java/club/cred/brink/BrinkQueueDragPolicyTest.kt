package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkQueueDragPolicyTest {
    @Test fun dropCommitsThePreviewIndexOnlyForTheOriginalQueue() {
        val original = listOf("a", "b", "c")
        assertEquals(2, BrinkQueueDragPolicy.dropIndex(original, original, listOf("b", "c", "a"), "a"))
        assertNull(BrinkQueueDragPolicy.dropIndex(original, original, original, "a"))
    }

    @Test fun externalQueueChangesInvalidateTheDropRatherThanOverwritingNewPlaybackOrder() {
        val original = listOf("a", "b", "c")
        val preview = listOf("b", "c", "a")
        for (changed in listOf(listOf("b", "c"), listOf("a", "c", "b"), original + "d")) {
            assertNull(BrinkQueueDragPolicy.dropIndex(original, changed, preview, "a"))
        }
    }

    @Test fun incompleteOrDuplicatePreviewsAndMissingDraggedEpisodesCannotCommit() {
        val original = listOf("a", "b", "c")
        assertNull(BrinkQueueDragPolicy.dropIndex(original, original, listOf("b", "a"), "a"))
        assertNull(BrinkQueueDragPolicy.dropIndex(original, original, listOf("b", "a", "a"), "a"))
        assertNull(BrinkQueueDragPolicy.dropIndex(original, original, listOf("b", "c", "a"), "absent"))
    }
}
