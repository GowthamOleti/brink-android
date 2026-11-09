package club.cred.brink

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import coil3.request.allowHardware
import coil3.toBitmap
import java.io.File
import java.util.Locale

/**
 * Timestamped share links. Brink has no web domain, so a share carries the publisher link (with a media
 * fragment time) plus a brink:// link that other Brink installs open. Inbound links never start playback.
 */
internal object BrinkShareLinks {
    const val SCHEME = "brink"
    private const val HOST = "episode"
    private const val MAX_SECONDS = 100L * 60 * 60

    data class Request(val feedUrl: String, val guid: String, val audio: String, val startMs: Long, val endMs: Long? = null)

    fun excerpt(text: String): String = text.replace(Regex("\\s+"), " ").trim().take(2_000)
    fun clock(ms: Long): String {
        val total = (ms.coerceAtLeast(0) / 1000)
        val h = total / 3600; val m = (total % 3600) / 60; val s = total % 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
    }
    fun link(episode: Episode, startMs: Long?, endMs: Long? = null): Uri? {
        if (!episode.feedUrl.startsWith("https://", true)) return null
        return Uri.Builder().scheme(SCHEME).authority(HOST).appendQueryParameter("feed", episode.feedUrl)
            .apply {
                if (episode.guid.isNotBlank()) appendQueryParameter("guid", episode.guid)
                if (episode.audio.startsWith("https://", true)) appendQueryParameter("audio", episode.audio)
                if (startMs != null && startMs > 0) appendQueryParameter("t", (startMs / 1000).toString())
                if (endMs != null && startMs != null && endMs > startMs) appendQueryParameter("end", (endMs / 1000).toString())
            }.build()
    }
    /** Publisher page when known; otherwise the audio with a W3C media-fragment start time. */
    fun publisherLink(episode: Episode, startMs: Long?): String {
        val page = episode.link.takeIf { it.startsWith("https://", true) }
        if (page != null) return page
        val audio = episode.audio.takeIf { it.startsWith("https://", true) } ?: return ""
        return if (startMs != null && startMs > 0) "$audio#t=${startMs / 1000}" else audio
    }
    fun shareText(episode: Episode, startMs: Long? = null, endMs: Long? = null, quote: String? = null): String = buildString {
        quote?.let(::excerpt)?.takeIf { it.isNotEmpty() }?.let { append('“').append(it.take(500)).append("”\n\n") }
        append(episode.title).append(" — ").append(episode.showTitle)
        if (startMs != null && startMs > 0) {
            append("\n").append(if (endMs != null && endMs > startMs) "${clock(startMs)}–${clock(endMs)}" else "From ${clock(startMs)}")
        }
        publisherLink(episode, startMs).takeIf { it.isNotEmpty() }?.let { append("\n").append(it) }
        link(episode, startMs, endMs)?.let { append("\nOpen in Brink: ").append(it) }
    }
    fun uri(request: Request): Uri = Uri.Builder().scheme(SCHEME).authority(HOST).appendQueryParameter("feed", request.feedUrl).apply {
        if (request.guid.isNotEmpty()) appendQueryParameter("guid", request.guid)
        if (request.audio.isNotEmpty()) appendQueryParameter("audio", request.audio)
        if (request.startMs > 0) appendQueryParameter("t", (request.startMs / 1000).toString())
        request.endMs?.let { appendQueryParameter("end", (it / 1000).toString()) }
    }.build()
    /** Strict inbound parser: https feed, bounded identifiers and times; anything else is ignored. */
    fun parse(uri: Uri?): Request? = runCatching {
        if (uri == null || uri.scheme != SCHEME || uri.authority != HOST) return null
        val allowed = setOf("feed", "guid", "audio", "t", "end")
        if (!allowed.containsAll(uri.queryParameterNames)) return null
        val feed = uri.getQueryParameter("feed")?.takeIf { it.startsWith("https://", true) && it.length <= 4096 } ?: return null
        val guid = uri.getQueryParameter("guid").orEmpty().takeIf { it.length <= 4096 } ?: return null
        val audio = uri.getQueryParameter("audio").orEmpty().takeIf { it.isEmpty() || it.startsWith("https://", true) && it.length <= 8192 } ?: return null
        if (guid.isEmpty() && audio.isEmpty()) return null
        // A present but malformed time rejects the whole link rather than silently opening at 0:00.
        val rawStart = uri.getQueryParameter("t"); val rawEnd = uri.getQueryParameter("end")
        val start = if (rawStart == null) 0L else rawStart.toLongOrNull()?.takeIf { it in 0..MAX_SECONDS } ?: return null
        val end = if (rawEnd == null) null else (rawEnd.toLongOrNull()?.takeIf { it in 0..MAX_SECONDS } ?: return null).takeIf { it > start }
        Request(feed, guid, audio, start * 1000, end?.times(1000))
    }.getOrNull()
}

/** Share cards: square, story and landscape images with the episode artwork, rendered off the main thread. */
enum class BrinkCardFormat(val label: String, val width: Int, val height: Int) {
    Square("Square", 1080, 1080), Story("Story", 1080, 1920), Landscape("Landscape", 1920, 1080)
}

internal object BrinkShareCards {
    suspend fun render(context: Context, episode: Episode, format: BrinkCardFormat, caption: String?): Bitmap {
        val art = runCatching {
            val result = coil3.SingletonImageLoader.get(context).execute(coil3.request.ImageRequest.Builder(context)
                .data(episode.artworkUrl.ifBlank { null } ?: episode.artwork).size(900).allowHardware(false)
                .memoryCachePolicy(coil3.request.CachePolicy.DISABLED).build())
            (result as? coil3.request.SuccessResult)?.image?.toBitmap()
        }.getOrNull()
        val bitmap = Bitmap.createBitmap(format.width, format.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.BLACK)
        val margin = format.width * .08f
        val landscape = format == BrinkCardFormat.Landscape
        val artSize = if (landscape) format.height * .62f else format.width - margin * 2
        val artLeft = if (landscape) margin else (format.width - artSize) / 2
        val artTop = if (landscape) (format.height - artSize) / 2 else margin * (if (format == BrinkCardFormat.Story) 2.5f else 1f)
        val rect = RectF(artLeft, artTop, artLeft + artSize, artTop + artSize)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (art != null) {
            canvas.save(); val clip = android.graphics.Path().apply { addRoundRect(rect, 48f, 48f, android.graphics.Path.Direction.CW) }
            canvas.clipPath(clip); canvas.drawBitmap(art, null, rect, paint); canvas.restore()
        } else { paint.color = 0xFF282828.toInt(); canvas.drawRoundRect(rect, 48f, 48f, paint) }
        val textLeft = if (landscape) rect.right + margin else margin
        val textWidth = (format.width - textLeft - margin).toInt()
        var y = if (landscape) rect.top else rect.bottom + margin * .6f
        fun block(text: String, size: Float, color: Int, bold: Boolean, maxLines: Int) {
            val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; textSize = size; isFakeBoldText = bold }
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, p, textWidth).setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(maxLines).setEllipsize(android.text.TextUtils.TruncateAt.END).build()
            canvas.save(); canvas.translate(textLeft, y); layout.draw(canvas); canvas.restore()
            y += layout.height + size * .5f
        }
        val scale = format.width / 1080f * (if (landscape) .8f else 1f)
        caption?.takeIf { it.isNotBlank() }?.let { block(it, 44f * scale, 0xFFB8B8B8.toInt(), false, 2) }
        block(episode.title, 64f * scale, android.graphics.Color.WHITE, true, 3)
        block(episode.showTitle, 44f * scale, 0xFFB8B8B8.toInt(), false, 2)
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8A8A8A.toInt(); textSize = 36f * scale }
            .let { canvas.drawText("Brink", margin, format.height - margin * .6f, it) }
        return bitmap
    }

    /** Writes into cache/shares (exposed only through Brink's FileProvider) and returns a share intent. */
    fun shareFile(context: Context, file: File, mime: String, text: String?): Intent {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".shares", file)
        return Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = mime; putExtra(Intent.EXTRA_STREAM, uri); text?.let { putExtra(Intent.EXTRA_TEXT, it) }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    fun shareDirectory(context: Context): File = File(context.cacheDir, "shares").apply {
        mkdirs()
        // Keep only recent share files so the cache cannot grow without bound.
        listFiles()?.sortedByDescending { it.lastModified() }?.drop(6)?.forEach { it.delete() }
    }
}
