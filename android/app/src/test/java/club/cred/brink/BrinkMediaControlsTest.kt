package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkMediaControlsTest {
    @Test fun orderedChoicesAreLenientOnDeviceAndStrictInBackups() {
        assertEquals(listOf(BrinkMediaAction.Like, BrinkMediaAction.Speed), BrinkOrderedChoices.decode("Like,Unknown,Speed,Like", BrinkMediaAction.defaultOrder))
        assertEquals(BrinkMediaAction.defaultOrder, BrinkOrderedChoices.decode(null, BrinkMediaAction.defaultOrder))
        assertEquals(emptyList<BrinkMediaAction>(), BrinkOrderedChoices.decode("", BrinkMediaAction.defaultOrder))
        assertEquals("Speed,Like", BrinkOrderedChoices.encode(listOf(BrinkMediaAction.Speed, BrinkMediaAction.Like)))
        assertTrue(runCatching { BrinkOrderedChoices.strict<BrinkMediaAction>(listOf("Speed", "Speed")) }.isFailure)
        assertTrue(runCatching { BrinkOrderedChoices.strict<BrinkMediaAction>(listOf("Loud")) }.isFailure)
    }

    @Test fun moveClampsAndIgnoresMissingEntries() {
        val order = listOf("a", "b", "c")
        assertEquals(listOf("b", "a", "c"), BrinkOrderedChoices.move(order, "b", -1))
        assertEquals(listOf("a", "c", "b"), BrinkOrderedChoices.move(order, "b", 5))
        assertSame(order, BrinkOrderedChoices.move(order, "a", -1))
        assertSame(order, BrinkOrderedChoices.move(order, "z", 1))
    }

    @Test fun mediaLayoutFollowsOrderAndHidesQueueActionsWithoutANextEpisode() {
        val settings = BrinkPlaybackSettings(mediaActions = listOf(BrinkMediaAction.Archive, BrinkMediaAction.Speed, BrinkMediaAction.NextEpisode))
        val withNext = BrinkMediaButtonPolicy.layout(settings, hasNext = true)
        assertEquals(listOf(BrinkMediaSlot.Back, BrinkMediaSlot.Forward), withNext.take(2).map { it.slot })
        assertTrue(withNext.take(2).all { it.skip })
        assertEquals(listOf(BrinkMediaAction.Archive, BrinkMediaAction.Speed, BrinkMediaAction.NextEpisode), withNext.drop(2).map { it.action })
        assertEquals(listOf(BrinkMediaAction.Speed), BrinkMediaButtonPolicy.layout(settings, hasNext = false).drop(2).map { it.action })
        assertEquals(2, BrinkMediaButtonPolicy.layout(settings.copy(mediaActionsVisible = false), hasNext = true).size)
    }

    @Test fun trackStyleButtonsUsePreviousAndNextEpisodeWithoutDuplicatingIt() {
        val settings = BrinkPlaybackSettings(skipButtonsInNotification = false)
        val layout = BrinkMediaButtonPolicy.layout(settings, hasNext = true)
        assertEquals(BrinkMediaButtonSpec(BrinkMediaSlot.Back, null), layout[0])
        assertEquals(BrinkMediaButtonSpec(BrinkMediaSlot.Forward, BrinkMediaAction.NextEpisode), layout[1])
        assertEquals(1, layout.count { it.action == BrinkMediaAction.NextEpisode })
        assertNull(BrinkMediaButtonPolicy.layout(settings, hasNext = false).firstOrNull { it.slot == BrinkMediaSlot.Forward })
    }

    @Test fun speedButtonCyclesPresets() {
        assertEquals(1.2f, BrinkMediaButtonPolicy.nextSpeed(1f))
        assertEquals(1.5f, BrinkMediaButtonPolicy.nextSpeed(1.3f))
        assertEquals(1f, BrinkMediaButtonPolicy.nextSpeed(2f))
        assertEquals(1f, BrinkMediaButtonPolicy.nextSpeed(.5f))
        assertEquals(1f, BrinkMediaButtonPolicy.nextSpeed(3f))
    }

    @Test fun threeSwipeActionsFitTheRevealedAreaEvenAtFractionalDensity() {
        for (width in listOf(720f, 993f, 1080f, 2100f)) {
            val open = -BrinkSwipeTrayPolicy.anchors(width, 220.5f, 0, 3).getValue(BrinkSwipeTray.EndOpen)
            val occupied = 3 * BrinkSwipeTrayPolicy.actionWidth(width, 220.5f, 3)
            assertEquals(open, occupied.toFloat(), 3f)
        }
    }

    @Test fun swipeActionsNeverExtendUnderTheRowAtRest() {
        for (density in listOf(1f, 1.5f, 2.625f, 3f, 3.375f)) {
            for (widthDp in 288..880 step 7) for (count in 1..3) {
                val width = widthDp * density
                val preferred = 84f * density
                val anchors = BrinkSwipeTrayPolicy.anchors(width, preferred, count, count)
                val button = BrinkSwipeTrayPolicy.actionWidth(width, preferred, count)
                val exposed = anchors.getValue(BrinkSwipeTray.StartOpen)
                assertEquals(exposed, -anchors.getValue(BrinkSwipeTray.EndOpen), 0f)
                assertTrue(button * count <= exposed)
                assertTrue(exposed - button * count < count)
                assertTrue(button >= 48f * density)
            }
        }
    }

    @Test fun swipeLabelsAdaptToNarrowRowsAndLargeType() {
        assertTrue(BrinkSwipeTrayPolicy.fitsLabels(76f, 1f))
        assertFalse(BrinkSwipeTrayPolicy.fitsLabels(57f, 1f))
        assertFalse(BrinkSwipeTrayPolicy.fitsLabels(76f, 1.5f))
    }

    @Test fun swipeTrayAnchorsOpenToButtonsAndCommitAtFullWidth() {
        val anchors = BrinkSwipeTrayPolicy.anchors(1000f, 200f, leading = 2, trailing = 1)
        assertEquals(0f, anchors.getValue(BrinkSwipeTray.Closed))
        assertEquals(400f, anchors.getValue(BrinkSwipeTray.StartOpen))
        assertEquals(1000f, anchors.getValue(BrinkSwipeTray.StartCommit))
        assertEquals(-200f, anchors.getValue(BrinkSwipeTray.EndOpen))
        assertEquals(-1000f, anchors.getValue(BrinkSwipeTray.EndCommit))
        assertEquals(360f, BrinkSwipeTrayPolicy.anchors(600f, 200f, 2, 0).getValue(BrinkSwipeTray.StartOpen)) // never past 60%
        assertFalse(BrinkSwipeTrayPolicy.anchors(600f, 200f, 0, 0).containsKey(BrinkSwipeTray.EndOpen))
        assertEquals(setOf(BrinkSwipeTray.Closed), BrinkSwipeTrayPolicy.anchors(0f, 200f, 2, 2).keys)
        val noLeadingFull = BrinkSwipeTrayPolicy.anchors(1000f, 200f, leading = 1, trailing = 2, leadingFull = false)
        assertTrue(noLeadingFull.containsKey(BrinkSwipeTray.StartOpen))
        assertFalse(noLeadingFull.containsKey(BrinkSwipeTray.StartCommit))
        assertTrue(noLeadingFull.containsKey(BrinkSwipeTray.EndCommit))
    }

    @Test fun batchTwoSettingsSurviveBackupAndRejectInvalidLists() {
        val value = BrinkPlaybackSettings(mediaActionsVisible = false, mediaActions = listOf(BrinkMediaAction.Like),
            skipButtonsInNotification = false, hideNotificationOnPause = true, lockScreenArtwork = false,
            shelf = listOf(BrinkShelfItem.Share, BrinkShelfItem.Like), newEpisodeActions = listOf(BrinkNewEpisodeAction.Archive))
        assertEquals(value, BrinkPlaybackSettingsBackupCodec.decode(BrinkPlaybackSettingsBackupCodec.encode(value)))
        val legacy = BrinkPlaybackSettingsBackupCodec.decode(org.json.JSONObject())
        assertEquals(BrinkShelfItem.defaultOrder, legacy.shelf)
        assertEquals(BrinkNewEpisodeAction.defaultSelection, legacy.newEpisodeActions)
        assertTrue(legacy.mediaActionsVisible && legacy.skipButtonsInNotification && legacy.lockScreenArtwork && !legacy.hideNotificationOnPause)
        fun rejects(key: String, value: Any) = assertTrue(runCatching { BrinkPlaybackSettingsBackupCodec.decode(org.json.JSONObject().put(key, value)) }.isFailure)
        rejects("shelf", "Like")
        rejects("shelf", org.json.JSONArray(listOf("Like", "Teleport")))
        rejects("mediaActions", org.json.JSONArray(listOf("Speed", "Speed")))
        rejects("newEpisodeActions", org.json.JSONArray(listOf("Play", "PlayNext", "PlayLast", "Download")))
        assertTrue(runCatching { BrinkPlaybackSettings(newEpisodeActions = BrinkNewEpisodeAction.entries).validated() }.isFailure)
    }
}
