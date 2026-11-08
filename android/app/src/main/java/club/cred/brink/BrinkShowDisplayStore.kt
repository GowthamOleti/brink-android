package club.cred.brink

import android.content.Context
import org.json.JSONObject
import java.util.UUID

/** Small independent records. Applying defaults to existing shows invalidates overrides in O(1). */
internal object BrinkShowDisplayStore {
    private const val ROOT = "collections-v1/show-display/root"
    private const val PREFIX = "collections-v1/show-display/show/"
    private const val MAX_SHOWS = 10_000
    private const val MAX_PORTABLE_CHARS = 2 * 1024 * 1024
    data class Defaults(val settings: BrinkShowDisplaySettings = BrinkShowDisplaySettings(), val generation: String = "legacy", val ignoreLegacy: Boolean = false)
    data class Effective(val settings: BrinkShowDisplaySettings, val inherits: Boolean)
    data class Portable(val defaults: BrinkShowDisplaySettings, val ignoreLegacy: Boolean, val overrides: Map<String, BrinkShowDisplaySettings?>)

    private fun key(id: String): String {
        require(id.isNotBlank() && id.length <= 4096)
        return PREFIX + BrinkFeedParser.stableId(id)
    }
    fun defaults(context: Context): Defaults {
        val raw = BrinkStorage.read(context, ROOT) ?: return Defaults()
        require(raw.length <= 2048)
        val json = JSONObject(raw)
        require(json.opt("version") is Number && (json.get("version") as Number).toDouble() == 1.0)
        require(json.get("ignoreLegacy") is Boolean)
        val generation = json.getString("generation").also { require(it.length in 1..100) }
        return Defaults(BrinkShowDisplaySettingsCodec.decode(json.getJSONObject("settings")), generation, json.getBoolean("ignoreLegacy"))
    }
    private fun override(context: Context, id: String, root: Defaults): Pair<Boolean, BrinkShowDisplaySettings?> {
        val raw = BrinkStorage.read(context, key(id)) ?: return false to null
        require(raw.length <= 8192)
        val row = JSONObject(raw)
        if (row.optString("id") != id || row.optString("generation") != root.generation) return false to null
        return true to if (row.isNull("settings")) null else BrinkShowDisplaySettingsCodec.decode(row.getJSONObject("settings"))
    }
    fun effective(context: Context, id: String, legacyOrder: BrinkShowSortOrder = BrinkShowSortOrder.Newest): Effective = BrinkStorage.transaction(context) {
        val root = defaults(context)
        val (exists, setting) = override(context, id, root)
        when {
            exists -> Effective(setting ?: root.settings, setting == null)
            !root.ignoreLegacy && legacyOrder == BrinkShowSortOrder.Oldest -> Effective(root.settings.copy(sort = BrinkShowEpisodeSort.Oldest), false)
            else -> Effective(root.settings, true)
        }
    }
    fun setDefaults(context: Context, settings: BrinkShowDisplaySettings, applyToExisting: Boolean, epoch: Long) = BrinkStorage.transaction(context) {
        check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch())
        val old = defaults(context)
        writeRoot(context, Defaults(settings, if (applyToExisting) UUID.randomUUID().toString() else old.generation, old.ignoreLegacy || applyToExisting))
    }
    fun setOverride(context: Context, id: String, settings: BrinkShowDisplaySettings?, epoch: Long) = BrinkStorage.transaction(context) {
        check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch())
        check(BrinkCatalogStore.containsShow(context, id)) { "This show is no longer saved" }
        writeOverride(context, id, settings, defaults(context).generation)
    }
    private fun writeRoot(context: Context, root: Defaults) = BrinkStorage.write(context, ROOT,
        JSONObject().put("version", 1).put("generation", root.generation).put("ignoreLegacy", root.ignoreLegacy)
            .put("settings", BrinkShowDisplaySettingsCodec.encode(root.settings)).toString())
    private fun writeOverride(context: Context, id: String, setting: BrinkShowDisplaySettings?, generation: String) = BrinkStorage.write(context, key(id),
        JSONObject().put("id", id).put("generation", generation)
            .put("settings", setting?.let(BrinkShowDisplaySettingsCodec::encode) ?: JSONObject.NULL).toString())

    fun export(context: Context): JSONObject = BrinkStorage.transaction(context) {
        val root = defaults(context)
        val rows = JSONObject()
        var characters = 0
        var count = 0
        for (id in BrinkCatalogStore.showIds(context)) {
            if (id == "local-files") continue
            val (exists, settings) = override(context, id, root)
            if (!exists) continue
            val row = settings?.let(BrinkShowDisplaySettingsCodec::encode)
            characters += id.length + (row?.toString()?.length ?: 4)
            require(++count <= MAX_SHOWS && characters <= MAX_PORTABLE_CHARS) { "Display settings exceed the portable metadata budget" }
            rows.put(id, row ?: JSONObject.NULL)
        }
        JSONObject().put("version", 1).put("defaults", BrinkShowDisplaySettingsCodec.encode(root.settings))
            .put("ignoreLegacy", root.ignoreLegacy).put("shows", rows)
    }
    fun decode(json: JSONObject, knownShow: (String) -> Boolean = { true }): Portable {
        require(json.opt("version") is Number && (json.get("version") as Number).toDouble() == 1.0)
        val defaults = BrinkShowDisplaySettingsCodec.decode(json.getJSONObject("defaults"))
        require(!json.has("ignoreLegacy") || json.get("ignoreLegacy") is Boolean)
        val shows = json.getJSONObject("shows")
        require(shows.length() <= MAX_SHOWS)
        var characters = 0
        val overrides = linkedMapOf<String, BrinkShowDisplaySettings?>()
        shows.keys().forEach { id ->
            require(id.isNotBlank() && id.length <= 4096 && id != "local-files" && knownShow(id)) { "Display settings reference an unknown show" }
            val raw = shows.get(id)
            characters += id.length + raw.toString().length
            require(characters <= MAX_PORTABLE_CHARS)
            overrides[id] = if (raw == JSONObject.NULL) null else BrinkShowDisplaySettingsCodec.decode(raw as? JSONObject ?: error("Invalid show display settings"))
        }
        return Portable(defaults, json.optBoolean("ignoreLegacy", false), overrides)
    }
    fun restore(context: Context, json: JSONObject?) = BrinkStorage.transaction(context) {
        val decoded = if (json == null) Portable(BrinkShowDisplaySettings(), false, emptyMap()) else decode(json) { BrinkCatalogStore.containsShow(context, it) }
        val root = Defaults(decoded.defaults, UUID.randomUUID().toString(), decoded.ignoreLegacy)
        writeRoot(context, root)
        decoded.overrides.forEach { (id, setting) -> writeOverride(context, id, setting, root.generation) }
    }
    fun emptyPortable(): JSONObject = JSONObject().put("version", 1).put("defaults", BrinkShowDisplaySettingsCodec.encode(BrinkShowDisplaySettings()))
        .put("ignoreLegacy", false).put("shows", JSONObject())
}
