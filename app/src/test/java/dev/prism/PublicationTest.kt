package dev.prism

import android.content.*
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.graphics.*
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.*
import org.robolectric.shadows.ShadowContentResolver

// Exercise the real pending-write/read-back/publish sequence without touching user storage.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PublicationTest {
    private class TestImages(val output: File, val failRead: Boolean) : ContentProvider() {
        var published = false
        var removed = false
        val destination =
            ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, 77)

        override fun onCreate() = true

        override fun getType(uri: Uri) = "image/jpeg"

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            check(uri == MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            check(values?.getAsInteger("is_pending") == 1)
            return destination
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            args: Array<out String>?,
            sort: String?,
        ): Cursor? = null

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            check(uri == destination)
            if (failRead && mode == "r") throw java.io.FileNotFoundException("Unreadable result")
            return ParcelFileDescriptor.open(output, ParcelFileDescriptor.parseMode(mode))
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            args: Array<out String>?,
        ): Int {
            check(uri == destination && output.length() > 0)
            check(values?.getAsInteger("is_pending") == 0)
            published = true
            return 1
        }

        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
            check(uri == destination)
            removed = output.delete()
            return 1
        }
    }

    @Test
    fun publishesVerifiedCopyAndCleansUpFailedWrite() {
        val ctx = RuntimeEnvironment.getApplication()
        val cr = ctx.contentResolver
        val art =
            Bitmap.createBitmap(72, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
        val original = File(ctx.cacheDir, "original.png")
        original.outputStream().use { art.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val before = original.readBytes()
        val item =
            Item(
                Uri.fromFile(original).toString(),
                original.name,
                "image/png",
                original.length(),
                0,
            )
        for (fail in listOf(false, true)) {
            val provider = TestImages(File(ctx.cacheDir, "output-$fail.jpg"), fail)
            provider.attachInfo(ctx, ProviderInfo().apply { authority = "media" })
            ShadowContentResolver.registerProviderInternal("media", provider)
            val edit = Edits(crop = Crop(.25f, 0f, .75f, 1f)).turn(true)
            if (fail) {
                assertThrows(Exception::class.java) { cr.edited(item, edit) }
                assertTrue(provider.removed)
                assertFalse(provider.published)
            } else {
                val target = cr.edited(item, edit)
                assertTrue(provider.published)
                assertFalse(provider.removed)
                val image = cr.openInputStream(target)!!.use { BitmapFactory.decodeStream(it)!! }
                assertEquals(48, image.width)
                assertEquals(36, image.height)
            }
            assertArrayEquals(before, original.readBytes())
        }
    }
}
