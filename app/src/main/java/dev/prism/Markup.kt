package dev.prism

import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import kotlinx.coroutines.*

private data class Mark(val kind: String, val from: Offset, val to: Offset, val text: String) {
    fun bounds() =
        Rect(minOf(from.x, to.x), minOf(from.y, to.y), maxOf(from.x, to.x), maxOf(from.y, to.y))
}

private fun render(base: Bitmap, marks: List<Mark>): Bitmap {
    val image = base.copy(Bitmap.Config.ARGB_8888, true)
    val canvas = android.graphics.Canvas(image)
    val paint = android.graphics.Paint()
    marks.forEach { mark ->
        val r = mark.bounds()
        paint.color =
            if (mark.kind == "Redact") android.graphics.Color.BLACK else android.graphics.Color.RED
        paint.strokeWidth = maxOf(4f, image.width / 140f)
        when (mark.kind) {
            "Redact" -> canvas.drawRect(r.left, r.top, r.right, r.bottom, paint)
            "Line" -> canvas.drawLine(mark.from.x, mark.from.y, mark.to.x, mark.to.y, paint)
            "Text" -> {
                paint.textSize = maxOf(16f, r.height)
                canvas.drawText(mark.text, mark.from.x, mark.from.y, paint)
            }
        }
    }
    return image
}

@Composable
fun Markup(base: Bitmap, close: () -> Unit, save: (Bitmap) -> Unit) {
    val edits = remember { mutableStateListOf<Mark>() }
    var cursor by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf("Redact") }
    var caption by remember { mutableStateOf("") }
    var active by remember { mutableStateOf<Mark?>(null) }
    val applied = edits.take(cursor)
    val prepared by
        produceState<Bitmap?>(null, applied) {
            value = null
            value = withContext(Dispatchers.Default) { render(base, applied) }
        }
    Dialog(
        close,
        DialogProperties(usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(12.dp)) {
                Choices(listOf("Redact", "Line", "Text"), mode) { mode = it }
                if (mode == "Text")
                    OutlinedTextField(
                        caption,
                        { caption = it },
                        label = { Text("Caption") },
                        singleLine = true,
                    )
                Text(
                    "Drag to mark. Check the saved copy before sharing.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box(Modifier.aspectRatio(base.width.toFloat() / base.height)) {
                        Image(
                            (prepared ?: base).asImageBitmap(),
                            "Markup preview",
                            Modifier.fillMaxSize(),
                            contentScale = ContentScale.FillBounds,
                        )
                        Canvas(
                            Modifier.fillMaxSize().pointerInput(mode, caption) {
                                fun point(p: Offset) =
                                    Offset(
                                        (p.x / size.width).coerceIn(0f, 1f) * base.width,
                                        (p.y / size.height).coerceIn(0f, 1f) * base.height,
                                    )
                                detectDragGestures(
                                    onDragStart = {
                                        active = Mark(mode, point(it), point(it), caption)
                                    },
                                    onDragCancel = { active = null },
                                    onDragEnd = {
                                        active?.let {
                                            if (it.kind != "Text" || caption.isNotBlank()) {
                                                while (edits.size > cursor) edits.removeAt(
                                                    edits.lastIndex
                                                )
                                                edits.add(it)
                                                cursor++
                                            }
                                        }
                                        active = null
                                    },
                                ) { change, _ ->
                                    active = active?.copy(to = point(change.position))
                                }
                            }
                        ) {
                            listOfNotNull(active).forEach {
                                val scale = size.width / base.width
                                val rect = it.bounds()
                                if (it.kind == "Redact")
                                    drawRect(Color.Black, rect.topLeft * scale, rect.size * scale)
                                else drawLine(Color.Red, it.from * scale, it.to * scale, 4f)
                            }
                        }
                    }
                }
                val scope = rememberCoroutineScope()
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(close) { Text("Cancel") }
                    TextButton({ cursor-- }, enabled = cursor > 0) { Text("Undo") }
                    TextButton({ cursor++ }, enabled = cursor < edits.size) { Text("Redo") }
                    Button(
                        {
                            scope.launch {
                                save(withContext(Dispatchers.Default) { render(base, applied) })
                            }
                        },
                        enabled = cursor > 0 && prepared != null,
                    ) {
                        Text("Save copy")
                    }
                }
            }
        }
    }
}
