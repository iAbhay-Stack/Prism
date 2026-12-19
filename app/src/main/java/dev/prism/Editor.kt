package dev.prism

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
fun Editor(item: Item, vm: Library, cancel: () -> Unit) {
    val cr = LocalContext.current.contentResolver
    val history = remember { mutableStateListOf(Edits()) }
    var step by remember { mutableIntStateOf(0) }
    var preview by remember { mutableStateOf<Edits?>(null) }
    var before by remember { mutableStateOf(false) }
    var tool by remember { mutableStateOf("Adjust") }
    var control by remember { mutableStateOf("Light") }
    var base by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var cropping by remember { mutableStateOf(false) }
    val source by
        produceState<Bitmap?>(null, item.uri) {
            try {
                value = withContext(Dispatchers.IO) { cr.decodeEditorImage(item, true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                vm.message.value = "Cannot open image for editing. Check file access."
                cancel()
            }
        }
    val edit = history[step]
    val visual = if (before) Edits() else preview ?: edit
    val busy by vm.busy.collectAsState()
    fun change(next: Edits) {
        preview = null
        before = false
        if (edit == next) return
        while (history.lastIndex > step) history.removeAt(history.lastIndex)
        history.add(next)
        step++
    }
    fun save(bitmap: android.graphics.Bitmap?) {
        vm.runIO {
            if (bitmap != null) cr.saveCopy(bitmap) else cr.edited(item, edit)
            withContext(Dispatchers.Main) {
                cancel()
                vm.sync()
                vm.message.value = "JPEG copy saved"
            }
        }
    }
    BackHandler { cancel() }
    Box(
        Modifier.fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) { detectTapGestures {} }
            .safeDrawingPadding()
    ) {
        val bitmap = source
        if (bitmap == null) {
            LinearProgressIndicator(Modifier.align(Alignment.Center))
            Tool("Cancel", Icons.Default.Close, action = cancel)
            return@Box
        }
        if (cropping) {
            CropPanel(bitmap, edit, { cropping = false }) {
                change(edit.copy(crop = it))
                cropping = false
            }
            return@Box
        }
        val plan = remember(bitmap, visual) { ImagePlan(bitmap, visual) }
        val scene = rememberGraphicsLayer()
        val density = LocalDensity.current
        var top by remember { mutableIntStateOf(0) }
        var bottom by remember { mutableIntStateOf(0) }
        EditorImage(
            plan,
            Modifier.fillMaxSize()
                .recordScene(scene)
                .padding(
                    top = with(density) { top.toDp() },
                    bottom = with(density) { bottom.toDp() },
                ),
        )
        CompositionLocalProvider(LocalScene provides scene) {
            Pane(
                Modifier.align(Alignment.TopCenter).onSizeChanged { top = it.height }.padding(6.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    Tool("Cancel", Icons.Default.Close, action = cancel)
                    IconButton(
                        {
                            before = false
                            step--
                        },
                        enabled = step > 0,
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Undo")
                    }
                    IconButton(
                        {
                            before = false
                            step++
                        },
                        enabled = step < history.lastIndex,
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Redo")
                    }
                    TextButton({ before = !before }) { Text(if (before) "After" else "Before") }
                    Tool("Done · Save copy", Icons.Default.Check, palette.primary) { save(null) }
                }
            }
            Pane(
                Modifier.align(Alignment.BottomCenter)
                    .onSizeChanged { bottom = it.height }
                    .padding(8.dp)
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    when (tool) {
                        "Adjust" -> {
                            Choices(
                                listOf("Light", "Contrast", "Exposure", "Saturation", "Warmth"),
                                control,
                            ) {
                                control = it
                            }
                            val current = preview ?: edit
                            val (value, range) =
                                when (control) {
                                    "Light" -> current.light to -80f..80f
                                    "Contrast" -> current.contrast to .25f..2f
                                    "Exposure" -> current.exposure to -2f..2f
                                    "Saturation" -> current.saturation to 0f..2f
                                    else -> current.warmth to -60f..60f
                                }
                            Slider(
                                value,
                                { v ->
                                    before = false
                                    preview =
                                        when (control) {
                                            "Light" -> edit.copy(light = v)
                                            "Contrast" -> edit.copy(contrast = v)
                                            "Exposure" -> edit.copy(exposure = v)
                                            "Saturation" -> edit.copy(saturation = v)
                                            else -> edit.copy(warmth = v)
                                        }
                                },
                                valueRange = range,
                                onValueChangeFinished = { preview?.let(::change) },
                            )
                        }
                        "Filters" ->
                            Choices(listOf("Original", "Mono", "Vivid", "Sunset"), "") {
                                change(
                                    when (it) {
                                        "Mono" -> edit.copy(saturation = 0f)
                                        "Vivid" -> edit.copy(saturation = 1.4f, contrast = 1.12f)
                                        "Sunset" -> edit.copy(warmth = 24f, saturation = 1.1f)
                                        else -> Edits()
                                    }
                                )
                            }
                        else ->
                            Choices(
                                listOf(
                                    "Crop",
                                    "Rotate right",
                                    "Rotate left",
                                    "Flip",
                                    "Reset",
                                    "Markup",
                                ),
                                "",
                            ) {
                                when (it) {
                                    "Crop" -> {
                                        before = false
                                        cropping = true
                                    }
                                    "Rotate right" -> change(edit.turn(true))
                                    "Rotate left" -> change(edit.turn(false))
                                    "Reset" -> change(Edits())
                                    "Flip" -> change(edit.flip())
                                    else ->
                                        vm.runIO {
                                            val result = cr.renderEdits(item, edit, markup = true)
                                            withContext(Dispatchers.Main) { base = result }
                                        }
                                }
                            }
                    }
                    Choices(listOf("Adjust", "Filters", "Crop & markup"), tool) { tool = it }
                }
            }
        }
        base?.let {
            Markup(it, { base = null }) { out ->
                base = null
                save(out)
            }
        }
    }
}
