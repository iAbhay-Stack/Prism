package dev.prism

import android.content.*
import android.graphics.*
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import coil.compose.AsyncImage

fun ContentResolver.boundedImage(uri: Uri): Bitmap {
    require(uri.scheme == "content")
    return ImageDecoder.decodeBitmap(ImageDecoder.createSource(this, uri)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val max = maxOf(info.size.width, info.size.height)
        require(max in 1..65536)
        decoder.setTargetSampleSize((max + 2047) / 2048)
    }
}

internal fun incomingImage(intent: Intent): Uri? {
    if (
        intent.action != Intent.ACTION_SEND ||
            intent.type?.startsWith("image/") != true ||
            intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0
    )
        return null
    return runCatching {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        }
        .getOrNull()
        ?.takeIf {
            it.scheme == "content" &&
                !it.authority.isNullOrBlank() &&
                !it.authority.orEmpty().substringAfterLast('@').startsWith("dev.prism")
        }
}

@Composable
fun SharedImage(intent: Intent, vm: Library, finish: () -> Unit) {
    val ctx = LocalContext.current
    val source = remember(intent) { incomingImage(intent) }
    AlertDialog(
        finish,
        title = { Text("Import to Space") },
        text = {
            if (source == null) Text("Choose a shared image from a content provider.")
            else
                Column {
                    AsyncImage(source, "Shared image", Modifier.fillMaxWidth().height(200.dp))
                    Text(
                        "Save a visible PNG copy in Pictures/Prism Screenshots, up to 2048 pixels on its longest side?"
                    )
                }
        },
        dismissButton = { TextButton(finish) { Text("Cancel") } },
        confirmButton = {
            if (source != null)
                TextButton({
                    finish()
                    vm.runIO {
                        val cr = ctx.contentResolver
                        val bitmap = cr.boundedImage(source)
                        val values =
                            ContentValues().apply {
                                put(
                                    "_display_name",
                                    "Screenshot-Prism-" + System.currentTimeMillis() + ".png",
                                )
                                put("relative_path", "Pictures/Prism Screenshots")
                                put("mime_type", "image/png")
                                put("is_pending", 1)
                            }
                        val dest =
                            requireNotNull(
                                cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                            )
                        try {
                            requireNotNull(cr.openOutputStream(dest)).use {
                                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                            }
                            check(
                                cr.update(
                                    dest,
                                    ContentValues().apply { put("is_pending", 0) },
                                    null,
                                    null,
                                ) == 1
                            )
                        } catch (e: Exception) {
                            cr.delete(dest, null, null)
                            throw e
                        }
                        vm.syncOnMain()
                        vm.message.value = "Saved in Space"
                    }
                }) {
                    Text("Import copy")
                }
        },
    )
}
