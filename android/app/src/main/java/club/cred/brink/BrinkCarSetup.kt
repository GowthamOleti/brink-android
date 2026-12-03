package club.cred.brink

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.media3.session.MediaConstants
import androidx.media3.session.SessionError

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal object BrinkCarSetup {
    fun needsSetup(followed: Boolean, files: Boolean, pending: Boolean, playlists: Boolean): Boolean = !followed && !files && !pending && !playlists
    fun error(context: Context): SessionError? {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) return null
        val native = BrinkStorage.preferences(context, "brink-native")
        val playback = BrinkPlaybackStore(context).snapshot()
        val files = BrinkCatalogStore.containsShow(context, "local-files") && BrinkCatalogStore.showPreviewPage(context, "local-files", 0, 1).total > 0
        if (!needsSetup(native.getStringSet("followed", emptySet()).orEmpty().isNotEmpty(), files,
                playback.currentId != null || playback.queue.isNotEmpty(), native.getString("playlists", "[]") != "[]")) return null
        val intent = Intent(Intent.ACTION_APPLICATION_PREFERENCES).setClassName(context.packageName, "club.cred.brink.automotive.BrinkCarSettingsActivity")
        val extras = Bundle()
        if (intent.resolveActivity(context.packageManager) != null) {
            extras.putString(MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_LABEL_COMPAT, context.getString(R.string.brink_ui2_car_add_podcasts))
            extras.putParcelable(MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_INTENT_COMPAT,
                PendingIntent.getActivity(context, 19_003, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }
        return SessionError(SessionError.ERROR_SESSION_SETUP_REQUIRED, context.getString(R.string.brink_ui2_car_setup_required), extras)
    }
}
