package dev.prism

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.allViews
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PlaybackTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun openFixture(): Item {
        val file = File(rule.activity.cacheDir, "test-motion.mp4")
        val app = InstrumentationRegistry.getInstrumentation()
        app.context.assets.open("test-motion.mp4").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        val lib = ViewModelProvider(rule.activity)[Library::class.java]
        rule.waitUntil(10000) { !lib.loading.value }
        val item = Item(Uri.fromFile(file).toString(), file.name, "video/mp4", file.length(), 0)
        lib.photos.value = listOf(item)
        rule.waitUntil(10000) {
            rule.onAllNodesWithContentDescription(item.name).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithContentDescription(item.name).performClick()
        return item
    }

    @org.junit.Before
    fun configured() {
        kotlinx.coroutines.runBlocking { rule.activity.settings.edit { it[setupDone] = true } }
        rule.waitForIdle()
    }

    @Test
    fun transportAndSpeed() {
        val item = openFixture()
        val activity = rule.activity
        rule.onNodeWithText("1.0×").performClick()
        rule.onNodeWithText("1.5×").performClick()
        rule.onNodeWithText("1.5×").assertIsDisplayed()
        rule.waitUntil(10000) {
            rule.runOnUiThread {
                activity.window.decorView.allViews
                    .filterIsInstance<PlayerView>()
                    .single()
                    .player!!
                    .isPlaying
            }
        }
        rule.waitUntil(10000) {
            rule.onAllNodesWithContentDescription("Pause").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithContentDescription("Pause").performClick()
        rule.onNodeWithText("+5").performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithContentDescription(item.name).assertExists()
    }

    @Test
    fun rotationKeepsPlayerPositionAndIntent() {
        val activity = rule.activity
        val original = activity.requestedOrientation
        fun rotate(land: Boolean) {
            rule.runOnUiThread {
                activity.requestedOrientation =
                    if (land) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            rule.waitUntil(10000) {
                rule.activity.resources.configuration.orientation ==
                    if (land) Configuration.ORIENTATION_LANDSCAPE
                    else Configuration.ORIENTATION_PORTRAIT
            }
            rule.waitForIdle()
        }
        fun player() =
            activity.window.decorView.allViews.filterIsInstance<PlayerView>().single().player!!
        try {
            rotate(false)
            openFixture()
            val first = rule.runOnIdle { player() }
            rule.waitUntil(10000) {
                rule.runOnUiThread { first.playbackState == Player.STATE_READY }
            }
            rule.runOnIdle {
                first.volume = 0f
                first.setPlaybackSpeed(.5f)
                first.seekTo(1200)
                first.play()
            }
            rule.waitUntil(10000) {
                rule.runOnUiThread { first.isPlaying && first.currentPosition >= 1300 }
            }
            for (playing in listOf(true, false)) {
                if (!playing)
                    rule.runOnIdle {
                        first.pause()
                        first.volume = .4f
                        first.setPlaybackSpeed(1.5f)
                    }
                for (land in listOf(true, false, true, false)) {
                    val position =
                        rule.runOnIdle {
                            if (!playing) first.seekTo(if (land) 3550 else 1800)
                            first.currentPosition
                        }
                    rotate(land)
                    rule.runOnIdle {
                        assertSame(activity, rule.activity)
                        assertSame(first, player())
                        assertEquals(playing, first.playWhenReady)
                        assertEquals(
                            if (playing) .5f else 1.5f,
                            first.playbackParameters.speed,
                            .001f,
                        )
                        assertEquals(if (playing) 0f else .4f, first.volume, .001f)
                        if (playing) assertTrue(first.currentPosition >= position)
                        else
                            assertEquals(
                                position.toDouble(),
                                first.currentPosition.toDouble(),
                                100.0,
                            )
                    }
                    if (playing)
                        rule.waitUntil(4000) {
                            rule.runOnUiThread {
                                first.isPlaying && first.currentPosition > position
                            }
                        }
                }
            }
        } finally {
            rule.runOnUiThread { rule.activity.requestedOrientation = original }
        }
    }
}
