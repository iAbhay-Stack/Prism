package dev.prism

import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.*
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "mdpi")
class BloomTest {
    private val ctx = RuntimeEnvironment.getApplication()

    private fun render(name: String, drawable: Drawable, side: Int = 240): Bitmap {
        val image = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, side, side)
        drawable.draw(Canvas(image))
        val dir = File("build/prism-screens").apply { mkdirs() }
        File(dir, "Bloom$name.png").outputStream().use {
            image.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        return image
    }

    @Test
    fun launcherAndTintLayers() {
        assertEquals(R.mipmap.prism, ctx.applicationInfo.icon)
        val icon = ctx.getDrawable(R.mipmap.prism) as AdaptiveIconDrawable
        val adaptive = render("Adaptive", icon)
        assertTrue(Color.red(adaptive.getPixel(120, 120)) > 100)
        val foreground = render("Layer", icon.foreground, 108)
        val mono = render("Mono", requireNotNull(icon.monochrome), 108)
        for (layer in listOf(foreground, mono)) {
            assertTrue(Color.alpha(layer.getPixel(54, 54)) > 200)
            for (x in 0..107) for (y in 0..107) if (Math.hypot(x - 53.5, y - 53.5) > 33)
                assertTrue(Color.alpha(layer.getPixel(x, y)) < 16)
        }
        val notification =
            render(
                "Notification",
                requireNotNull(ctx.getDrawable(R.drawable.bloom_notification)),
                48,
            )
        assertTrue(Color.alpha(notification.getPixel(24, 24)) > 200)
        assertEquals(0, Color.alpha(notification.getPixel(0, 0)))
    }

    @Test
    fun dayAndNightLaunchResources() {
        for (night in listOf(false, true)) {
            val configuration = Configuration(ctx.resources.configuration)
            configuration.uiMode =
                if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            val c = ctx.createConfigurationContext(configuration)
            val theme = c.resources.newTheme().apply { applyStyle(R.style.PrismTheme, true) }
            val id = android.util.TypedValue()
            assertTrue(
                theme.resolveAttribute(android.R.attr.windowSplashScreenAnimatedIcon, id, true)
            )
            assertEquals(R.mipmap.prism, id.resourceId)
            assertTrue(
                theme.resolveAttribute(android.R.attr.windowSplashScreenBackground, id, true)
            )
            val launch =
                render(
                    if (night) "Night" else "Day",
                    requireNotNull(c.getDrawable(R.drawable.launch)),
                    320,
                )
            assertEquals(night, Color.red(launch.getPixel(0, 0)) < 100)
            assertEquals(id.data, launch.getPixel(0, 0))
            assertTrue(Color.red(launch.getPixel(160, 160)) > 100)
        }
    }

    @Test
    fun legacySilhouettes() {
        for ((density, side) in
            mapOf("mdpi" to 48, "hdpi" to 72, "xhdpi" to 96, "xxhdpi" to 144, "xxxhdpi" to 192)) {
            val bitmap =
                requireNotNull(BitmapFactory.decodeFile("src/main/res/mipmap-$density/prism.png"))
            assertEquals(side, bitmap.width)
            assertEquals(side, bitmap.height)
            assertEquals(0, Color.alpha(bitmap.getPixel(0, 0)))
            assertTrue(Color.red(bitmap.getPixel(side / 2, side / 2)) > 130)
            if (side == 192) render("Legacy", BitmapDrawable(ctx.resources, bitmap), side)
        }
    }
}
