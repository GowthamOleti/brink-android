package club.cred.brink

import android.graphics.BitmapFactory
import java.io.File
import java.io.InputStream

internal object BrinkLocalArtwork {
    private const val MAX_BYTES = 5L * 1024 * 1024

    /** Return a new private file only after copying and validating it. */
    fun stage(folder: File, input: InputStream, checkActive: () -> Unit): File {
        folder.mkdirs()
        val file = File.createTempFile("cover-", ".image", folder)
        try {
            file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    checkActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    check(total <= MAX_BYTES) { "Choose an image smaller than 5 MB" }
                    output.write(buffer, 0, read)
                }
                check(total > 0) { "The image is empty" }
                output.fd.sync()
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            check(bounds.outWidth > 0 && bounds.outHeight > 0) { "The image could not be read" }
            return file
        } catch (failure: Throwable) {
            file.delete()
            throw failure
        }
    }
}
