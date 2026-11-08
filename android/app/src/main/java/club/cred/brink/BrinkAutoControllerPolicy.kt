package club.cred.brink

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import androidx.media3.session.MediaSession
import java.security.MessageDigest

/** Package names alone never grant library or artwork access. Certificate checks use release keys. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal object BrinkAutoControllerPolicy {
    private val releaseKeys = mapOf(
        "com.google.android.projection.gearhead" to "fdb00c43dbde8b51cb312aa81d3b5fa17713adb94b28f598d77f8eb89daceedf",
        "com.google.android.googlequicksearchbox" to "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83",
        "com.google.android.carassistant" to "74b6fbf710e8d90d44d340125889b42306a62c4379d0e5a66220e3a68abf90e2",
    )
    fun allowed(context: Context, controller: MediaSession.ControllerInfo): Boolean =
        controller.uid == Process.myUid() || trustsIdentity(Process.myUid(), controller.uid,
            ownsPackage(context, controller.packageName, controller.uid), controller.isTrusted,
            verifiedRelease(context, controller.packageName, controller.uid))
    internal fun trustsIdentity(ownUid: Int, uid: Int, packageMatches: Boolean, trusted: Boolean, signed: Boolean): Boolean =
        uid == ownUid || (packageMatches && (trusted || signed))
    private fun ownsPackage(context: Context, name: String, uid: Int): Boolean =
        context.packageManager.getPackagesForUid(uid)?.contains(name) == true
    @Suppress("DEPRECATION") private fun verifiedRelease(context: Context, name: String, uid: Int): Boolean {
        val expected = releaseKeys[name] ?: return false
        if (!ownsPackage(context, name, uid)) return false
        return runCatching {
            val info = context.packageManager.getPackageInfo(name, if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)
            val certificates = if (Build.VERSION.SDK_INT >= 28) {
                val signing = info.signingInfo ?: return false
                if (signing.hasMultipleSigners()) return false
                signing.signingCertificateHistory
            } else info.signatures
            certificates?.any { signature -> MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                .joinToString("") { "%02x".format(it) } == expected } == true
        }.getOrDefault(false)
    }
    fun canReadArtwork(context: Context, uid: Int, pid: Int): Boolean {
        if (uid == Process.myUid() || uid == Process.SYSTEM_UID) return true
        return context.packageManager.getPackagesForUid(uid).orEmpty().any { name ->
            verifiedRelease(context, name, uid) || (Build.VERSION.SDK_INT >= 28 && runCatching {
                context.getSystemService(android.media.session.MediaSessionManager::class.java)
                    .isTrustedForMediaControl(android.media.session.MediaSessionManager.RemoteUserInfo(name, pid, uid))
            }.getOrDefault(false))
        }
    }
}
