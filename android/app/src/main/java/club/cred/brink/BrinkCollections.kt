package club.cred.brink

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Folder membership is ordered show identity only, never episode bodies or mutable playback data. */
data class BrinkFolder(val id: String, val name: String, val showIds: List<String> = emptyList())
data class BrinkCollections(
    val folders: List<BrinkFolder> = emptyList(),
    val smartPlaylists: List<BrinkSmartPlaylist> = emptyList(),
)

/** Small manifest and independent entity rows. Call on the persistence writer; saves are atomic. */
internal class BrinkCollectionsStore(private val context: Context) {
    private var cachedManifest: String? = null
    private var cachedValue: BrinkCollections? = null
    fun snapshot(): BrinkCollections = BrinkStorage.transaction(context) {
        val manifest = BrinkStorage.read(context, MANIFEST) ?: return@transaction BrinkCollections()
        if (manifest == cachedManifest) cachedValue?.let { return@transaction it }
        val root = JSONObject(manifest)
        require(root.getInt("version") == 1) { "Unsupported saved collection version" }
        val folders = ids(root, "folders").map { id ->
            decodeFolder(JSONObject(requireNotNull(BrinkStorage.read(context, key("folder", id))) { "A saved folder is missing" })).also {
                require(it.id == id) { "Saved folder identity does not match its index" }
            }
        }
        val smart = ids(root, "smartPlaylists").map { id ->
            BrinkSmartPlaylistCodec.decode(JSONObject(requireNotNull(BrinkStorage.read(context, key("smart", id))) { "A saved smart playlist is missing" })).also {
                require(it.id == id) { "Saved smart playlist identity does not match its index" }
            }
        }
        validate(BrinkCollections(folders, smart)).also { cachedManifest = manifest; cachedValue = it }
    }

    fun save(value: BrinkCollections) = BrinkStorage.transaction(context) {
        validate(value)
        val previousManifest = BrinkStorage.read(context, MANIFEST)
        val old = snapshot()
        if (old == value && previousManifest != null) return@transaction
        val oldFolders = old.folders.associateBy { it.id }
        val oldSmart = old.smartPlaylists.associateBy { it.id }
        value.folders.forEach { folder -> if (oldFolders[folder.id] != folder)
            BrinkStorage.write(context, key("folder", folder.id), folderJson(folder).toString()) }
        value.smartPlaylists.forEach { playlist -> if (oldSmart[playlist.id] != playlist)
            BrinkStorage.write(context, key("smart", playlist.id), BrinkSmartPlaylistCodec.encode(playlist).toString()) }
        val remainingFolders = value.folders.mapTo(HashSet()) { it.id }
        val remainingSmart = value.smartPlaylists.mapTo(HashSet()) { it.id }
        old.folders.filterNot { it.id in remainingFolders }.forEach { BrinkStorage.removeCollectionRecord(context, key("folder", it.id)) }
        old.smartPlaylists.filterNot { it.id in remainingSmart }.forEach {
            BrinkStorage.removeCollectionRecord(context, key("smart", it.id))
            BrinkStorage.removeCollectionRecord(context, smartMembershipKey(it.id))
        }
        val manifest = JSONObject().put("version", 1).put("generation", java.util.UUID.randomUUID().toString())
            .put("folders", JSONArray(value.folders.map { it.id })).put("smartPlaylists", JSONArray(value.smartPlaylists.map { it.id })).toString()
        BrinkStorage.write(context, MANIFEST, manifest)
        cachedManifest = manifest; cachedValue = value
    }

    companion object {
        const val PREFIX = "collections-v1/"
        private const val MANIFEST = PREFIX + "manifest"
        private const val MAX_COLLECTIONS = 500
        private const val MAX_MEMBERS = 10_000
        private const val MAX_CHARS = 1024 * 1024
        internal fun smartMembershipKey(id: String) = key("smart-membership", id)
        private fun key(kind: String, id: String): String = PREFIX + kind + "/" + MessageDigest.getInstance("SHA-256")
            .digest(id.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        private fun identifier(raw: Any?): String = (raw as? String)?.also {
            require(it.isNotBlank() && it.length <= 4096) { "Invalid collection or show ID" }
        } ?: throw IllegalArgumentException("Collection IDs must be text")
        private fun ids(root: JSONObject, field: String): List<String> {
            val rows = root.opt(field) as? JSONArray ?: throw IllegalArgumentException("$field must be a list")
            require(rows.length() <= MAX_MEMBERS) { "Too many collection members" }
            return List(rows.length()) { identifier(rows.opt(it)) }.also { require(it.distinct().size == it.size) { "Duplicate collection members" } }
        }
        internal fun folderJson(value: BrinkFolder): JSONObject = JSONObject().put("id", value.id).put("name", value.name).put("showIds", JSONArray(value.showIds))
        private fun decodeFolder(json: JSONObject): BrinkFolder = BrinkFolder(identifier(json.opt("id")),
            json.opt("name") as? String ?: throw IllegalArgumentException("Folder name must be text"), ids(json, "showIds"))
        fun encode(value: BrinkCollections): JSONObject = JSONObject()
            .put("folders", JSONArray().apply { value.folders.forEach { put(folderJson(it)) } })
            .put("smartPlaylists", JSONArray().apply { value.smartPlaylists.forEach { put(BrinkSmartPlaylistCodec.encode(it)) } })
        fun decode(json: JSONObject): BrinkCollections {
            fun rows(name: String): JSONArray = if (!json.has(name)) JSONArray() else json.opt(name) as? JSONArray
                ?: throw IllegalArgumentException("$name must be a list")
            val folders = rows("folders"); val smart = rows("smartPlaylists")
            require(folders.length() + smart.length() <= MAX_COLLECTIONS) { "At most $MAX_COLLECTIONS folders and smart playlists are supported" }
            return validate(BrinkCollections(
                List(folders.length()) { decodeFolder(folders.opt(it) as? JSONObject ?: throw IllegalArgumentException("A folder must be an object")) },
                List(smart.length()) { BrinkSmartPlaylistCodec.decode(smart.opt(it) as? JSONObject ?: throw IllegalArgumentException("A smart playlist must be an object")) },
            ))
        }
        fun validate(value: BrinkCollections, knownShow: ((String) -> Boolean)? = null): BrinkCollections {
            if (value.folders.size + value.smartPlaylists.size > MAX_COLLECTIONS)
                throw BrinkUserArgumentFailure(BrinkNotice.plural(R.plurals.brink_ui2_collections_limit, MAX_COLLECTIONS))
            val allIds = value.folders.map { identifier(it.id) } + value.smartPlaylists.map { identifier(it.id) }
            require(allIds.distinct().size == allIds.size) { "Collection IDs must be unique" }
            val members = HashSet<String>()
            value.folders.forEach { folder ->
                brinkRequire(folder.name.isNotBlank() && folder.name.length <= 80, R.string.brink_ui2_folder_name_length)
                brinkRequire(folder.showIds.size <= MAX_MEMBERS, R.string.brink_ui2_folder_too_many_shows)
                folder.showIds.forEach { id ->
                    identifier(id)
                    brinkRequire(members.add(id), R.string.brink_ui2_folder_show_once)
                    require(knownShow == null || knownShow(id)) { "A folder references an unknown show" }
                }
            }
            val folders = value.folders.mapTo(HashSet()) { it.id }
            value.smartPlaylists.forEach {
                it.validated()
                BrinkSmartPlaylistCodec.validateRefs(it, knownShow ?: { true }, folders)
            }
            brinkRequire(encode(value).toString().length <= MAX_CHARS, R.string.brink_ui2_collections_too_large)
            return value
        }
        /** Local-only files are excluded consistently with the portable catalog. Keep empty
         * folders, but drop smart lists whose explicit show selection becomes wholly unavailable. */
        fun portable(value: BrinkCollections, knownShow: (String) -> Boolean): BrinkCollections {
            val folders = value.folders.map { it.copy(showIds = it.showIds.filter(knownShow)) }
            val smart = value.smartPlaylists.mapNotNull { item ->
                val selected = item.rules.showIds.filterTo(linkedSetOf(), knownShow)
                if (item.rules.showIds.isNotEmpty() && selected.isEmpty()) null else item.copy(rules = item.rules.copy(showIds = selected))
            }
            return validate(BrinkCollections(folders, smart), knownShow)
        }
    }
}
