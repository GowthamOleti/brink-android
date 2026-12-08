package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class BrinkPlayerShortcutOrderTest {
    @Test fun defaultsAndIntentionalEmptyListSurviveRestart() {
        assertEquals(BrinkPlayerShortcutOrder.defaults, BrinkPlayerShortcutOrder.decode(null))
        assertEquals(emptyList<BrinkPlayerButton>(), BrinkPlayerShortcutOrder.decode(""))
    }

    @Test fun moreActionsCanReplaceAndReorderDefaultShortcuts() {
        val reduced = BrinkPlayerShortcutOrder.toggle(BrinkPlayerShortcutOrder.defaults, BrinkPlayerButton.Share, false)
        val added = BrinkPlayerShortcutOrder.toggle(reduced, BrinkPlayerButton.Chapters, true)
        val moved = BrinkOrderedChoices.move(added, BrinkPlayerButton.Chapters, -1)
        assertFalse(BrinkPlayerButton.Share in moved)
        assertEquals(BrinkPlayerButton.Chapters, moved[moved.lastIndex - 1])
        assertEquals(moved, BrinkPlayerShortcutOrder.decode(BrinkOrderedChoices.encode(moved)))
    }

    @Test fun unavailableActionsAreHiddenWithoutLosingTheirPosition() {
        val saved = listOf(BrinkPlayerButton.Download, BrinkPlayerButton.Like, BrinkPlayerButton.Chapters)
        assertEquals(listOf(BrinkPlayerButton.Like),
            BrinkPlayerShortcutOrder.visible(saved) { it == BrinkPlayerButton.Like })
        assertEquals(saved, BrinkPlayerShortcutOrder.visible(saved) { true })
    }

    @Test fun staleDuplicateAndNonShortcutKeysAreIgnored() {
        assertEquals(listOf(BrinkPlayerButton.Download, BrinkPlayerButton.Speed),
            BrinkPlayerShortcutOrder.decode("TyPo,Download,Close,Download,Speed"))
    }

    @Test fun compactPortraitMovesNotesQueueAndMoreTogetherWithoutLosingCastOrClose() {
        assertEquals(listOf(BrinkPlayerButton.Close, BrinkPlayerButton.Output), BrinkPlayerButtonLayout.top(true, true))
        assertEquals(listOf(BrinkPlayerButton.Close), BrinkPlayerButtonLayout.top(false, true))
        assertEquals(listOf(BrinkPlayerButton.Notes, BrinkPlayerButton.Queue, BrinkPlayerButton.More), BrinkPlayerButtonLayout.reachableActions)
    }
}
