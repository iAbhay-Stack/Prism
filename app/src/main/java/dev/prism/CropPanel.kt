package dev.prism

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.core.graphics.withTranslation
import kotlin.math.*

private fun fit(size: Size, plan: ImagePlan): Rect {
    val aspect = plan.region.width.toFloat() / plan.region.height
    val w = min(size.width, size.height * aspect)
    return Rect(size.center - Offset(w, w / aspect) / 2f, Size(w, w / aspect))
}

@Composable
fun EditorImage(
    plan: ImagePlan,
    modifier: Modifier,
    crop: Crop? = null,
    ratio: Float? = null,
    change: (Crop) -> Unit = {},
) {
    val selection by rememberUpdatedState(crop)
    val update by rememberUpdatedState(change)
    val handles =
        if (crop == null) Modifier
        else
            Modifier.pointerInput(plan, ratio) {
                var start = Crop()
                var hx = 0
                var hy = 0
                var delta = Offset.Zero
                var hit = false
                var area = Rect.Zero
                fun edge(distance: Float, near: Float, far: Float): Int {
                    val reach = min(24.dp.toPx(), (far - near) * .35f)
                    return when {
                        abs(distance - near) < reach -> -1
                        abs(distance - far) < reach -> 1
                        else -> 0
                    }
                }
                detectDragGestures(
                    onDragStart = { pos ->
                        area = fit(Size(size.width.toFloat(), size.height.toFloat()), plan)
                        start = selection ?: Crop()
                        val p = pos - area.topLeft
                        val left = start.left * area.width
                        val top = start.top * area.height
                        val right = start.right * area.width
                        val bottom = start.bottom * area.height
                        hit = Rect(left, top, right, bottom).inflate(24.dp.toPx()).contains(p)
                        hx = edge(p.x, left, right)
                        hy = edge(p.y, top, bottom)
                        delta = Offset.Zero
                    },
                    onDragCancel = { if (hit) update(start) },
                ) { event, amount ->
                    if (hit && area.width > 0 && area.height > 0) {
                        event.consume()
                        delta += amount
                        update(
                            start.drag(
                                hx,
                                hy,
                                delta.x / area.width,
                                delta.y / area.height,
                                ratio,
                                44.dp.toPx() / area.width,
                                44.dp.toPx() / area.height,
                            )
                        )
                    }
                }
            }
    Canvas(
        modifier
            .semantics {
                contentDescription = if (crop == null) "Edit preview" else "Crop frame"
                if (crop != null)
                    stateDescription =
                        "${(100*crop.width).roundToInt()}% × ${(100*crop.height).roundToInt()}%"
            }
            .then(handles)
    ) {
        val area = fit(size, plan)
        drawIntoCanvas {
            val canvas = it.nativeCanvas
            canvas.withTranslation(area.left, area.top) {
                canvas.scale(area.width / plan.region.width, area.height / plan.region.height)
                plan.draw(canvas)
            }
        }
        if (crop != null) {
            val box =
                Rect(
                    area.left + area.width * crop.left,
                    area.top + area.height * crop.top,
                    area.left + area.width * crop.right,
                    area.top + area.height * crop.bottom,
                )
            clipRect(box.left, box.top, box.right, box.bottom, ClipOp.Difference) {
                drawRect(Color.Black.copy(.6f))
            }
            drawRect(Color.White, box.topLeft, box.size, style = Stroke(1.dp.toPx()))
            for (n in 1..2) {
                val x = box.left + box.width * n / 3
                val y = box.top + box.height * n / 3
                drawLine(Color.White.copy(.48f), Offset(x, box.top), Offset(x, box.bottom))
                drawLine(Color.White.copy(.48f), Offset(box.left, y), Offset(box.right, y))
            }
            for (x in listOf(box.left, box.center.x, box.right)) for (y in
                listOf(box.top, box.center.y, box.bottom)) if (
                x != box.center.x || y != box.center.y
            ) {
                drawCircle(Color.Black.copy(.5f), 6.dp.toPx(), Offset(x, y))
                drawCircle(Color.White, 5.dp.toPx(), Offset(x, y))
            }
        }
    }
}

@Composable
fun CropPanel(source: Bitmap, edit: Edits, cancel: () -> Unit, apply: (Crop) -> Unit) {
    BackHandler(onBack = cancel)
    var mode by remember { mutableStateOf("Free") }
    var draft by remember { mutableStateOf(edit.crop) }
    val plan = remember(source, edit) { ImagePlan(source, edit.copy(crop = Crop())) }
    val aspect = plan.width.toFloat() / plan.height
    fun ratio(label: String): Float? =
        when (label) {
            "Original" -> 1f
            "Square" -> 1f / aspect
            "4:3" -> 4f / 3 / aspect
            "16:9" -> 16f / 9 / aspect
            else -> null
        }
    Column(
        Modifier.fillMaxSize().background(Color.Black),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Pane(Modifier.padding(6.dp), scene = null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton(cancel) { Text("Cancel") }
                TextButton({
                    draft = Crop()
                    mode = "Free"
                }) {
                    Text("Reset")
                }
                TextButton({ apply(draft) }) { Text("Apply") }
            }
        }
        EditorImage(plan, Modifier.fillMaxWidth().weight(1f).padding(12.dp), draft, ratio(mode)) {
            draft = it
        }
        Pane(Modifier.padding(8.dp), scene = null) {
            Choices(listOf("Free", "Original", "Square", "4:3", "16:9"), mode) { label ->
                mode = label
                ratio(label)?.let { draft = Crop().fit(it) }
            }
        }
    }
}
