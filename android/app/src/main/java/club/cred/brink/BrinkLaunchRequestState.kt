package club.cred.brink

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.os.BundleCompat

/** A consumed request leaves no saved payload; rotation must not replay the Activity's original intent. */
internal object BrinkLaunchRequestState {
    private const val PENDING = "brink.launch.pending"
    private const val TOKEN = "brink.launch.token"
    private const val VOICE = "brink.launch.voice"
    private const val HANDOFF = "brink.launch.handoff"
    fun save(context: Context, bundle: Bundle, request: BrinkShortcutRequest?) {
        bundle.remove(PENDING); bundle.remove(TOKEN); bundle.remove(VOICE); bundle.remove(HANDOFF)
        request ?: return
        // A widget Play grant is deliberately one-shot, not replayable after recreation.
        if (request.target is BrinkShortcutTarget.WidgetPlay) return
        bundle.putParcelable(PENDING, BrinkLauncherShortcuts.intent(context, request.target))
        bundle.putString(TOKEN, request.token)
        request.voiceQuery?.let { bundle.putString(VOICE, it) }
        request.handoffPositionMs?.let { bundle.putLong(HANDOFF, it) }
    }
    fun restore(bundle: Bundle): BrinkShortcutRequest? = runCatching {
        val intent = BundleCompat.getParcelable(bundle, PENDING, Intent::class.java) ?: return null
        val parsed = BrinkExternalLaunchIntents.parse(intent) ?: return null
        val token = bundle.getString(TOKEN)?.takeIf { it.isNotBlank() && it.length <= 100 } ?: return null
        val voice = bundle.getString(VOICE)
        if (voice != null && (parsed.target != BrinkShortcutTarget.Resume || voice.isBlank() || voice.length > 200 || voice.any(Char::isISOControl))) return null
        val handoff = if (bundle.containsKey(HANDOFF)) bundle.getLong(HANDOFF, -1L) else null
        if (handoff != null && (parsed.target !is BrinkShortcutTarget.Episode || !BrinkEpisodeHandoff.validPosition(handoff))) return null
        parsed.copy(token = token, voiceQuery = voice, handoffPositionMs = handoff)
    }.getOrNull()
}
