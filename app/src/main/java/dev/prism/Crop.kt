package dev.prism

import kotlin.math.*

/** Unit coordinates in the upright image after the user's quarter turns and flip. */
data class Crop(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
) {
    val width
        get() = right - left

    val height
        get() = bottom - top

    fun turn(clockwise: Boolean) =
        if (clockwise) Crop(1 - bottom, left, 1 - top, right)
        else Crop(top, 1 - right, bottom, 1 - left)

    fun flip() = Crop(1 - right, top, 1 - left, bottom)

    fun fit(ratio: Float): Crop {
        require(ratio > 0 && ratio.isFinite())
        val w = min(width, height * ratio)
        val h = w / ratio
        val x = left + (width - w) / 2
        val y = top + (height - h) / 2
        return Crop(x, y, x + w, y + h)
    }

    // Each axis has a near (-1), far (+1) or inactive (0) handle.
    fun drag(
        hx: Int,
        hy: Int,
        dx: Float,
        dy: Float,
        ratio: Float?,
        minW: Float,
        minH: Float,
    ): Crop {
        if (hx == 0 && hy == 0) {
            val x = dx.coerceIn(-left, 1 - right)
            val y = dy.coerceIn(-top, 1 - bottom)
            return Crop(left + x, top + y, right + x, bottom + y)
        }
        val cx = (left + right) / 2
        val cy = (top + bottom) / 2
        val maxW =
            when (hx) {
                -1 -> right
                1 -> 1 - left
                else -> 2 * min(cx, 1 - cx)
            }
        val maxH =
            when (hy) {
                -1 -> bottom
                1 -> 1 - top
                else -> 2 * min(cy, 1 - cy)
            }
        var w = width + hx * dx
        var h = height + hy * dy
        if (ratio != null) {
            val limit = min(maxW, maxH * ratio)
            val requested =
                when {
                    hx == 0 -> h * ratio
                    hy == 0 -> w
                    else -> (w + h * ratio) / 2
                }
            w = requested.coerceIn(min(limit, max(minW, minH * ratio)), limit)
            h = w / ratio
        } else {
            w = w.coerceIn(min(maxW, minW), maxW)
            h = h.coerceIn(min(maxH, minH), maxH)
        }
        val x =
            when (hx) {
                -1 -> right - w
                1 -> left
                else -> cx - w / 2
            }
        val y =
            when (hy) {
                -1 -> bottom - h
                1 -> top
                else -> cy - h / 2
            }
        return Crop(
            x.coerceAtLeast(0f),
            y.coerceAtLeast(0f),
            (x + w).coerceAtMost(1f),
            (y + h).coerceAtMost(1f),
        )
    }

    fun pixels(w: Int, h: Int): PixelCrop {
        val x = (left * w).roundToInt().coerceIn(0, w - 1)
        val y = (top * h).roundToInt().coerceIn(0, h - 1)
        return PixelCrop(
            x,
            y,
            (right * w).roundToInt().coerceIn(x + 1, w) - x,
            (bottom * h).roundToInt().coerceIn(y + 1, h) - y,
        )
    }
}

data class PixelCrop(val x: Int, val y: Int, val width: Int, val height: Int)
