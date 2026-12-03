package club.cred.brink

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class BrinkBookmarkFolder(val id: String, val name: String)

/** Folder names and bookmark membership are stored apart from the bookmark bank so moving a
 * moment writes only its membership row, even when the listener has thousands of saved notes. */
internal class BrinkBookmarkFolderStore(private val context: Context) {
    fun folders(): List<BrinkBookmarkFolder> =
        decodeFolders(BrinkStorage.read(context, FOLDERS)?.let(::JSONArray) ?: JSONArray())

    fun folderFor(episodeId: String, positionMs: Long): String? =
        BrinkStorage.read(context, membershipKey(episodeId, positionMs))

    fun create(name: String): BrinkBookmarkFolder = BrinkStorage.transaction(context) {
        val title = validName(name.trim())
        val current = folders()
        current.firstOrNull { it.name.equals(title, ignoreCase = true) }?.let { return@transaction it }
        brinkRequire(current.size < MAX_FOLDERS, R.string.brink_ui2_bookmark_folders_too_many)
        BrinkBookmarkFolder(UUID.randomUUID().toString(), title).also { saveFolders(current + it) }
    }

    fun rename(id: String, name: String) = BrinkStorage.transaction(context) {
        val title = validName(name.trim())
        val current = folders()
        brinkRequire(current.any { it.id == id }, R.string.brink_ui2_bookmark_folder_unavailable)
        brinkRequire(current.none { it.id != id && it.name.equals(title, ignoreCase = true) }, R.string.brink_ui2_bookmark_folder_name_taken)
        saveFolders(current.map { if (it.id == id) it.copy(name = title) else it })
    }

    fun delete(id: String) = BrinkStorage.transaction(context) {
        val current = folders()
        if (current.any { it.id == id }) {
            clearMembership(id)
            saveFolders(current.filterNot { it.id == id })
        }
    }

    fun move(bookmark: Bookmark, folderId: String?) = BrinkStorage.transaction(context) {
        brinkRequire(folderId == null || folders().any { it.id == folderId }, R.string.brink_ui2_bookmark_folder_unavailable)
        val current = folderFor(bookmark.episodeId, bookmark.positionMs)
        if (current != folderId) {
            if (folderId == null) removeMembership(bookmark)
            else BrinkStorage.write(context, membershipKey(bookmark.episodeId, bookmark.positionMs), folderId)
        }
    }

    fun removeMembership(bookmark: Bookmark) {
        BrinkStorage.removeCollectionRecord(context, membershipKey(bookmark.episodeId, bookmark.positionMs))
    }

    /** Copy just the portable folder field onto a fresh backup row from the existing bookmark bank. */
    fun exportMembership(row: JSONObject, availableFolders: Set<String>): JSONObject {
        row.remove(FOLDER_FIELD)
        if (availableFolders.isNotEmpty()) {
            folderFor(row.getString("episode"), row.getLong("position"))
                ?.takeIf { it in availableFolders }?.let { row.put(FOLDER_FIELD, it) }
        }
        return row
    }

    /** The validated document may omit folders. Restore those legacy libraries as entirely unfiled. */
    fun replace(document: JSONObject): JSONArray = BrinkStorage.transaction(context) {
        val folders = foldersFromDocument(document)
        val ids = folders.mapTo(HashSet()) { it.id }
        val source = document.getJSONArray("bookmarks")
        clearMembership(null)
        saveFolders(folders)
        if ((0 until source.length()).none { source.getJSONObject(it).has(FOLDER_FIELD) }) return@transaction source
        JSONArray().apply {
            for (index in 0 until source.length()) {
                val row = source.getJSONObject(index)
                val folderId = row.opt(FOLDER_FIELD) as? String
                if (folderId != null && folderId in ids) BrinkStorage.write(context,
                    membershipKey(row.getString("episode"), row.getLong("position")), folderId)
                put(withoutFolder(row))
            }
        }
    }

    private fun saveFolders(folders: List<BrinkBookmarkFolder>) {
        BrinkStorage.write(context, FOLDERS, encodeFolders(folders).toString())
    }

    private fun clearMembership(folderId: String?) = BrinkStorage.removeBookmarkFolderMemberships(context, folderId)

    companion object {
        const val PREFIX = "bookmark-folders-v1/"
        const val MEMBERS = PREFIX + "member/"
        const val DOCUMENT_FIELD = "bookmarkFolders"
        const val FOLDER_FIELD = "folderId"
        private const val FOLDERS = PREFIX + "folders"
        const val MAX_NAME = 80
        private const val MAX_FOLDERS = 500

        // Fixed position prefix means arbitrary feed episode IDs, including slashes, never collide.
        private fun membershipKey(episodeId: String, positionMs: Long): String = "$MEMBERS$positionMs/$episodeId"

        private fun validName(name: String): String = name.also {
            brinkRequire(it.isNotBlank() && it.length <= MAX_NAME, R.string.brink_ui2_bookmark_folder_name_length)
        }

        fun encodeFolders(folders: List<BrinkBookmarkFolder>): JSONArray = JSONArray().apply {
            folders.forEach { put(JSONObject().put("id", it.id).put("name", it.name)) }
        }

        fun withoutFolder(row: JSONObject): JSONObject = if (!row.has(FOLDER_FIELD)) row else JSONObject().apply {
            row.keys().forEach { if (it != FOLDER_FIELD) put(it, row.get(it)) }
        }

        fun foldersFromDocument(document: JSONObject): List<BrinkBookmarkFolder> =
            if (document.has(DOCUMENT_FIELD)) decodeFolders(document.getJSONArray(DOCUMENT_FIELD)) else emptyList()

        private fun decodeFolders(rows: JSONArray): List<BrinkBookmarkFolder> {
            require(rows.length() <= MAX_FOLDERS) { "Too many bookmark folders" }
            val ids = HashSet<String>()
            return List(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                val id = row.opt("id") as? String ?: throw IllegalArgumentException("Invalid bookmark folder ID")
                require(id.isNotBlank() && id.length <= 80 && ids.add(id)) { "Invalid or duplicate bookmark folder ID" }
                val name = row.opt("name") as? String ?: throw IllegalArgumentException("Invalid bookmark folder name")
                BrinkBookmarkFolder(id, validName(name))
            }
        }
    }
}
