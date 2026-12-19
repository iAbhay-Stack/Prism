package dev.prism

import android.graphics.*
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.File
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.*

class CropTest {
    @Test
    fun edgesCornersMoveAndAspect() {
        val full = Crop()
        val sub = full.drag(-1, 0, .25f, .1f, null, .05f, .05f)
        assertEquals(PixelCrop(100, 0, 300, 300), sub.pixels(400, 300))
        val corner = sub.drag(1, 1, -.25f, -.5f, null, .05f, .05f)
        assertEquals(PixelCrop(100, 0, 200, 150), corner.pixels(400, 300))
        val moved = corner.drag(0, 0, 1f, 1f, null, .05f, .05f)
        assertEquals(PixelCrop(200, 150, 200, 150), moved.pixels(400, 300))
        for (aspect in listOf(1f, 4f / 3, 16f / 9, 3f / 4)) {
            val ratio = aspect / (3f / 4)
            val frame = full.fit(ratio)
            for (x in -1..1) for (y in -1..1) {
                val resized = frame.drag(x, y, .21f, -.35f, ratio, .05f, .05f)
                assertEquals(aspect, resized.width * 300 / (resized.height * 400), .001f)
                assertTrue(
                    resized.left >= 0 &&
                        resized.top >= 0 &&
                        resized.bottom <= 1 &&
                        resized.right <= 1
                )
            }
        }
    }

    @Test
    fun scaledBounds() {
        val draft = Crop(.125f, .125f, .875f, .875f)
        assertEquals(PixelCrop(500, 375, 3000, 2250), draft.pixels(4000, 3000))
        assertEquals(PixelCrop(50, 38, 300, 225), draft.pixels(400, 300))
        assertEquals(draft, draft.turn(true).turn(false))
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ImageTest {
    private val ctx
        get() = RuntimeEnvironment.getApplication()

    private fun pattern(w: Int, h: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) for (x in 0 until w) bitmap.setPixel(
            x,
            y,
            Color.rgb(x * 255 / w, y * 255 / h, 80),
        )
        return bitmap
    }

    @Test
    fun eachPixelSurvivesRotateAndCrop() {
        for ((w, h) in listOf(16 to 8, 8 to 16, 9 to 11)) {
            val src = pattern(w, h)
            for (clockwise in listOf(true, false)) {
                val edit = Edits(crop = Crop(.25f, 0f, .75f, 1f))
                val cropped = ImagePlan(src, edit).render()
                val turned = ImagePlan(src, edit.turn(clockwise)).render()
                assertEquals(cropped.height, turned.width)
                assertEquals(cropped.width, turned.height)
                for (y in 0 until turned.height) for (x in 0 until turned.width) {
                    val pixel =
                        if (clockwise) cropped.getPixel(y, cropped.height - 1 - x)
                        else cropped.getPixel(cropped.width - 1 - y, x)
                    assertEquals(pixel, turned.getPixel(x, y))
                }
                assertTrue(
                    cropped.sameAs(ImagePlan(src, edit.turn(clockwise).turn(!clockwise)).render())
                )
            }
        }
    }

    @Test
    fun exifUprightPreviewAndReopenedJpeg() {
        val input = File(ctx.cacheDir, "orientation.jpg")
        input.outputStream().use {
            assertTrue(pattern(160, 80).compress(Bitmap.CompressFormat.JPEG, 97, it))
        }
        ExifInterface(input).apply {
            setAttribute(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_ROTATE_90.toString(),
            )
            saveAttributes()
        }
        val before = input.readBytes()
        val item =
            Item(Uri.fromFile(input).toString(), input.name, "image/jpeg", input.length(), 0L)
        val cr = ctx.contentResolver
        val preview = cr.decodeEditorImage(item, true)
        assertEquals(80, preview.width)
        assertEquals(160, preview.height)
        val edit = Edits(crop = Crop(0f, 0f, 1f, .75f)).turn(false)
        val result = cr.renderEdits(item, edit)
        assertTrue(ImagePlan(preview, edit).render().sameAs(result))
        val copy = File(ctx.cacheDir, "result.jpg")
        copy.outputStream().use { assertTrue(result.compress(Bitmap.CompressFormat.JPEG, 94, it)) }
        val restored = BitmapFactory.decodeFile(copy.path)
        assertEquals(120, restored.width)
        assertEquals(80, restored.height)
        assertTrue(Color.red(restored.getPixel(108, 20)) > Color.red(restored.getPixel(10, 20)))
        assertArrayEquals(before, input.readBytes())
    }
}
