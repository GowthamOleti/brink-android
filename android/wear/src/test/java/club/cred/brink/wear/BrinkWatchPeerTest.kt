package club.cred.brink.wear

import club.cred.brink.wear.protocol.*
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class BrinkWatchPeerTest {
    private fun library() = BrinkWatchLibrary(Files.createTempDirectory("brink-peer-test").toFile()).apply {
        add(BrinkRemoteEpisode("episode", "Title", "Show", 60000, ""), 1, phoneTransfer = true)
    }
    private fun stamp(position: Long = 0, token: String = "a".repeat(64)) = BrinkPeerStamp("generation", token, position, false)
    private fun reply(sent: BrinkPeerChange, position: Long = 0, status: BrinkPeerStatus = BrinkPeerStatus.Ok) =
        BrinkPeerProgress(sent.id, sent.replica, sent.sequence, status, stamp(position))

    @Test fun aNewLocalEditSurvivesAnInFlightAcknowledgementAndReopen() {
        val library = library()
        val initial = library.syncChanges().single()
        library.applySync(initial, reply(initial), null)
        library.recordProgress("episode", 10000, 1000)
        val sent = library.syncChanges().single()
        library.recordProgress("episode", 20000, 2000)
        library.applySync(sent, reply(sent, 10000), null)
        val saved = library.find("episode")!!
        assertEquals(20000L, saved.positionMs)
        assertEquals(3000L, saved.listenedMs)
        assertEquals(1000L, saved.acknowledgedListeningMs)
        assertEquals(sent.sequence, saved.acknowledgedSequence)
        val reopened = BrinkWatchLibrary(library.audioFile("episode").parentFile!!)
        assertEquals(saved, reopened.find("episode"))
        assertTrue(reopened.syncChanges().single().dirty)
    }

    @Test fun readOnlyPullCannotMoveAnActiveWatchPlayer() {
        val library = library()
        val sent = library.syncChanges().single()
        library.applySync(sent, reply(sent, 30000), "episode")
        assertEquals(0L, library.find("episode")!!.positionMs)
        library.applySync(sent, reply(sent, 30000), null)
        assertEquals(30000L, library.find("episode")!!.positionMs)
    }

    @Test fun aLateAcknowledgementCannotTouchARemovedAndResavedCopy() {
        val library = library()
        library.recordProgress("episode", 10000, 1000)
        val old = library.find("episode")!!
        val sent = library.syncChanges().single()
        library.partFileFor(old).writeBytes(byteArrayOf(1))
        library.remove("episode")
        library.add(BrinkRemoteEpisode("episode", "New", "Show", 60000, ""), 2, phoneTransfer = true)
        val replacement = library.find("episode")!!
        val newPart = library.partFileFor(replacement).apply { writeBytes(byteArrayOf(2)) }
        library.applySync(sent, reply(sent, 50000), null)
        assertEquals(replacement, library.find("episode"))
        assertFalse(library.publishDownloaded(old, 1))
        assertArrayEquals(byteArrayOf(2), newPart.readBytes())
    }

    @Test fun conflictsRemainUnpushedUntilTheListenerChooses() {
        val library = library()
        library.recordProgress("episode", 10000, 1000)
        val sent = library.syncChanges().single()
        library.applySync(sent, reply(sent, 40000, BrinkPeerStatus.Conflict), null)
        assertFalse(library.syncChanges().single().dirty)
        val probe = library.syncChanges().single()
        library.applySync(probe, reply(probe, 45000), null)
        assertEquals(BrinkPeerStatus.Conflict, library.find("episode")!!.syncStatus)
        library.resolveConflict("episode", keepWatch = true)
        assertTrue(library.syncChanges().single().let { it.force && it.dirty })
        library.resolveConflict("episode", keepWatch = false)
        assertEquals(45000L, library.find("episode")!!.positionMs)
        assertFalse(library.syncChanges().single().dirty)
    }

    @Test fun legacyPlayedEntriesGetDurableIdentitiesWithoutSilentOverwrite() {
        val directory = Files.createTempDirectory("brink-v1-test").toFile()
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            fun text(value: String) { val utf = value.toByteArray(); out.writeShort(utf.size); out.write(utf) }
            out.writeInt(0x42574C49); out.writeByte(1); out.writeByte(1)
            text("episode"); text("Title"); text("Show"); out.writeLong(BrinkWearPeerProtocol.MAX_TIME_MS + 1); text("https://example.invalid/audio")
            out.writeByte(0); out.writeLong(3); out.writeLong(100); out.writeLong(10000); out.writeBoolean(false); text(""); out.writeLong(1)
        }
        java.io.File(directory, "library.bin").writeBytes(bytes.toByteArray())
        java.io.File(directory, BrinkWatchStoragePolicy.fileStem("episode") + ".part").writeBytes(byteArrayOf(1, 2, 3))
        val migrated = BrinkWatchLibrary(directory)
        val entry = migrated.find("episode")!!
        assertEquals(BrinkWearPeerProtocol.MAX_TIME_MS + 1, entry.durationMs)
        assertEquals(1L, entry.sequence)
        assertNull(entry.base)
        assertTrue(migrated.syncChanges().single().dirty)
        assertArrayEquals(byteArrayOf(1, 2, 3), migrated.partFileFor(entry).readBytes())
        assertEquals(entry, BrinkWatchLibrary(directory).find("episode"))
    }
}
