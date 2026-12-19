package dev.prism

import android.app.Notification
import android.app.NotificationManager
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.media.session.MediaController
import android.media.session.MediaSession
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*

class ExperienceDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @org.junit.Before
    fun configured() {
        kotlinx.coroutines.runBlocking { rule.activity.settings.edit { it[setupDone] = true } }
        rule.waitForIdle()
    }

    @Test
    fun pdfiumMixedAndScanned() = runBlocking {
        val ctx = rule.activity
        val file = File.createTempFile("document", ".pdf", ctx.cacheDir)
        val item = Item(Uri.fromFile(file).toString(), file.name, "application/pdf", -1, 0)
        try {
            file.writeText("corrupted")
            assertTrue(runCatching { PdfBook.open(ctx, item, ReadingMark()) }.isFailure)
            for (total in listOf(3, 240)) {
                val pdf = PdfDocument()
                try {
                    val ink =
                        Paint().apply {
                            color = Color.BLUE
                            textSize = 42f
                        }
                    for (n in 0 until total) {
                        val w = if (n == 1) 1000 else if (n == 2) 4500 else 600
                        val h = if (n == 2) 6300 else 800
                        val page = pdf.startPage(PdfDocument.PageInfo.Builder(w, h, n + 1).create())
                        if (n == 2) {
                            val image = Bitmap.createBitmap(1300, 2000, Bitmap.Config.ARGB_8888)
                            Canvas(image).apply {
                                drawColor(Color.WHITE)
                                drawRect(0f, 0f, 800f, 800f, ink)
                            }
                            page.canvas.drawBitmap(image, null, Rect(0, 0, w, h), null)
                        } else {
                            page.canvas.drawRect(0f, 0f, 90f, 90f, ink)
                            page.canvas.drawText("Page " + (n + 1), 12f, 150f, ink)
                        }
                        pdf.finishPage(page)
                    }
                    file.outputStream().use(pdf::writeTo)
                } finally {
                    pdf.close()
                }
                val book = PdfBook.open(ctx, item, ReadingMark(total - 1))
                try {
                    assertEquals(total, book.count)
                    assertEquals(total - 1, book.mark.index)
                    assertTrue(book.aspect(1) < 1)
                    assertTrue(Color.blue(book.render(PdfRegion(0, 600)).getPixel(40, 40)) > 200)
                    assertTrue(
                        Color.red(book.render(PdfRegion(2, 4500, 0, 0, true)).getPixel(50, 50)) < 40
                    )
                    book.render(PdfRegion(total - 1, 1600))
                    assertTrue(book.cachedBytes <= PDF_CACHE)
                } finally {
                    book.close()
                }
            }
        } finally {
            file.delete()
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun backgroundAndMediaControls() {
        val ctx = rule.activity
        val file = File.createTempFile("local", ".wav", ctx.cacheDir)
        val manager = ctx.getSystemService(NotificationManager::class.java)
        try {
            InstrumentationRegistry.getInstrumentation().context.assets.open("tone.wav").use { input
                ->
                file.outputStream().use { input.copyTo(it) }
            }
            val vm = ViewModelProvider(ctx)[Library::class.java]
            rule.waitUntil(15000) { !vm.loading.value }
            rule.onNodeWithText("Files").performClick()
            vm.crumbs.value = listOf("Test")
            vm.files.value =
                listOf(
                    Item(Uri.fromFile(file).toString(), file.name, "audio/wav", file.length(), 0)
                )
            rule.waitUntil(10000) {
                rule.onAllNodesWithText(file.name).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText(file.name).performClick()
            rule.onNodeWithText("Mute").performClick()

            rule.waitUntil(10000) {
                rule.runOnUiThread { AudioDeck.current?.player?.isPlaying == true }
            }
            val deck = rule.runOnUiThread { AudioDeck.current!! }
            fun notice() = manager.activeNotifications.firstOrNull { it.id == 25 }?.notification
            rule.waitUntil(10000) { notice() != null }
            val token =
                notice()!!
                    .extras
                    .getParcelable<MediaSession.Token>(Notification.EXTRA_MEDIA_SESSION)!!
            val controls = MediaController(ctx, token).transportControls
            controls.pause()
            rule.waitUntil(5000) { rule.runOnUiThread { !deck.player.playWhenReady } }
            controls.seekTo(2000)
            rule.waitUntil(5000) {
                rule.runOnUiThread { deck.player.currentPosition in 1900..2100 }
            }
            rule.onNodeWithText("+5").performClick()
            rule.waitUntil(5000) {
                rule.runOnUiThread { deck.player.currentPosition in 6900..7100 }
            }
            rule.onNodeWithText("−5").performClick()
            rule.waitUntil(5000) {
                rule.runOnUiThread { deck.player.currentPosition in 1900..2100 }
            }
            rule.onNodeWithText("1.0×").performClick()
            rule.onNodeWithText("1.25×").performClick()
            rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            controls.play()
            rule.waitUntil(6000) {
                rule.runOnUiThread { deck.player.isPlaying && deck.player.currentPosition > 2500 }
            }
            rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            rule.runOnUiThread {
                assertSame(deck, AudioDeck.current)
                assertEquals(1.25f, deck.player.playbackParameters.speed, .01f)
            }
            controls.stop()
            rule.waitUntil(5000) { notice() == null }
            rule.onNodeWithContentDescription("Back").performClick()
            rule.waitUntil(5000) { rule.runOnUiThread { AudioDeck.current == null } }
        } finally {
            rule.runOnUiThread { AudioDeck.current?.stop() }
            file.delete()
        }
    }
}
