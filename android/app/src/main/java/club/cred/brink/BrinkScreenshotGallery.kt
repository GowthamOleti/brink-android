@file:Suppress("DEPRECATION") // API 37.0 photo picker customization is also supported on 37.1.
package club.cred.brink

import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.provider.MediaStore
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.photopicker.*
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay

@RequiresApi(37)
@Composable
internal fun BrinkScreenshotGallery(onClose: () -> Unit, fallback: () -> Unit, scan: (List<Uri>) -> Unit) {
    val currentScan by rememberUpdatedState(scan)
    val standard by rememberUpdatedState(fallback)
    val dark = LocalBrinkDarkTheme.current
    var ready by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(ready, failed) {
        if (!failed && !ready) delay(4500)
        if (failed || !ready) standard()
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                BrinkSheetHeader(stringResource(R.string.brink_onboarding_screenshot_heading), onClose,
                    headerIcon = BrinkSymbols.PhotoLibrary)
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    AndroidView(factory = { context ->
                        ScreenshotSurface(context, dark, { ready = true }, { failed = true }, { currentScan(it) })
                    }, modifier = Modifier.fillMaxSize(), onRelease = { it.release() })
                    if (!ready) CircularProgressIndicator()
                }
            }
        }
    }
}

/** Only the system picker sees the gallery. Process granted images after the user confirms. */
@RequiresApi(37)
private class ScreenshotSurface(context: Context, private val dark: Boolean, private val ready: () -> Unit,
    private val failed: () -> Unit, private val scan: (List<Uri>) -> Unit) : SurfaceView(context), SurfaceHolder.Callback {
    private var session: EmbeddedPhotoPickerSession? = null
    private var generation = 0
    private var released = false
    private val selection = linkedSetOf<Uri>()

    init { holder.addCallback(this) }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val token = ++generation
        val client = object : EmbeddedPhotoPickerClient {
            override fun onSessionOpened(opened: EmbeddedPhotoPickerSession) {
                if (token != generation) { runCatching { opened.close() }.getOrNull(); return }
                session = opened
                runCatching {
                    setChildSurfacePackage(opened.surfacePackage)
                    opened.notifyResized(width, height)
                    opened.notifyVisibilityChanged(isShown)
                    ready()
                }.onFailure { failed() }
            }
            override fun onSessionError(cause: Throwable) { if (token == generation) failed() }
            override fun onUriPermissionGranted(uris: List<Uri>) { if (token == generation) selection.addAll(uris) }
            override fun onUriPermissionRevoked(uris: List<Uri>) { if (token == generation) selection.removeAll(uris.toSet()) }
            override fun onSelectionComplete() {
                if (token == generation) {
                    val result = selection.toList()
                    release()
                    scan(result)
                }
            }
        }
        runCatching {
            val features = EmbeddedPhotoPickerFeatureInfo.Builder()
                .setMaxSelectionLimit(BrinkOnboardingScreenshots.ImageLimit)
                .setOrderedSelection(true)
                .setMimeTypes(listOf("image/*"))
                .setThemeNightMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                .setHighlightAlbumId(MediaStore.PICK_IMAGES_HIGHLIGHT_ALBUM_SCREENSHOTS)
                .setPickerLaunchedInExpandedState(true)
                .setHighlightType(MediaStore.PICK_IMAGES_HIGHLIGHT_TYPE_EXPANDED)
                .apply {
                    if (selection.isNotEmpty()) setPreSelectedUris(selection.toList())
                    runCatching {
                        setUiCustomizationParams(PhotoPickerUiCustomizationParams.Builder()
                            .setAspectRatio(PhotoPickerUiCustomizationParams.ASPECT_RATIO_PORTRAIT_9_16).build())
                    }.getOrNull()
                }.build()
            EmbeddedPhotoPickerProviderFactory.create(context).openSession(checkNotNull(hostToken),
                display.displayId, width, height, features, context.mainExecutor, client)
        }.onFailure { failed() }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        runCatching { session?.notifyResized(width, height) }.onFailure { failed() }
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        runCatching { session?.notifyConfigurationChanged(newConfig) }.onFailure { failed() }
    }
    override fun surfaceDestroyed(holder: SurfaceHolder) {
        generation++
        runCatching { session?.close() }.getOrNull()
        session = null
    }
    fun release() {
        if (released) return
        released = true
        holder.removeCallback(this)
        surfaceDestroyed(holder)
        selection.clear()
    }
}
