package club.cred.brink

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * The library file Android's cloud backup carries. The library database keeps the episode catalogue next to the
 * listener's own data and passes Android's 25 MB backup quota at a few hundred shows (2.6 GB at 524), and then the
 * whole backup failed: a reinstall or a new phone restored nothing, or a library months out of date. Cloud backups
 * leave the database out and carry this file instead, the same trimmed backup as "Export backup file" (follows, likes,
 * Up Next, playlists, bookmarks, progress and preferences; 3.6 MB at 524 shows). It exists only while Android takes a
 * backup, or after Android restores one until the library has been restored from it.
 */
internal object BrinkAndroidBackup {
    private const val DIRECTORY = "android-backup"
    private const val NAME = "library.json"
    fun file(context: Context): File = File(File(context.filesDir, DIRECTORY), NAME)

    /** The file Android restored at install, if any. */
    fun restoredFile(context: Context): File? = file(context).takeIf { it.isFile && it.length() > 0 }

    suspend fun write(context: Context) {
        val target = file(context)
        val folder = checkNotNull(target.parentFile).apply { mkdirs() }
        val staged = File(folder, "$NAME.tmp")
        BrinkBackupSnapshot.afterPendingWrites(context, trimCatalog = true).use { prepared ->
            staged.outputStream().use(prepared::copyTo)
        }
        check(staged.renameTo(target)) { "The Android backup file could not be written" }
    }
}

/**
 * Writes [BrinkAndroidBackup]'s file just before Android copies the app's files, then removes it. Device-to-device
 * transfers have no quota and copy the database itself (see data_extraction_rules), so they skip the file.
 * Android runs this with the base Application class; the snapshot needs only a Context.
 */
class BrinkBackupAgent : BackupAgent() {
    override fun onFullBackup(data: FullBackupDataOutput) {
        val transfer = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            data.transportFlags and FLAG_DEVICE_TO_DEVICE_TRANSFER != 0
        try {
            // If the snapshot cannot be built, back up the rest rather than nothing.
            if (!transfer) runCatching { runBlocking { BrinkAndroidBackup.write(this@BrinkBackupAgent) } }
            super.onFullBackup(data)
        } finally {
            BrinkAndroidBackup.file(this).delete()
            File(BrinkAndroidBackup.file(this).parentFile, "library.json.tmp").delete()
        }
    }

    // Full backups only (fullBackupOnly in the manifest); the key-value callbacks are never used.
    override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput?, newState: ParcelFileDescriptor?) = Unit
    override fun onRestore(data: BackupDataInput?, appVersionCode: Int, newState: ParcelFileDescriptor?) = Unit
}
