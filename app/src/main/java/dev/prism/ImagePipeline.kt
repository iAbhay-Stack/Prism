package dev.prism

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.*
import android.net.Uri
import android.provider.MediaStore
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import kotlin.math.*

/** ImageDecoder applies EXIF (including reflections) before either user transform. */
fun ContentResolver.decodeEditorImage(item: Item, preview: Boolean): Bitmap {
    val pixelBudget =
        if (preview) 2_000_000L else min(24_000_000L, Runtime.getRuntime().maxMemory() / 20L)
    val maxEdge = if (preview) 2048 else 8192
    return ImageDecoder.decodeBitmap(ImageDecoder.createSource(this, item.id)) { decoder, info, _ ->
        val w = info.size.width
        val h = info.size.height
        require(w > 0 && h > 0)
        val scale = minOf(1.0, maxEdge.toDouble() / max(w, h), sqrt(pixelBudget.toDouble() / w / h))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        if (scale < 1.0)
            decoder.setTargetSize(max(1, (scale * w).toInt()), max(1, (scale * h).toInt()))
    }
}

class ImagePlan(val bitmap: Bitmap, edit: Edits) {
    private val swapped = edit.angle % 180f != 0f
    val width = if (swapped) bitmap.height else bitmap.width
    val height = if (swapped) bitmap.width else bitmap.height
    val region = edit.crop.pixels(width, height)
    private val transform =
        Matrix().apply {
            setTranslate(-bitmap.width / 2f, -bitmap.height / 2f)
            if (edit.mirrored) postScale(-1f, 1f)
            postRotate(edit.angle)
            postTranslate(width / 2f - region.x, height / 2f - region.y)
        }
    private val paint =
        Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(edit.colors())
        }

    fun draw(canvas: Canvas) {
        canvas.withClip(0, 0, region.width, region.height) {
            canvas.drawColor(Color.BLACK)
            canvas.drawBitmap(bitmap, transform, paint)
        }
    }

    fun render(): Bitmap = createBitmap(region.width, region.height).also { draw(Canvas(it)) }
}

fun ContentResolver.renderEdits(item: Item, edit: Edits, markup: Boolean = false): Bitmap {
    val original = decodeEditorImage(item, markup)
    try {
        return ImagePlan(original, edit).render()
    } finally {
        original.recycle()
    }
}

fun ContentResolver.edited(item: Item, edit: Edits): Uri {
    val rendered = renderEdits(item, edit)
    return try {
        saveCopy(rendered)
    } finally {
        rendered.recycle()
    }
}

fun ContentResolver.saveCopy(result: Bitmap): Uri {
    val values =
        ContentValues().apply {
            put(
                MediaStore.Images.Media.DISPLAY_NAME,
                "Prism-" + System.currentTimeMillis() + ".jpg",
            )
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Prism")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
    val uri = requireNotNull(insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
    try {
        requireNotNull(openOutputStream(uri)).use {
            check(result.compress(Bitmap.CompressFormat.JPEG, 94, it))
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        requireNotNull(openInputStream(uri)).use { BitmapFactory.decodeStream(it, null, bounds) }
        check(bounds.outWidth == result.width && bounds.outHeight == result.height) {
            "Saved image could not be verified"
        }
        check(
            update(
                uri,
                ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
                null,
                null,
            ) > 0
        )
        return uri
    } catch (e: Exception) {
        runCatching { delete(uri, null, null) }
        throw e
    }
}
