package dev.prism

import android.content.Intent
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.ImageLoader
import kotlinx.coroutines.*

private fun grantedContent(input: Intent): android.net.Uri? {
    val uri = input.data ?: return null
    if (
        input.action != Intent.ACTION_VIEW ||
            uri.scheme != "content" ||
            uri.authority.isNullOrBlank() ||
            uri.authority!!.substringAfterLast('@').startsWith("dev.prism") ||
            input.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0
    )
        return null
    return uri
}

internal fun viewType(input: Intent, reported: String?): String? {
    grantedContent(input) ?: return null
    val type =
        (reported?.takeUnless { it == "application/octet-stream" } ?: input.type)?.lowercase()
            ?: return null
    return type.takeIf {
        it == "application/pdf" ||
            it.substringBefore('/') in setOf("image", "video", "audio") &&
                it.substringAfter('/', "").matches(Regex("[a-z0-9.+_-]+"))
    }
}

// Separate from the library activity. This viewer has no editing, sharing,
// import, deletion, vault access or persistent URI-grant path.
class OpenActivity : FragmentActivity() {
    private var incoming by mutableStateOf<Intent?>(null, neverEqualPolicy())

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incoming = intent
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        enableEdgeToEdge()
        incoming = intent
        setContent {
            val request = incoming ?: return@setContent
            val vm: Library = viewModel()
            val loader = remember {
                ImageLoader.Builder(applicationContext).diskCache(null).build()
            }
            DisposableEffect(loader) { onDispose { loader.shutdown() } }
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
                    key(request) {
                        var item by remember { mutableStateOf<Item?>(null) }
                        var failed by remember { mutableStateOf(false) }
                        val message by vm.message.collectAsState()
                        LaunchedEffect(request) {
                            vm.message.value = ""
                            item =
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                            val uri = requireNotNull(grantedContent(request))
                                            check(
                                                checkUriPermission(
                                                    uri,
                                                    android.os.Process.myPid(),
                                                    android.os.Process.myUid(),
                                                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                                                ) ==
                                                    android.content.pm.PackageManager
                                                        .PERMISSION_GRANTED
                                            )
                                            val type =
                                                requireNotNull(
                                                    viewType(request, contentResolver.getType(uri))
                                                )
                                            val name =
                                                runCatching {
                                                        contentResolver
                                                            .query(
                                                                uri,
                                                                arrayOf(
                                                                    OpenableColumns.DISPLAY_NAME
                                                                ),
                                                                null,
                                                                null,
                                                                null,
                                                            )
                                                            ?.use {
                                                                if (it.moveToFirst())
                                                                    it.getString(0)
                                                                        ?.take(128)
                                                                        ?.filterNot(
                                                                            Char::isISOControl
                                                                        )
                                                                else null
                                                            }
                                                    }
                                                    .getOrNull()
                                            Item(
                                                uri.toString(),
                                                name?.takeIf { it.isNotBlank() } ?: "Shared file",
                                                type,
                                                -1,
                                                0,
                                            )
                                        }
                                        .getOrNull()
                                }
                            failed = item == null
                        }
                        val file = item
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            when {
                                failed || message.isNotBlank() ->
                                    Text(
                                        "Cannot open this file. Check its format and read access.",
                                        Modifier.padding(32.dp),
                                    )
                                file == null -> CircularProgressIndicator()
                                file.image ->
                                    ZoomPhoto(
                                        file,
                                        true,
                                        loader,
                                        {},
                                        {},
                                        {},
                                        { finish() },
                                        {},
                                        onFailure = { failed = true },
                                    )
                                file.movie -> {
                                    var visible by remember { mutableStateOf(true) }
                                    var speed by remember { mutableStateOf(false) }
                                    val playback = remember {
                                        PlaybackRequest().apply { this.request(file, false) }
                                    }
                                    Player(
                                        file,
                                        visible,
                                        speed,
                                        { visible = it },
                                        { speed = true },
                                        { speed = false },
                                        speed,
                                        { finish() },
                                        vm,
                                        playback,
                                    )
                                }
                                else -> PdfReader(file, vm, { finish() }, readOnly = true)
                            }
                            if (file == null || file.movie || file.image || message.isNotBlank())
                                TextButton(
                                    { finish() },
                                    Modifier.align(Alignment.TopStart).safeDrawingPadding(),
                                ) {
                                    Text("Close", color = Color.White)
                                }
                        }
                    }
                }
            }
        }
    }
}
