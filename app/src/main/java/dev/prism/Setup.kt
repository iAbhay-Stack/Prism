package dev.prism

import android.Manifest.permission.*
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.core.net.toUri
import androidx.datastore.preferences.core.*
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.*

internal val setupDone = booleanPreferencesKey("setup.completed")

// Runtime SDK is an explicit parameter so permission policies can be tested on one host.
@android.annotation.SuppressLint("InlinedApi")
internal fun audioPermission(api: Int) = if (api >= 33) READ_MEDIA_AUDIO else READ_EXTERNAL_STORAGE

@android.annotation.SuppressLint("InlinedApi")
internal fun missingMedia(api: Int, granted: (String) -> Boolean): List<String> {
    if (api < 33) return listOf(READ_EXTERNAL_STORAGE).filterNot(granted)
    val missing = listOf(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO).filterNot(granted)
    if (api >= 34 && granted(READ_MEDIA_VISUAL_USER_SELECTED)) return emptyList()
    return if (api >= 34 && missing.isNotEmpty()) missing + READ_MEDIA_VISUAL_USER_SELECTED
    else missing
}

@Composable
internal fun Setup(dark: Boolean, manage: Boolean = false, finish: () -> Unit) {
    val ctx = LocalActivity.current!!
    val api = Build.VERSION.SDK_INT
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var drive by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var asked by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var continuing by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        revision++
        onPauseOrDispose {}
    }
    fun granted(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    val media = remember(revision) { ctx.mediaAccess() }
    val audio = remember(revision) { granted(audioPermission(api)) }
    val manager = remember(revision) { allFiles() }
    LaunchedEffect(revision) {
        drive =
            withContext(Dispatchers.IO) {
                ctx.contentResolver.persistedUriPermissions.any {
                    it.isReadPermission && android.provider.DocumentsContract.isTreeUri(it.uri)
                }
            }
    }
    val ask =
        rememberLauncherForActivityResult(RequestMultiplePermissions()) {
            revision++
            if (continuing) {
                continuing = false
                finish()
            } else if (it.values.none { ok -> ok })
                status = "Access unchanged. You can adjust it in Android settings."
        }
    val pick =
        rememberLauncherForActivityResult(OpenDocumentTree()) { uri ->
            if (uri != null)
                scope.launch {
                    val saved =
                        withContext(Dispatchers.IO) {
                            val cr = ctx.contentResolver
                            runCatching {
                                    cr.takePersistableUriPermission(
                                        uri,
                                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                                    )
                                }
                                .recoverCatching {
                                    cr.takePersistableUriPermission(
                                        uri,
                                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                                    )
                                }
                            cr.persistedUriPermissions.firstOrNull {
                                it.uri == uri && it.isReadPermission
                            }
                        }
                    revision++
                    status =
                        when {
                            saved == null -> "The provider did not grant persistent access."
                            saved.isWritePermission -> "Folder connected."
                            else -> "Read-only folder connected."
                        }
                }
        }
    fun settings() {
        ctx.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:dev.prism".toUri())
        )
    }
    fun request(list: List<String>) {
        val next = list.distinct().filterNot { granted(it) || it in asked }
        if (next.isEmpty()) {
            if (continuing) {
                continuing = false
                finish()
            } else settings()
        } else {
            asked = asked + next
            ask.launch(next.toTypedArray())
        }
    }
    BackHandler { finish() }
    val blue = Color(0xff196aea)
    val bg = if (dark) Color(0xff071329) else Color(0xfff1f6ff)
    val ink = if (dark) Color.White else Color(0xff102039)
    val green = if (dark) Color(0xff66e0ae) else Color(0xff087347)
    Surface(Modifier.fillMaxSize(), color = bg, contentColor = ink) {
        Column(
            Modifier.safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier.widthIn(max = 510.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Image(painterResource(R.mipmap.bloom_layer), null, Modifier.size(100.dp))
                Text(
                    if (manage) "Manage permissions" else "Welcome to Prism",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text("Your photos. Your files. Your privacy.", color = ink.copy(.8f))
                HorizontalDivider(Modifier.padding(vertical = 10.dp), color = ink.copy(.15f))
                Text(
                    "Set up your experience",
                    Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                val labels =
                    listOf("Photos and videos", "Music and audio", "File access", "SD card access")
                val hints =
                    listOf(
                        "Browse and manage your memories.",
                        "Access and play your audio files.",
                        "Manage, move, copy and organize files.",
                        "Manage files on external storage when available.",
                    )
                val enabled = listOf(media == LibraryAccess.Full, audio, manager, drive)
                for (n in labels.indices) {
                    val tint =
                        listOf(
                            Color(0xff639cff),
                            Color(0xffb385ff),
                            Color(0xffffb04d),
                            Color(0xff36c79f),
                        )[n]
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable {
                                when (n) {
                                    0 -> request(missingMedia(api, ::granted))
                                    1 -> request(listOf(audioPermission(api)))
                                    2 ->
                                        if (api < 30) pick.launch(null)
                                        else if (!ctx.requestAllFiles()) settings()
                                    else -> pick.launch(null)
                                }
                            }
                            .padding(vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            listOf(
                                Icons.Default.Favorite,
                                Icons.Default.PlayArrow,
                                Icons.Default.AddCircle,
                                Icons.Default.Star,
                            )[n],
                            null,
                            Modifier.size(46.dp)
                                .background(tint.copy(.17f), RoundedCornerShape(15.dp))
                                .padding(11.dp),
                            tint = tint,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(labels[n], fontWeight = FontWeight.SemiBold)
                            Text(
                                hints[n],
                                style = MaterialTheme.typography.bodyMedium,
                                color = ink.copy(.76f),
                            )
                            if (n == 0 && media == LibraryAccess.Limited)
                                Text("Limited access", color = green)
                        }
                        if (enabled[n]) Icon(Icons.Default.Check, "Granted", tint = green)
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            null,
                            tint = ink.copy(.65f),
                        )
                    }
                }
                if (status.isNotBlank()) Text(status)
                Button(
                    {
                        if (manage) finish()
                        else {
                            continuing = true
                            request(missingMedia(api, ::granted) + audioPermission(api))
                        }
                    },
                    Modifier.fillMaxWidth().heightIn(min = 54.dp),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = blue,
                            contentColor = Color.White,
                        ),
                    shape = RoundedCornerShape(18.dp),
                ) {
                    Text(if (manage) "Done" else "Continue setup", fontWeight = FontWeight.Bold)
                }
                if (!manage) TextButton(finish) { Text("Set up later", color = ink) }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Canvas(Modifier.size(19.dp)) {
                        val w = size.width
                        drawPath(
                            Path().apply {
                                moveTo(w * .5f, 0f)
                                lineTo(w * .93f, w * .18f)
                                quadraticTo(w * .96f, w * .78f, w * .5f, w)
                                quadraticTo(w * .04f, w * .78f, w * .07f, w * .18f)
                                close()
                            },
                            green,
                        )
                        drawLine(
                            bg,
                            androidx.compose.ui.geometry.Offset(.3f * w, .45f * w),
                            androidx.compose.ui.geometry.Offset(.45f * w, .6f * w),
                            w * .08f,
                        )
                        drawLine(
                            bg,
                            androidx.compose.ui.geometry.Offset(.45f * w, .6f * w),
                            androidx.compose.ui.geometry.Offset(.72f * w, .3f * w),
                            w * .08f,
                        )
                    }
                    Text(
                        "100% offline · No tracking · No ads",
                        color = green,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}
