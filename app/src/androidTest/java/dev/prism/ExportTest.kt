package dev.prism

import android.graphics.*
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ExportTest {
    @Test
    fun pendingCopyIsReadableAndDiscoverable() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val cr = ctx.contentResolver
        val source = File.createTempFile("orientation-", ".jpg", ctx.cacheDir)
        var saved: Uri? = null
        try {
            val image = Bitmap.createBitmap(320, 160, Bitmap.Config.ARGB_8888)
            image.eraseColor(Color.BLUE)
            Canvas(image).drawRect(0f, 0f, 160f, 160f, Paint().apply { color = Color.RED })
            source.outputStream().use {
                assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 98, it))
            }
            ExifInterface(source).apply {
                setAttribute(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_ROTATE_90.toString(),
                )
                saveAttributes()
            }
            val original = source.readBytes()
            val item =
                Item(Uri.fromFile(source).toString(), source.name, "image/jpeg", source.length(), 0)
            val result = cr.edited(item, Edits(crop = Crop(0f, 0f, 1f, .75f)).turn(false))
            saved = result
            val copy = cr.openInputStream(result)!!.use { BitmapFactory.decodeStream(it)!! }
            assertEquals(240, copy.width)
            assertEquals(160, copy.height)
            assertTrue(Color.red(copy.getPixel(20, 40)) > 220)
            assertTrue(Color.blue(copy.getPixel(200, 40)) > 220)
            // MediaStore may return an external_primary URI for the same external row.
            assertTrue(
                cr.media {}.any { it.image && it.id.lastPathSegment == result.lastPathSegment }
            )
            assertArrayEquals(original, source.readBytes())
        } finally {
            source.delete()
            saved?.let { cr.delete(it, null, null) }
        }
    }
}
