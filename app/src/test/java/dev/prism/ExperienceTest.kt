package dev.prism

import android.content.Intent
import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.*
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*
import org.robolectric.shadow.api.Shadow

// The host SDK has no Android PDFium. Exercise the actual reader and caching
// against an instrumented page source. The Android suite uses real PdfRenderer.
@Implements(PdfRenderer::class)
class TestRenderer {
    private lateinit var fd: ParcelFileDescriptor

    companion object {
        @Volatile var closed = false
        @Volatile var renders = 0
    }

    @Implementation
    fun __constructor__(input: ParcelFileDescriptor) {
        if (input.statSize == 0L) throw IOException("Empty PDF")
        fd = input
        closed = false
        renders = 0
    }

    @Implementation fun getPageCount() = 240

    @Implementation
    fun openPage(n: Int): PdfRenderer.Page {
        val page = Shadow.newInstanceOf(PdfRenderer.Page::class.java)
        Shadow.extract<TestPage>(page).index = n
        return page
    }

    @Implementation
    fun close() {
        closed = true
        fd.close()
    }
}

@Implements(PdfRenderer.Page::class)
class TestPage {
    var index = 0

    @Implementation fun getWidth() = if (index == 239) 12000 else 600

    @Implementation
    fun getHeight() =
        when (index) {
            0 -> 600
            1 -> 350
            239 -> 18000
            else -> 800
        }

    @Implementation
    fun render(bitmap: Bitmap, clip: Rect?, matrix: Matrix?, mode: Int) {
        TestRenderer.renders++
        val canvas = Canvas(bitmap)
        if (matrix != null) canvas.concat(matrix)
        // Keep the artwork legible on the oversized final page at fit-to-width.
        val scale = getWidth() / 600f
        canvas.scale(scale, scale)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.rgb(18, 74, 112)
        paint.textSize = 40f
        canvas.drawText("Test page " + (index + 1), 36f, 90f, paint)
        paint.color = Color.rgb(170, 190, 215)
        for (n in 1..12) canvas.drawRect(36f, 110 + n * 28f, 540f, 120 + n * 28f, paint)
    }

    @Implementation fun close() {}
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], shadows = [TestRenderer::class, TestPage::class])
class ExperienceTest {
    @get:Rule val temp = org.junit.rules.TemporaryFolder()

    @Test
    fun pdfBudgetAndRestoration() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val f = temp.newFile("book.pdf")
        val item = Item(android.net.Uri.fromFile(f).toString(), f.name, "application/pdf", -1, 0)
        assertTrue(runCatching { PdfBook.open(ctx, item, ReadingMark()) }.isFailure)
        f.writeText("fixture")
        val book = PdfBook.open(ctx, item, ReadingMark(999))
        try {
            assertEquals(ReadingMark(), book.mark)
            assertEquals(240, book.count)
            assertEquals(1f, book.aspect(0))
            assertTrue(book.aspect(1) < 1)
            val key = PdfRegion(0, 700)
            assertSame(book.render(key), book.render(key))
            assertEquals(1, TestRenderer.renders)
            repeat(16) { book.render(PdfRegion(it, 1200)) }
            assertTrue(book.cachedBytes in 1..PDF_CACHE)
            assertTrue(book.render(PdfRegion(239, 3200)).height <= 1440)
            val tiles = pdfTiles(239, 4000, 6000, 2560, 500, 1080, 1900)
            assertTrue(tiles.size in 1..12)
            assertTrue(tiles.all { it.x >= 2304 })
            assertEquals(TILE, book.render(tiles.first()).width)
            assertEquals(180f, pdfLeft(0f, 180f, 2f, 0f, 600f, 2f))
            assertEquals(ReadingMark(12, .75f), readMark("a 12 0.75", "a"))
        } finally {
            book.close()
        }
        assertEquals(0, book.cachedBytes)
        assertTrue(TestRenderer.closed)
    }

    @Test
    fun transportBoundsAndCover() {
        assertEquals(0L, seekBy(4000, 12000, -5000))
        assertEquals(12000L, seekBy(9000, 12000, 5000))
        assertEquals(6000L, seekBy(1000, 12000, 5000))
        assertNull(decodeCover(byteArrayOf(1, 2, 3)))
        val bytes = ByteArrayOutputStream()
        Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
            .compress(Bitmap.CompressFormat.PNG, 100, bytes)
        assertTrue(requireNotNull(decodeCover(bytes.toByteArray())).width <= 640)
        assertTrue(returnDuration(50000, 12) in 300..460)
        assertTrue(returnDuration(2, 12) < returnDuration(500, 12))
    }

    @Test
    fun frameClockAndLargeDocument() {
        for (hz in listOf(60, 90, 120)) {
            val elapsed = 1_000_000_000L / hz
            var distance = 0f
            repeat(hz) { distance += edgeDistance(.5f, 960f, elapsed) }
            assertEquals(480f, distance, .01f)
        }
        assertEquals(0f, edgeDistance(0f, 960f, 1000000))
        assertEquals(38.4f, edgeDistance(1f, 960f, 1_000_000_000), .01f)
        assertEquals(0, pageAt(-.2f, 10000))
        assertEquals(5000, pageAt(.5f, 10000))
        assertEquals(9999, pageAt(1f, 10000))
        assertEquals(0, pageAt(1f, 1))
    }

    @Test
    fun oneShotOpenIntent() {
        val clip = Item("content://local/1", "recording", "video/mp4", 0, 0)
        val audio = clip.copy(uri = "content://local/2", type = "audio/mpeg")
        val request = PlaybackRequest()
        assertFalse(request.take(clip))
        request.request(clip, true)
        assertFalse(request.take(clip))
        request.request(audio, false)
        assertFalse(request.take(clip))
        assertTrue(request.take(audio))
        assertFalse(request.take(audio))
        request.request(clip, false)
        request.clear()
        assertFalse(request.take(clip))
    }

    @Test
    fun audioSessionLifecycle() {
        val ctx = RuntimeEnvironment.getApplication()
        val file = File("src/androidTest/assets/tone.wav").absoluteFile
        val item =
            Item(
                android.net.Uri.fromFile(file).toString(),
                file.name,
                "audio/wav",
                file.length(),
                0,
            )
        val deck = AudioDeck.open(ctx, item)
        deck.attach()
        assertFalse(deck.requested)
        deck.playFromViewer()
        val controller = Robolectric.buildService(AudioService::class.java).create()
        try {
            val service = controller.get()
            service.onStartCommand(Intent(ctx, AudioService::class.java), 0, 1)
            assertSame(service, deck.service)
            assertTrue(deck.requested)
            val notice = org.robolectric.Shadows.shadowOf(service).lastForegroundNotification
            assertEquals("tone.wav", notice.extras.getString(android.app.Notification.EXTRA_TITLE))
            assertEquals(2, notice.actions.size)
            deck.player.pause()
            deck.player.seekTo(1500)
            deck.expire()
            assertFalse(deck.requested)
            assertNull(deck.service)
            assertEquals(1500L, deck.player.currentPosition)
            deck.playFromViewer()
            service.onStartCommand(Intent(ctx, AudioService::class.java), 0, 2)
            deck.detach()
            assertSame(deck, AudioDeck.current)
            assertSame(deck, AudioDeck.open(ctx, item))
            deck.player.pause()
            assertFalse(deck.player.playWhenReady)
            deck.play()
            assertTrue(deck.player.playWhenReady)
            deck.stop()
            assertNull(AudioDeck.current)
        } finally {
            AudioDeck.current?.let {
                it.stop()
                it.detach()
            }
            controller.destroy()
        }
    }
}
