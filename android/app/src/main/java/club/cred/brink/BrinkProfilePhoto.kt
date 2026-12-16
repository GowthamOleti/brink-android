package club.cred.brink

import androidx.core.graphics.createBitmap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import androidx.exifinterface.media.ExifInterface
import android.net.Uri
import android.os.Build
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlin.math.roundToInt

/** A small, app-owned JPEG. The backup never needs access to the original photo or its URI. */
internal object BrinkProfilePhoto {
    const val KEY = "profilePhoto"
    private const val SIDE = 384
    private const val MAX_BYTES = 256 * 1024
    private const val MAX_ENCODED_LENGTH = ((MAX_BYTES + 2) / 3) * 4

    fun import(context: Context, uri: Uri): String {
        val resolver = context.contentResolver
        val source = if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
                val (width, height) = info.size.width to info.size.height
                val scale = minOf(1f, SIDE * 2f / maxOf(width, height))
                decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            require(bounds.outWidth > 0 && bounds.outHeight > 0)
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (longest / sample > SIDE * 2) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            checkNotNull(resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) })
        }
        val cropSize = minOf(source.width, source.height)
        val side = minOf(SIDE, cropSize)
        val left = (source.width - cropSize) / 2
        val top = (source.height - cropSize) / 2
        val photo = createBitmap(side, side)
        try {
            Canvas(photo).apply {
                drawColor(Color.WHITE)
                if (Build.VERSION.SDK_INT < 28) concat(legacyOrientation(context, uri, side))
                drawBitmap(source, Rect(left, top, left + cropSize, top + cropSize), Rect(0, 0, side, side), Paint(Paint.FILTER_BITMAP_FLAG))
            }
            return ByteArrayOutputStream().use { output ->
                check(photo.compress(Bitmap.CompressFormat.JPEG, 85, output) && output.size() <= MAX_BYTES)
                Base64.getEncoder().encodeToString(output.toByteArray())
            }
        } finally {
            source.recycle()
            photo.recycle()
        }
    }

    private fun legacyOrientation(context: Context, uri: Uri, side: Int): Matrix {
        val orientation = runCatching {
            context.contentResolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        }.getOrNull()
        val center = side / 2f
        return Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f, center, center)
                ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f, center, center)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f, center, center)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    setRotate(90f, center, center)
                    postScale(-1f, 1f, center, center)
                }
                ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f, center, center)
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    setRotate(90f, center, center)
                    postScale(1f, -1f, center, center)
                }
                ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(270f, center, center)
            }
        }
    }

    fun fromBackup(data: JSONObject): String? {
        if (!data.has(KEY)) return null
        val value = data.opt(KEY) as? String ?: throw IllegalArgumentException("Invalid profile photo in backup")
        checkedBytes(value)
        return value
    }

    fun bitmap(value: String): Bitmap? = runCatching {
        val bytes = checkedBytes(value)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()

    private fun checkedBytes(value: String): ByteArray {
        require(value.length in 1..MAX_ENCODED_LENGTH) { "Invalid profile photo size" }
        val bytes = Base64.getDecoder().decode(value)
        require(bytes.size in 4..MAX_BYTES && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() &&
            bytes[bytes.lastIndex - 1] == 0xff.toByte() && bytes.last() == 0xd9.toByte()) { "Invalid profile photo JPEG" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth in 1..SIDE && bounds.outWidth == bounds.outHeight && bounds.outMimeType == "image/jpeg") {
            "Invalid profile photo dimensions"
        }
        return bytes
    }
}
