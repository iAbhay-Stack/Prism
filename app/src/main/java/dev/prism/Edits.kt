package dev.prism

import android.graphics.ColorMatrix

data class Edits(
    val crop: Crop = Crop(),
    val angle: Float = 0f,
    val mirrored: Boolean = false,
    val light: Float = 0f,
    val contrast: Float = 1f,
    val exposure: Float = 0f,
    val saturation: Float = 1f,
    val warmth: Float = 0f,
) {
    fun turn(clockwise: Boolean) =
        copy(angle = (angle + if (clockwise) 90f else 270f) % 360f, crop = crop.turn(clockwise))

    fun flip() = copy(angle = (360f - angle) % 360f, mirrored = !mirrored, crop = crop.flip())

    fun colors(): ColorMatrix {
        val gain = contrast * Math.pow(2.0, exposure.toDouble()).toFloat()
        val bias = 128f * (1 - contrast) + light
        return ColorMatrix().apply {
            setSaturation(saturation)
            postConcat(
                ColorMatrix(
                    floatArrayOf(
                        gain,
                        0f,
                        0f,
                        0f,
                        bias + warmth,
                        0f,
                        gain,
                        0f,
                        0f,
                        bias,
                        0f,
                        0f,
                        gain,
                        0f,
                        bias - warmth,
                        0f,
                        0f,
                        0f,
                        1f,
                        0f,
                    )
                )
            )
        }
    }
}
