package club.cred.brink

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
    fun shareText(context: Context, episode: Episode, startMs: Long? = null, endMs: Long? = null, quote: String? = null): String = buildString {
        quote?.let(::excerpt)?.takeIf { it.isNotEmpty() }?.let { append('“').append(it.take(500)).append("”\n\n") }
        append(episode.title).append(" — ").append(episode.showTitle)
        if (startMs != null && startMs > 0) {
            append("\n").append(if (endMs != null && endMs > startMs) "${clock(startMs)}–${clock(endMs)}"
                else context.getString(R.string.brink_ui2_share_from_time, clock(startMs)))
        }
        publisherLink(episode, startMs).takeIf { it.isNotEmpty() }?.let { append("\n").append(it) }
        link(episode, startMs, endMs)?.let { append("\n").append(context.getString(R.string.brink_ui2_share_open_in_brink, it.toString())) }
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

internal object BrinkBookmarkSharing {
    fun canShare(episode: Episode?): Boolean = episode != null && episode.showId != "local-files" &&
        listOf(episode.feedUrl, episode.audio).all { raw -> runCatching {
            val uri = java.net.URI(raw)
            uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.rawUserInfo == null
        }.getOrDefault(false) }

    /** A saved note stays private; only the explicitly saved transcript passage is shared. */
    fun text(context: Context, episode: Episode, bookmark: Bookmark): String? {
        if (bookmark.episodeId != episode.id || !canShare(episode)) return null
        return BrinkShareLinks.shareText(context, episode, bookmark.positionMs.coerceAtLeast(0),
            quote = bookmark.excerpt.takeIf { it.isNotBlank() })
    }
}

/** Share cards: square, story and landscape images with the episode artwork, rendered off the main thread. */
enum class BrinkCardFormat(val label: String, val width: Int, val height: Int) {
    Square("Square", 1080, 1080), Story("Story", 1080, 1920), Landscape("Landscape", 1920, 1080)
}

enum class BrinkCardStyle(val label: Int) {
    Cover(R.string.brink_card_cover), Editorial(R.string.brink_card_editorial), Split(R.string.brink_card_split), Minimal(R.string.brink_card_minimal)
}

internal data class BrinkCardContent(val title: String, val subtitle: String, val artwork: Int, val artworkUrl: String) {
    constructor(episode: Episode) : this(episode.title, episode.showTitle, episode.artwork, episode.artworkUrl)
    constructor(show: Show) : this(show.title, show.publisher, show.artwork, show.artworkUrl)
}

internal object BrinkShareCards {
    suspend fun render(context: Context, card: BrinkCardContent, format: BrinkCardFormat, caption: String?,
        style: BrinkCardStyle, outputWidth: Int = format.width, outputHeight: Int = format.height): Bitmap {
        require(outputWidth in 240..1920 && outputHeight in 240..1920)
        val art = try {
            val result = coil3.SingletonImageLoader.get(context).execute(coil3.request.ImageRequest.Builder(context)
                .data(card.artworkUrl.ifBlank { null } ?: card.artwork).size(minOf(900, outputWidth, outputHeight)).allowHardware(false)
                .memoryCachePolicy(coil3.request.CachePolicy.DISABLED).build())
            (result as? coil3.request.SuccessResult)?.image?.toBitmap()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        currentCoroutineContext().ensureActive()
        val bitmap = Bitmap.createBitmap(outputWidth, outputHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val dark = 0xFF151515.toInt()
        val white = android.graphics.Color.WHITE
        val accent = art?.getPixel(art.width / 2, art.height / 2)?.let { ColorUtils.setAlphaComponent(it, 255) } ?: 0xFF303030.toInt()
        val background = when (style) {
            BrinkCardStyle.Cover -> accent
            BrinkCardStyle.Editorial -> 0xFFFAF7F0.toInt()
            BrinkCardStyle.Split -> ColorUtils.blendARGB(white, accent, .16f)
            BrinkCardStyle.Minimal -> 0xFFFAFAFA.toInt()
        }
        val ink = if (ColorUtils.calculateContrast(dark, background) >= ColorUtils.calculateContrast(white, background)) dark else white
        val secondaryInk = ColorUtils.blendARGB(ink, background, .22f)
        canvas.drawColor(background)
        val shortEdge = minOf(outputWidth, outputHeight).toFloat()
        val margin = shortEdge * .075f
        val landscape = format == BrinkCardFormat.Landscape
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        fun artwork(x: Float, y: Float, size: Float) {
            val rect = RectF(x, y, x + size, y + size)
            val radius = shortEdge * .022f
            if (art == null) {
                paint.color = ColorUtils.blendARGB(background, ink, .12f)
                canvas.drawRoundRect(rect, radius, radius, paint)
                return
            }
            val crop = minOf(art.width, art.height)
            val left = (art.width - crop) / 2
            val top = (art.height - crop) / 2
            canvas.save()
            val clip = android.graphics.Path().apply { addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW) }
            canvas.clipPath(clip)
            canvas.drawBitmap(art, android.graphics.Rect(left, top, left + crop, top + crop), rect, paint)
            canvas.restore()
        }
        val scale = shortEdge / 1080f
        fun textBlock(x: Float, start: Float, width: Float, titleSize: Float, centered: Boolean = false, serif: Boolean = false) {
            var y = start
            val alignment = if (centered) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL
            fun block(text: String, size: Float, color: Int, bold: Boolean, maxLines: Int) {
                if (text.isBlank()) return
                val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    this.color = color
                    textSize = size * scale
                    typeface = Typeface.create(if (bold && serif) "serif" else "sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
                }
                val textWidth = width.toInt().coerceAtLeast(1)
                val layout = StaticLayout.Builder.obtain(text, 0, text.length, p, textWidth)
                    .setAlignment(alignment).setIncludePad(false).setMaxLines(maxLines).setEllipsize(android.text.TextUtils.TruncateAt.END).build()
                canvas.save(); canvas.translate(x, y); layout.draw(canvas); canvas.restore()
                y += layout.height + size * scale * .28f
            }
            block(card.title, titleSize, ink, true, 3)
            block(card.subtitle, 36f, secondaryInk, false, 2)
            if (caption != null) block(caption, 30f, secondaryInk, false, 2)
        }
        val width = outputWidth - 2 * margin
        when (style) {
            BrinkCardStyle.Cover -> {
                val size = shortEdge * if (landscape) .64f else .49f
                if (landscape) {
                    artwork(margin, (outputHeight - size) / 2, size)
                    textBlock(margin * 2 + size, outputHeight * .27f, width - margin - size, 66f)
                } else {
                    val top = outputHeight * if (format == BrinkCardFormat.Story) .18f else .07f
                    artwork((outputWidth - size) / 2, top, size)
                    textBlock(margin, top + size + margin * .7f, width, 61f, centered = true)
                }
            }
            BrinkCardStyle.Editorial -> {
                val size = shortEdge * .31f
                textBlock(margin, outputHeight * .17f, if (landscape) width - size - margin else width, 76f, serif = true)
                artwork(outputWidth - margin - size, outputHeight - margin - size, size)
            }
            BrinkCardStyle.Split -> {
                val size = shortEdge * if (landscape) .54f else .35f
                artwork(margin, (outputHeight - size) / 2, size)
                textBlock(margin * 1.65f + size, outputHeight * .30f, width - margin * .65f - size, 52f)
            }
            BrinkCardStyle.Minimal -> {
                val size = shortEdge * .14f
                textBlock(margin, outputHeight * .26f, width, 82f)
                artwork(outputWidth - margin - size, outputHeight - margin - size, size)
            }
        }
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = secondaryInk; textSize = 34f * scale }
            .let { canvas.drawText("Brink", margin, outputHeight - margin * .6f, it) }
        return bitmap
    }

    /** Writes into cache/shares (exposed only through Brink's FileProvider) and returns a share intent. */
    fun shareFile(context: Context, file: File, mime: String, text: String?): Intent {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".shares", file)
        return Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = mime; putExtra(Intent.EXTRA_STREAM, uri); text?.let { putExtra(Intent.EXTRA_TEXT, it) }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, context.getString(R.string.brink_ui_share_29887a)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    fun shareDirectory(context: Context): File = File(context.cacheDir, "shares").apply {
        mkdirs()
        // Keep only recent share files so the cache cannot grow without bound.
        listFiles()?.sortedByDescending { it.lastModified() }?.drop(6)?.forEach { it.delete() }
    }
}
