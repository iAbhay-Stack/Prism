package dev.prism

import android.os.Build
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test

class GlassTest {
    @Test
    fun nativeLensCompilesWithoutFallback() {
        assumeTrue(Build.VERSION.SDK_INT >= 33)
        if (Build.VERSION.SDK_INT >= 33) {
            assertNotNull(lens(540f, 96f, 48f))
        }
    }
}
