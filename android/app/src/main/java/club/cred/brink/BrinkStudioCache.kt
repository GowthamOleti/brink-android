package club.cred.brink

import android.util.AtomicFile
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/** One atomic generation for the unshifted words and their proof. Never persist listener-specific shifts. */
internal object BrinkStudioCache {
    data class Entry(val words: List<TranscriptCue>, val proof: BrinkAudioProof?)

    @Synchronized
    fun read(file: File, scope: String, version: String): Entry? {
        if (!file.exists() || file.length() > BrinkTranscriptCache.MAX_BYTES) return null
        return runCatching {
            DataInputStream(AtomicFile(file).openRead().buffered()).use { input ->
                if (input.readUTF() != scope || input.readUTF() != version) return null
                val proof = if (!input.readBoolean()) null else {
                    val size = input.readLong()
                    val count = input.readInt()
                    require(count in 1..256)
                    BrinkAudioProof(size, List(count) {
                        BrinkAudioProof.Part(input.readLong(), input.readLong(), input.readDouble(), input.readUTF(), input.readUTF())
                    }).also { require(it.valid(it.parts.last().end)) }
                }
                val count = input.readInt()
                require(count in 1..BrinkCloudTranscripts.MAX_WORDS)
                Entry(List(count) { TranscriptCue(input.readLong(), input.readLong(), input.readUTF()) }, proof)
            }
        }.getOrNull()
    }

    @Synchronized
    fun write(file: File, scope: String, version: String, entry: Entry) {
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            val output = DataOutputStream(stream.buffered())
            output.writeUTF(scope)
            output.writeUTF(version)
            output.writeBoolean(entry.proof != null)
            entry.proof?.let { proof ->
                output.writeLong(proof.bytes)
                output.writeInt(proof.parts.size)
                for (part in proof.parts) {
                    output.writeLong(part.offset)
                    output.writeLong(part.length)
                    output.writeDouble(part.end)
                    output.writeUTF(part.digest)
                    output.writeUTF(part.locator)
                }
            }
            output.writeInt(entry.words.size)
            for (word in entry.words) {
                output.writeLong(word.startMs)
                output.writeLong(word.endMs)
                output.writeUTF(word.text)
                if (output.size() > BrinkTranscriptCache.MAX_BYTES) throw java.io.IOException("Studio cache limit exceeded")
            }
            output.flush()
            atomic.finishWrite(stream)
        } catch (failure: Exception) {
            atomic.failWrite(stream)
            throw failure
        }
    }
}
