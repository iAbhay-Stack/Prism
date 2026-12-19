package dev.prism

import android.content.ContentResolver
import androidx.exifinterface.media.ExifInterface

fun ContentResolver.exif(i: Item): String =
    read(i).use { input ->
        val tags = ExifInterface(input)
        listOf(
                ExifInterface.TAG_MAKE,
                ExifInterface.TAG_MODEL,
                ExifInterface.TAG_DATETIME_ORIGINAL,
                ExifInterface.TAG_F_NUMBER,
                ExifInterface.TAG_EXPOSURE_TIME,
                ExifInterface.TAG_FOCAL_LENGTH,
            )
            .mapNotNull { tag -> tags.getAttribute(tag)?.let { tag + " · " + it.take(100) } }
            .joinToString("\n")
            .ifBlank { "No camera metadata available" }
    }
