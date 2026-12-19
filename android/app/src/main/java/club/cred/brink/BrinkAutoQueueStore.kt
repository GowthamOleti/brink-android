package club.cred.brink

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/** Portable rules are separate from the device-local release ledger and durable mailbox. */
internal object BrinkAutoQueueStore {
    const val EVENTS_FAMILY = "brink-auto-queue-events"
    const val RULES_FAMILY = "brink-auto-queue-rules"
    private const val PREFIX = "collections-v1/auto-queue/"
    private const val MANIFEST = PREFIX + "manifest"
    private const val MAX_RULE_BYTES = 256 * 1024
    private const val MAX_RULE_SHOWS = 10_000

    data class Rules(val settings: BrinkAutoQueueSettings = BrinkAutoQueueSettings(), val modes: Map<String, BrinkAutoQueueMode> = emptyMap(),
        val showLimits: Map<String, Int> = emptyMap())
    data class State(val settings: BrinkAutoQueueSettings, val modes: Map<String, BrinkAutoQueueMode>,
        val generation: String, val revision: Long, val rulesRevision: Long, val showLimits: Map<String, Int> = emptyMap())
    data class AdmissionResult(val acceptedTokens: List<String>, val rejectedCount: Int, val baselined: Boolean)
    data class ColdResult(val snapshot: PlaybackSnapshot, val handledTokens: List<String>, val addedIds: List<String>)

    internal interface Records {
        fun read(key: String): String?
        fun write(key: String, value: String)
        fun remove(key: String)
        fun rules(): String?
        fun saveRules(value: String)
        fun changed(revision: Long, generation: String)
        fun validEpoch(epoch: Long): Boolean
        fun playback(): PlaybackSnapshot
        fun savePlayback(value: PlaybackSnapshot)
        fun followed(): Set<String>
        fun completed(): Set<String>
        fun archived(id: String): Boolean
        fun available(id: String): Boolean
        fun showIdOf(episodeId: String): String? = null
        fun showFilter(showId: String): BrinkAutoQueueFilter? = null
        fun <T> transaction(action: () -> T): T
    }
    private fun repository(context: Context): Repository {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Automatic queue storage must run off main" }
        val app = context.applicationContext
        return Repository(object : Records {
            override fun read(key: String) = BrinkStorage.read(app, key)
            override fun write(key: String, value: String) = BrinkStorage.write(app, key, value)
            override fun remove(key: String) = BrinkStorage.removeCollectionRecord(app, key)
            override fun rules() = BrinkStorage.preferences(app, RULES_FAMILY).getString("rules", null)
            override fun saveRules(value: String) { check(BrinkStorage.preferences(app, RULES_FAMILY).commitChanges { putString("rules", value) }) }
            override fun changed(revision: Long, generation: String) {
                check(BrinkStorage.preferences(app, EVENTS_FAMILY).commitChanges { putLong("revision", revision).putString("generation", generation) })
            }
            override fun validEpoch(epoch: Long) = !BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch()
            override fun playback() = BrinkPlaybackStore(app).snapshot()
            override fun savePlayback(value: PlaybackSnapshot) = BrinkPlaybackStore(app).save(value)
            override fun followed() = BrinkStorage.preferences(app, "brink-native").getStringSet("followed", emptySet()).orEmpty()
            override fun completed() = BrinkStorage.preferences(app, "brink-progress").getStringSet("completed", emptySet()).orEmpty()
            override fun archived(id: String) = BrinkArchiveStore(app).isArchived(id)
            override fun available(id: String) = BrinkCatalogStore.containsEpisode(app, id, excludeLocalFiles = false)
            override fun showIdOf(episodeId: String) = BrinkCatalogStore.preview(app, episodeId)?.showId
            override fun showFilter(showId: String) = BrinkShowPreferencesStore(app).get(showId).autoQueueFilter
            override fun <T> transaction(action: () -> T): T = BrinkStorage.transaction(app, action)
        })
    }
    /** Obtain/install a listener on the ordered writer; callbacks must only schedule a drain. */
    fun events(context: Context): SharedPreferences = BrinkStorage.preferences(context.applicationContext, EVENTS_FAMILY)
    fun state(context: Context): State = repository(context).state()
    fun settings(context: Context): BrinkAutoQueueSettings = repository(context).rules().first.settings
    fun mode(context: Context, showId: String): BrinkAutoQueueMode = repository(context).rules().first.modes[showId] ?: BrinkAutoQueueMode.Off
    fun showLimit(context: Context, showId: String): Int? = repository(context).rules().first.showLimits[showId]
    fun setMode(context: Context, showId: String, mode: BrinkAutoQueueMode, epoch: Long): Boolean = repository(context).setMode(showId, mode, epoch)
    fun setShowLimit(context: Context, showId: String, limit: Int?, epoch: Long): Boolean = repository(context).setShowLimit(showId, limit, epoch)
    fun setLimit(context: Context, limit: Int, epoch: Long): Boolean = repository(context).setLimit(limit, epoch)
    fun setLimitBehaviour(context: Context, behaviour: BrinkAutoQueueLimitBehaviour, epoch: Long): Boolean =
        repository(context).setLimitBehaviour(behaviour, epoch)
    fun reconcileFollowed(context: Context, followed: Set<String>, epoch: Long): Boolean = repository(context).reconcileFollowed(followed, epoch)
    fun baselineAndEnqueue(context: Context, showId: String, episodes: List<Episode>, eligibility: BrinkAutoQueueEligibility,
        epoch: Long, generation: String, expectedRulesRevision: Long, now: Long = System.currentTimeMillis()): AdmissionResult? =
        repository(context).baselineAndEnqueue(showId, episodes, eligibility, epoch, generation, expectedRulesRevision, now)
    fun readBatch(context: Context, limit: Int = BrinkAutoQueuePolicy.MAX_BATCH): BrinkAutoQueueBatch = repository(context).readBatch(limit)
    /** Exact tokens belong to this snapshot. Errors propagate so the outer transaction rolls back. */
    fun commitSnapshotAndAck(context: Context, snapshot: PlaybackSnapshot, generation: String, exactTokens: List<String>, epoch: Long): Boolean =
        repository(context).commitSnapshotAndAck(snapshot, generation, exactTokens, epoch)
    /** Returns a saved snapshot only. No player, service launch, prepare or autoplay. */
    fun drainCold(context: Context, epoch: Long): ColdResult? =
        if (BrinkNamedQueues.mixActive(context)) null else repository(context).drainCold(epoch)
    fun clearForReplacement(context: Context) = repository(context).clearForReplacement()
    fun restoreRules(context: Context, value: JSONObject) = repository(context).restoreRules(decodeRules(value))
    fun portableRules(context: Context): JSONObject = encodeRules(repository(context).rules().first)

    fun encodeRules(value: Rules): JSONObject {
        value.settings.validated()
        require(value.modes.size <= MAX_RULE_SHOWS && value.showLimits.size <= MAX_RULE_SHOWS)
        val modes = JSONObject()
        value.modes.toSortedMap().forEach { (id, mode) ->
            require(id.isNotBlank() && id.length <= 4096)
            if (mode != BrinkAutoQueueMode.Off) modes.put(id, mode.name)
        }
        val showLimits = JSONObject()
        value.showLimits.toSortedMap().forEach { (id, limit) ->
            require(id.isNotBlank() && id.length <= 4096)
            require(limit in 1..BrinkAutoQueuePolicy.MAX_SHOW_LIMIT) { "Invalid per-show automatic queue limit" }
            showLimits.put(id, limit)
        }
        return JSONObject().put("version", 1).put("limit", value.settings.limit).put("modes", modes).apply {
            // Optional field: older readers ignore it and keep the safe Stop adding behaviour.
            if (value.settings.limitBehaviour != BrinkAutoQueueLimitBehaviour.StopAdding) put("limitBehaviour", value.settings.limitBehaviour.name)
            if (showLimits.length() > 0) put("perShowLimits", showLimits)
        }.also {
            require(it.toString().toByteArray(Charsets.UTF_8).size <= MAX_RULE_BYTES - 128) { "Automatic queue rules are too large" }
        }
    }
    fun decodeRules(value: JSONObject): Rules {
        require(value.toString().toByteArray(Charsets.UTF_8).size <= MAX_RULE_BYTES)
        require(value.opt("version") is Number && (value.get("version") as Number).toDouble() == 1.0)
        val rawLimit = value.get("limit")
        require(rawLimit is Number && rawLimit.toDouble() == rawLimit.toInt().toDouble())
        val rawBehaviour = value.opt("limitBehaviour")
        require(rawBehaviour == null || rawBehaviour is String) { "Invalid automatic queue limit behaviour" }
        val settings = BrinkAutoQueueSettings(rawLimit.toInt(),
            (rawBehaviour as String?)?.let(BrinkAutoQueueLimitBehaviour::valueOf) ?: BrinkAutoQueueLimitBehaviour.StopAdding).validated()
        val rows = value.getJSONObject("modes")
        require(rows.length() <= MAX_RULE_SHOWS)
        val modes = linkedMapOf<String, BrinkAutoQueueMode>()
        rows.keys().forEach { id ->
            require(id.isNotBlank() && id.length <= 4096)
            val raw = rows.get(id); require(raw is String)
            val mode = BrinkAutoQueueMode.valueOf(raw)
            if (mode != BrinkAutoQueueMode.Off) modes[id] = mode
        }
        val showLimits = linkedMapOf<String, Int>()
        if (value.has("perShowLimits")) {
            val limitsObj = value.getJSONObject("perShowLimits")
            require(limitsObj.length() <= MAX_RULE_SHOWS)
            limitsObj.keys().forEach { id ->
                require(id.isNotBlank() && id.length <= 4096)
                val raw = limitsObj.get(id)
                require(raw is Number && raw.toDouble() == raw.toInt().toDouble()) { "Invalid per-show automatic queue limit" }
                val limit = raw.toInt()
                require(limit in 1..BrinkAutoQueuePolicy.MAX_SHOW_LIMIT) { "Invalid per-show automatic queue limit" }
                showLimits[id] = limit
            }
        }
        return Rules(settings, modes, showLimits)
    }

    internal class Repository(private val records: Records, private val token: () -> String = { UUID.randomUUID().toString() }) {
        private data class Manifest(val generation: String, val bank: Int = 0, val revision: Long = 0, val sequence: Long = 0,
            val ledgers: Map<String, Int> = emptyMap())
        private data class Device(val manifest: Manifest, val commands: List<BrinkAutoQueueCommand>)
        private fun mailbox(bank: Int) = PREFIX + "mailbox/$bank"
        private fun ledger(id: String, bank: Int): String {
            val hash = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
            return PREFIX + "ledger/$hash/$bank"
        }
        fun rules(): Pair<Rules, Long> {
            val json = records.rules()?.let(::JSONObject) ?: return Rules() to 0L
            val revision = json.getLong("rulesRevision").also { require(it >= 0) }
            return decodeRules(json) to revision
        }
        private fun saveRules(value: Rules, revision: Long) { records.saveRules(encodeRules(value).put("rulesRevision", revision).toString()) }
        private fun manifest(): Manifest? {
            val raw = records.read(MANIFEST) ?: return null
            require(raw.toByteArray(Charsets.UTF_8).size <= MAX_RULE_BYTES * 2)
            val json = JSONObject(raw)
            require(json.getInt("version") == 1)
            val gen = json.getString("generation").also { require(it.isNotBlank() && it.length <= 100) }
            val bank = json.getInt("bank").also { require(it in 0..1) }
            val revision = json.getLong("revision").also { require(it >= 0) }
            val sequence = json.getLong("sequence").also { require(it >= 0) }
            val rows = json.getJSONObject("ledgers").also { require(it.length() <= MAX_RULE_SHOWS) }
            val ledgers = linkedMapOf<String, Int>()
            rows.keys().forEach { id -> require(id.isNotBlank() && id.length <= 4096); ledgers[id] = rows.getInt(id).also { require(it in 0..1) } }
            return Manifest(gen, bank, revision, sequence, ledgers)
        }
        private fun commandJson(value: BrinkAutoQueueCommand) = JSONObject().put("token", value.token).put("generation", value.generation)
            .put("sequence", value.sequence).put("showId", value.showId).put("episodeId", value.episodeId).put("mode", value.mode.name).put("acceptedAt", value.acceptedAt)
        private fun commandsJson(commands: List<BrinkAutoQueueCommand>): String = JSONArray().apply { commands.forEach { put(commandJson(it)) } }.toString()
        private fun readCommands(manifest: Manifest): List<BrinkAutoQueueCommand> {
            val raw = requireNotNull(records.read(mailbox(manifest.bank)))
            require(raw.toByteArray(Charsets.UTF_8).size <= BrinkAutoQueuePolicy.MAX_MAILBOX_BYTES)
            val rows = JSONArray(raw); require(rows.length() <= BrinkAutoQueuePolicy.MAX_MAILBOX_COMMANDS)
            val result = List(rows.length()) { i -> rows.getJSONObject(i).let { row ->
                BrinkAutoQueueCommand(row.getString("token"), row.getString("generation"), row.getLong("sequence"), row.getString("showId"),
                    row.getString("episodeId"), BrinkAutoQueueMode.valueOf(row.getString("mode")), row.getLong("acceptedAt")).validated().also {
                    require(it.generation == manifest.generation && it.sequence <= manifest.sequence)
                }
            } }
            require(result.map { it.token }.distinct().size == result.size && result.map { it.episodeId }.distinct().size == result.size)
            return result
        }
        private fun device(): Device {
            val manifest = manifest()
            if (manifest != null) return Device(manifest, readCommands(manifest))
            val initial = Manifest(token())
            records.write(mailbox(0), "[]")
            writeManifest(initial)
            return Device(initial, emptyList())
        }
        private fun writeManifest(value: Manifest) {
            val refs = JSONObject(); value.ledgers.toSortedMap().forEach { (id, bank) -> refs.put(id, bank) }
            val raw = JSONObject().put("version", 1).put("generation", value.generation).put("bank", value.bank).put("revision", value.revision)
                .put("sequence", value.sequence).put("ledgers", refs).toString()
            require(raw.toByteArray(Charsets.UTF_8).size <= MAX_RULE_BYTES * 2)
            records.write(MANIFEST, raw)
        }
        /** Prepare inactive payloads, then publish one manifest. Never catch a partial write. */
        private fun publish(before: Device, commands: List<BrinkAutoQueueCommand> = before.commands,
            sequence: Long = before.manifest.sequence, ledgers: Map<String, Int> = before.manifest.ledgers): Device {
            require(commands.size <= BrinkAutoQueuePolicy.MAX_MAILBOX_COMMANDS)
            val raw = commandsJson(commands)
            require(raw.toByteArray(Charsets.UTF_8).size <= BrinkAutoQueuePolicy.MAX_MAILBOX_BYTES)
            val after = before.manifest.copy(bank = 1 - before.manifest.bank, revision = Math.addExact(before.manifest.revision, 1), sequence = sequence, ledgers = ledgers)
            records.write(mailbox(after.bank), raw)
            writeManifest(after)
            records.changed(after.revision, after.generation)
            return Device(after, commands)
        }
        fun state(): State = records.transaction {
            val device = device(); val (rules, ruleRevision) = rules()
            State(rules.settings, rules.modes, device.manifest.generation, device.manifest.revision, ruleRevision, rules.showLimits)
        }
        fun setMode(showId: String, mode: BrinkAutoQueueMode, epoch: Long): Boolean = records.transaction {
            require(showId.isNotBlank() && showId.length <= 4096)
            if (!records.validEpoch(epoch)) return@transaction false
            val before = device(); val (old, revision) = rules()
            val current = old.modes[showId] ?: BrinkAutoQueueMode.Off
            if (current == mode) return@transaction true
            val modes = old.modes.toMutableMap().apply { if (mode == BrinkAutoQueueMode.Off) remove(showId) else put(showId, mode) }
            val next = old.copy(modes = modes); encodeRules(next)
            val resetting = current == BrinkAutoQueueMode.Off || mode == BrinkAutoQueueMode.Off
            val refs = if (resetting) before.manifest.ledgers - showId else before.manifest.ledgers
            val pending = if (mode == BrinkAutoQueueMode.Off) before.commands.filterNot { it.showId == showId } else before.commands
            saveRules(next, Math.addExact(revision, 1))
            publish(before, pending, ledgers = refs)
            if (resetting) repeat(2) { records.remove(ledger(showId, it)) }
            true
        }
        fun setShowLimit(showId: String, limit: Int?, epoch: Long): Boolean = records.transaction {
            require(showId.isNotBlank() && showId.length <= 4096)
            require(limit == null || limit in 1..BrinkAutoQueuePolicy.MAX_SHOW_LIMIT) { "Invalid per-show automatic queue limit" }
            if (!records.validEpoch(epoch)) return@transaction false
            val before = device(); val (old, revision) = rules()
            if (old.showLimits[showId] == limit) return@transaction true
            val limits = old.showLimits.toMutableMap().apply { if (limit == null) remove(showId) else put(showId, limit) }
            val next = old.copy(showLimits = limits); encodeRules(next)
            saveRules(next, Math.addExact(revision, 1))
            publish(before)
            true
        }
        fun setLimit(limit: Int, epoch: Long): Boolean = records.transaction {
            BrinkAutoQueueSettings(limit).validated()
            if (!records.validEpoch(epoch)) return@transaction false
            val before = device(); val (old, revision) = rules()
            if (old.settings.limit != limit) {
                saveRules(old.copy(settings = old.settings.copy(limit = limit)), Math.addExact(revision, 1))
                publish(before)
            }
            true
        }
        fun setLimitBehaviour(behaviour: BrinkAutoQueueLimitBehaviour, epoch: Long): Boolean = records.transaction {
            if (!records.validEpoch(epoch)) return@transaction false
            val before = device(); val (old, revision) = rules()
            if (old.settings.limitBehaviour != behaviour) {
                saveRules(old.copy(settings = old.settings.copy(limitBehaviour = behaviour)), Math.addExact(revision, 1))
                publish(before)
            }
            true
        }
        fun reconcileFollowed(followed: Set<String>, epoch: Long): Boolean = records.transaction {
            if (!records.validEpoch(epoch) || followed != records.followed()) return@transaction false
            val before = device(); val modes = rules().first.modes
            val valid = followed.filterTo(HashSet()) { modes[it] != null && modes[it] != BrinkAutoQueueMode.Off }
            val refs = before.manifest.ledgers.filterKeys { it in valid }
            val commands = before.commands.filter { it.showId in valid }
            if (refs != before.manifest.ledgers || commands != before.commands) {
                publish(before, commands, ledgers = refs)
                (before.manifest.ledgers.keys - refs.keys).forEach { id -> repeat(2) { records.remove(ledger(id, it)) } }
            }
            true
        }
        private fun readLedger(device: Device, id: String): BrinkAutoQueueLedger? {
            val bank = device.manifest.ledgers[id] ?: return null
            val raw = requireNotNull(records.read(ledger(id, bank)))
            require(raw.length <= 32 * 4096 * 6 + 2048)
            val json = JSONObject(raw); require(json.getString("generation") == device.manifest.generation)
            val seen = json.getJSONArray("seen"); require(seen.length() <= BrinkAutoQueuePolicy.MAX_BOUNDARY_IDS)
            return BrinkAutoQueueLedger(json.getLong("watermark"), List(seen.length()) { seen.getString(it) }, json.getBoolean("saturated")).validated()
        }
        fun baselineAndEnqueue(showId: String, episodes: List<Episode>, eligibility: BrinkAutoQueueEligibility,
            epoch: Long, generation: String, expectedRulesRevision: Long, now: Long): AdmissionResult? = records.transaction {
            if (!records.validEpoch(epoch)) return@transaction null
            val before = device(); val (rules, revision) = rules()
            val mode = rules.modes[showId] ?: BrinkAutoQueueMode.Off
            if (generation != before.manifest.generation || revision != expectedRulesRevision || mode == BrinkAutoQueueMode.Off || showId !in records.followed()) return@transaction null
            val previous = readLedger(before, showId)
            val releases = BrinkAutoQueuePolicy.releases(previous, episodes, now)
            val saved = records.playback()
            val context = eligibility.copy(followed = records.followed(), completed = records.completed(), archived = emptySet(),
                currentModes = rules.modes, currentId = saved.currentId,
                queuedIds = eligibility.queuedIds + saved.queue + before.commands.map { it.episodeId })
            val candidates = BrinkAutoQueuePolicy.eligible(releases.releases, showId, mode, context)
            val filter = records.showFilter(showId)
            val season = if (filter?.currentSeasonOnly == true) BrinkAutoQueueFilter.currentSeason(episodes) else null
            val today = BrinkAutoQueueDailyBudget.day(now)
            val usedToday = if (filter?.dailyLimit != null) BrinkAutoQueueDailyBudget.usedToday(records.read(BrinkAutoQueueDailyBudget.key(showId)), today) else emptySet()
            val availableCandidates = BrinkAutoQueueDailyBudget.admit(
                candidates.filter { !records.archived(it.id) && records.available(it.id) && BrinkAutoQueueFilter.admits(filter, it, season) },
                filter?.dailyLimit, usedToday)
            val savedQueueShowCount = if (rules.showLimits[showId] != null) saved.queue.count { records.showIdOf(it) == showId } else 0
            val mailboxShowCount = if (rules.showLimits[showId] != null) before.commands.count { it.showId == showId } else 0
            val cappedCandidates = BrinkAutoQueuePolicy.capForShow(availableCandidates, showId, rules.showLimits[showId],
                savedQueueShowCount + mailboxShowCount)
            var sequence = before.manifest.sequence
            val proposed = cappedCandidates.asSequence().take(BrinkAutoQueuePolicy.MAX_MAILBOX_COMMANDS).map { episode ->
                sequence = Math.addExact(sequence, 1)
                BrinkAutoQueueCommand("${before.manifest.generation}:$sequence", before.manifest.generation, sequence, showId, episode.id, mode, now).validated()
            }.toList()
            val admission = BrinkAutoQueuePolicy.admit(before.commands, proposed, rules.settings, saved.queue, saved.currentId,
                showLimits = rules.showLimits,
                queuedShowCounts = if (rules.showLimits[showId] != null) mapOf(showId to savedQueueShowCount) else emptyMap())
            if (previous == releases.ledger && admission.accepted.isEmpty())
                return@transaction AdmissionResult(emptyList(), candidates.size, false)
            val bank = 1 - (before.manifest.ledgers[showId] ?: 1)
            val marker = releases.ledger.validated()
            records.write(ledger(showId, bank), JSONObject().put("generation", generation).put("watermark", marker.watermark)
                .put("seen", JSONArray(marker.seen)).put("saturated", marker.saturated).toString())
            if (filter?.dailyLimit != null && admission.accepted.isNotEmpty())
                records.write(BrinkAutoQueueDailyBudget.key(showId), BrinkAutoQueueDailyBudget.encode(today, usedToday + admission.accepted.map { it.episodeId }))
            publish(before, before.commands + admission.accepted, sequence, before.manifest.ledgers + (showId to bank))
            AdmissionResult(admission.accepted.map { it.token }, candidates.size - admission.accepted.size, previous == null)
        }
        fun readBatch(limit: Int = BrinkAutoQueuePolicy.MAX_BATCH): BrinkAutoQueueBatch = records.transaction {
            val device = device()
            BrinkAutoQueueBatch(device.manifest.generation, device.manifest.revision,
                device.commands.sortedBy { it.sequence }.take(limit.coerceIn(1, BrinkAutoQueuePolicy.MAX_BATCH))).validated()
        }
        fun commitSnapshotAndAck(snapshot: PlaybackSnapshot, generation: String, exactTokens: List<String>, epoch: Long): Boolean = records.transaction {
            require(snapshot.positionMs >= 0 && snapshot.queue.all { it.isNotBlank() } && snapshot.queue.distinct().size == snapshot.queue.size && snapshot.currentId !in snapshot.queue)
            require(exactTokens.size <= BrinkAutoQueuePolicy.MAX_MAILBOX_COMMANDS && exactTokens.distinct().size == exactTokens.size)
            require(exactTokens.all { it.isNotBlank() && it.length <= 100 })
            if (!records.validEpoch(epoch)) return@transaction false
            val before = device()
            if (before.manifest.generation != generation) return@transaction false
            val handled = exactTokens.toHashSet()
            records.savePlayback(snapshot)
            val remaining = before.commands.filterNot { it.token in handled }
            if (remaining.size != before.commands.size) publish(before, remaining)
            true
        }
        fun drainCold(epoch: Long): ColdResult? = records.transaction {
            if (!records.validEpoch(epoch)) return@transaction null
            var device = device(); val rules = rules().first
            var saved = records.playback()
            if (device.commands.isEmpty()) return@transaction ColdResult(saved, emptyList(), emptyList())
            val followed = records.followed(); val completed = records.completed()
            val handled = ArrayList<String>(); val added = ArrayList<String>(); var anchor: String? = null
            while (device.commands.isNotEmpty()) {
                val commands = device.commands.sortedBy { it.sequence }.take(BrinkAutoQueuePolicy.MAX_BATCH)
                val ids = commands.map { it.episodeId }
                val batch = BrinkAutoQueueBatch(device.manifest.generation, device.manifest.revision, commands)
                val queuedCounts = if (rules.showLimits.isEmpty()) emptyMap() else buildMap<String, Int> {
                    for (id in saved.queue) {
                        val s = records.showIdOf(id) ?: continue
                        put(s, (get(s) ?: 0) + 1)
                    }
                }
                val eligibility = BrinkAutoQueueEligibility(followed, completed, ids.filterTo(HashSet()) { records.archived(it) },
                    ids.filterTo(HashSet()) { records.available(it) }, saved.currentId, saved.queue.toSet(), rules.modes, anchor,
                    rules.showLimits, queuedCounts)
                val merged = BrinkAutoQueuePolicy.merge(batch, saved.queue, rules.settings, eligibility)
                saved = saved.copy(queue = merged.pendingIds)
                check(commitSnapshotAndAck(saved, device.manifest.generation, merged.handledTokens, epoch))
                handled.addAll(merged.handledTokens); added.addAll(merged.addedIds); anchor = merged.nextAnchorId
                device = device()
            }
            ColdResult(saved, handled, added)
        }
        /** Clear device ledger/mailbox, keep portable rules; replacement callers already own restore gate. */
        fun clearForReplacement() = records.transaction {
            val old = runCatching { manifest() }.getOrNull()
            old?.ledgers?.keys?.forEach { id -> repeat(2) { records.remove(ledger(id, it)) } }
            val next = Manifest(token(), revision = (old?.revision ?: 0).let { if (it == Long.MAX_VALUE) 0 else it + 1 })
            records.write(mailbox(0), "[]"); records.remove(mailbox(1)); writeManifest(next)
            records.changed(next.revision, next.generation)
        }
        fun restoreRules(value: Rules) = records.transaction {
            encodeRules(value)
            clearForReplacement()
            val previous = runCatching { rules().second }.getOrDefault(0)
            saveRules(value, if (previous == Long.MAX_VALUE) 0 else previous + 1)
        }
    }
}
