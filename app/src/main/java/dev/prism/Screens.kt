package dev.prism

import android.os.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.net.toUri
import androidx.datastore.preferences.core.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.ImageLoader
import coil.compose.AsyncImage
import kotlinx.coroutines.*

@Composable
fun Heading(label: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) {
    Text(
        label,
        modifier.padding(top = 16.dp, bottom = 10.dp),
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        letterSpacing = (-.4).sp,
    )
}

@Composable
fun FolderMark(modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRoundRect(
            Color(0xff2875e5),
            Offset(.05f * w, .14f * h),
            Size(.42f * w, .27f * h),
            CornerRadius(w * .07f),
        )
        drawRoundRect(
            Color(0xff2875e5),
            Offset(.05f * w, .23f * h),
            Size(.9f * w, .6f * h),
            CornerRadius(w * .08f),
        )
        drawRoundRect(
            Color(0xffd1efff),
            Offset(.1f * w, .29f * h),
            Size(.8f * w, .5f * h),
            CornerRadius(w * .05f),
        )
        drawRoundRect(
            Brush.verticalGradient(listOf(Color(0xffa7e7ff), Color(0xff258cfa))),
            Offset(.04f * w, h * .34f),
            Size(.92f * w, .53f * h),
            CornerRadius(w * .075f),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Tile(
    i: Item,
    loader: ImageLoader,
    list: Boolean,
    files: Boolean,
    selected: Boolean,
    check: (() -> Unit)?,
    favorite: Boolean,
    modifier: Modifier,
    open: () -> Unit,
    menu: () -> Unit,
    overflow: ((Rect) -> Unit)? = null,
    glide: Boolean = false,
) {
    @Composable
    fun thumbnail(mod: Modifier) {
        Box(mod, contentAlignment = Alignment.Center) {
            when {
                i.folder -> FolderMark(Modifier.fillMaxSize(.85f))
                i.visual ->
                    AsyncImage(
                        if (files) {
                            val ctx = LocalContext.current
                            remember(i.uri, i.modified, i.bytes, list) {
                                coil.request.ImageRequest.Builder(ctx)
                                    .data(i.id)
                                    .memoryCacheKey("files:${i.uri}:${i.modified}:${i.bytes}:$list")
                                    .precision(coil.size.Precision.INEXACT)
                                    .allowHardware(true)
                                    .build()
                            }
                        } else remember(i.uri) { i.id },
                        i.name,
                        loader,
                        Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                else ->
                    Text(
                        i.name.substringAfterLast('.', "File").take(6).uppercase(),
                        fontSize = 13.sp,
                        color = palette.primary,
                        fontWeight = FontWeight.Bold,
                    )
            }
            if (i.type.startsWith("video"))
                Icon(
                    Icons.Default.PlayArrow,
                    "Video",
                    Modifier.align(if (check != null) Alignment.TopEnd else Alignment.BottomEnd)
                        .padding(5.dp)
                        .size(20.dp)
                        .background(Color.Black.copy(.48f), CircleShape),
                    tint = Color.White,
                )
            if (favorite)
                Icon(
                    Icons.Default.Favorite,
                    "Favorite",
                    Modifier.align(Alignment.BottomStart)
                        .padding(6.dp)
                        .size(17.dp)
                        .shadow(4.dp, CircleShape),
                    tint = Color.White,
                )
        }
    }
    Box(
        modifier
            .padding(horizontal = if (list) 14.dp else 0.dp)
            .clip(RoundedCornerShape(if (list || files) 17.dp else 0.dp))
            .background(if (list || files) palette.surface else palette.onSurface.copy(.055f))
            .then(
                if (glide)
                    Modifier.clickable(onClick = open).semantics {
                        onLongClick("Select") {
                            menu()
                            true
                        }
                    }
                else
                    Modifier.combinedClickable(
                        onClick = open,
                        onLongClick = menu,
                        onLongClickLabel = "Actions",
                    )
            )
    ) {
        if (list)
            Row(
                Modifier.fillMaxWidth().padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (check != null) Box(Modifier.size(48.dp)) { PhotoCheck(i, selected, check) }
                thumbnail(
                    Modifier.size(54.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.primary.copy(.07f))
                )
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(
                        i.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        remember(
                            i.folder,
                            i.modified,
                            i.bytes,
                            androidx.compose.ui.platform.LocalConfiguration.current.locales,
                        ) {
                            if (i.folder) "Folder"
                            else
                                (if (i.modified > 0)
                                    java.time.Instant.ofEpochMilli(i.modified)
                                        .atZone(java.time.ZoneId.systemDefault())
                                        .toLocalDate()
                                        .toString() + "  ·  "
                                else "") + sizeLabel(i.bytes)
                        },
                        fontSize = 13.sp,
                        maxLines = if (files) 1 else Int.MAX_VALUE,
                        overflow = if (files) TextOverflow.Ellipsis else TextOverflow.Clip,
                        color = palette.onSurfaceVariant,
                    )
                }
                CardBadge(i.location)
                if (overflow != null) OverflowButton(i, overflow)
                else
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        null,
                        tint = palette.onSurfaceVariant,
                    )
            }
        else
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                thumbnail(Modifier.fillMaxWidth().aspectRatio(1f))
                if (files)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            i.name,
                            Modifier.weight(1f).padding(start = 8.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 13.sp,
                        )
                        CardBadge(i.location)
                        if (overflow != null) OverflowButton(i, overflow)
                    }
            }
        if (check != null && !list) {
            if (files)
                Box(Modifier.align(Alignment.TopEnd).size(48.dp)) { PhotoCheck(i, selected, check) }
            else PhotoCheck(i, selected, check)
        } else if (selected && check == null)
            Box(Modifier.matchParentSize().background(palette.primary.copy(.26f))) {
                Icon(
                    Icons.Default.CheckCircle,
                    "Selected",
                    Modifier.align(Alignment.TopStart)
                        .padding(6.dp)
                        .background(palette.primary, CircleShape),
                    Color.White,
                )
            }
    }
}

private val archiveTypes = setOf("zip", "7z", "rar", "tar", "gz", "xz", "bz2", "tgz", "zst")

private val documentTypes =
    setOf("pdf", "txt", "doc", "docx", "ppt", "pptx", "xls", "xlsx", "csv", "md", "rtf", "odt")

fun fileCategory(i: Item, category: String, favorite: Boolean) =
    when (category) {
        "Recent" -> !i.folder
        "Favorites" -> favorite
        "Images" -> i.image
        "Videos" -> i.type.startsWith("video")
        "Audio" -> i.type.startsWith("audio")
        "Downloads" ->
            i.location.substringAfter(':').substringBeforeLast('/', "").split('/').any {
                it.equals("Download", true) || it.equals("Downloads", true)
            }
        "Documents" -> i.name.substringAfterLast('.').lowercase() in documentTypes
        "Archives" -> i.name.substringAfterLast('.').lowercase() in archiveTypes
        "Apps" -> i.name.endsWith(".apk", true)
        else -> true
    }

@Composable
fun Breadcrumbs(parts: List<String>, go: (Int) -> Unit, up: () -> Unit) {
    val state = rememberLazyListState()
    LaunchedEffect(parts) { state.scrollToItem(parts.size) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Tool("Parent folder", Icons.AutoMirrored.Filled.KeyboardArrowLeft, action = up)
        LazyRow(state = state, verticalAlignment = Alignment.CenterVertically) {
            items(parts.size + 1) { index ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (index == 0) "Locations" else parts[index - 1],
                        Modifier.clickable { go(index) }.padding(vertical = 12.dp),
                        color = if (index == parts.size) palette.onSurface else palette.primary,
                    )
                    if (index < parts.size) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                }
            }
        }
    }
}

@Composable
fun Meter(free: Long, total: Long) {
    val usage = capacity(free, total)
    if (usage == null) {
        Text("Capacity unavailable")
        return
    }
    LinearProgressIndicator(
        progress = { usage.fraction },
        modifier = Modifier.fillMaxWidth().height(7.dp).clip(CircleShape),
        trackColor = palette.primary.copy(.13f),
        drawStopIndicator = {},
    )
    Text(
        sizeLabel(usage.used) +
            " used of " +
            sizeLabel(usage.total) +
            "  ·  " +
            sizeLabel(usage.available) +
            " available",
        Modifier.padding(top = 6.dp),
        color = palette.onSurfaceVariant,
        fontSize = 13.sp,
    )
}

// Match the mount, never a child folder name. Android exposes no general
// SD/USB transport flag, so leave unrecognized removable drives unchanged.
private val sdLabel = Regex("""(?i)(?<![a-z])(?:micro[ -]?)?sd(?:hc|xc)?(?:[ -]?card)?(?![a-z])""")

private fun Library.storageFolder(volumes: List<Volume>): Boolean {
    val root = path.firstOrNull()?.uri ?: return false
    val title =
        when {
            root.scheme == "file" -> volumes.firstOrNull { it.root.path == root.path }?.title
            root.authority == EXTERNAL -> treeVolumeTitle
            else -> null
        } ?: return false
    return title == "Internal storage" ||
        (sdLabel.containsMatchIn(title) &&
            !title.contains("USB", true) &&
            !title.contains("OTG", true))
}

@Composable
fun FilesHeader(
    vm: Library,
    manager: Boolean,
    category: String,
    choose: (String) -> Unit,
    authorize: () -> Unit,
    pick: () -> Unit,
    openCategory: (String) -> Unit,
    bin: () -> Unit,
    shortcut: (FileAnchor) -> Unit,
    order: FileOrder,
) {
    val roots by vm.roots.collectAsStateWithLifecycle()
    val saved by vm.saved.collectAsStateWithLifecycle()
    val crumbs by vm.crumbs.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    if (crumbs.isEmpty()) {
        Categories(openCategory)
        Heading("Locations")
        if (manager)
            roots.forEach { volume ->
                Pane(
                    Modifier.padding(bottom = 12.dp).fillMaxWidth().clickable {
                        vm.runIO { vm.openShared(volume.root) }
                    },
                    scene = null,
                    round = 22,
                ) {
                    Column(Modifier.padding(18.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FolderMark(Modifier.size(50.dp))
                            Text(
                                volume.title,
                                Modifier.padding(10.dp).weight(1f),
                                fontWeight = FontWeight.SemiBold,
                            )
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                        }
                        Spacer(Modifier.height(12.dp))
                        Meter(volume.free, volume.total)
                    }
                }
            }
        else if (Build.VERSION.SDK_INT >= 30) {
            Pane(
                Modifier.fillMaxWidth().padding(bottom = 8.dp).clickable(onClick = authorize),
                scene = null,
                round = 22,
            ) {
                Row(
                    Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    FolderMark(Modifier.size(52.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Shared storage", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Browse folders and drives",
                            fontSize = 13.sp,
                            color = palette.onSurfaceVariant,
                        )
                    }
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        "Browse shared storage",
                        tint = palette.primary,
                    )
                }
            }
        }
        ActionRow("Open folder", Icons.Default.AddCircle, click = pick)
        ActionRow("Recycle Bin", Icons.Default.Delete, click = bin)
        val prefs by ctx.settings.data.collectAsStateWithLifecycle(emptyPreferences())
        val bookmarks = prefs[stringSetPreferencesKey("folders")].orEmpty()
        val links =
            (bookmarks
                    .filter { manager || it.toUri().authority != "dev.prism.shared" }
                    .map { id ->
                        val uri = id.substringAfterLast('\n').toUri()
                        id to
                            Item(
                                uri.toString(),
                                uri.lastPathSegment?.substringAfterLast('/') ?: "Folder",
                                "Folder",
                                -1,
                                0,
                                folder = true,
                            )
                    } +
                    saved.map { (name, uri) ->
                        uri.toString() to Item(uri.toString(), name, "Folder", -1, 0, folder = true)
                    })
                .filter { fileVisible(it.second, prefs[intPreferencesKey("Hidden")] == 1) }
                .distinctBy { it.first }
                .sortedWith { a, b -> order.compare(a.second, b.second) }
        if (links.isNotEmpty()) {
            Heading("Saved folders")
            links.forEach { (id, item) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        ActionRow(item.name, Icons.Default.Star) {
                            vm.runIO { vm.openShortcut(id) }
                        }
                    }
                    OverflowButton(item) { shortcut(FileAnchor(item, it, id)) }
                }
            }
        }
        Text(
            "Android protects app-private folders, including Android/data and Android/obb.",
            Modifier.padding(14.dp),
            fontSize = 13.sp,
            color = palette.onSurfaceVariant,
        )
    } else if (vm.storageFolder(roots)) {
        Heading("Contents")
    } else {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(
                listOf(
                    "All",
                    "Recent",
                    "Favorites",
                    "Documents",
                    "Images",
                    "Videos",
                    "Audio",
                    "Apps",
                    "Archives",
                )
            ) { label ->
                Row(
                    Modifier.clip(RoundedCornerShape(18.dp))
                        .background(if (label == category) palette.primary else palette.surface)
                        .clickable { choose(label) }
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Text(
                        label,
                        color = if (label == category) palette.onPrimary else palette.onSurface,
                        fontSize = 14.sp,
                    )
                }
            }
        }
        Heading(if (category == "All") "Contents" else category)
    }
}

@Composable
fun Cleaner(
    vm: Library,
    rows: List<Item>,
    copies: List<Item>?,
    media: List<Item>,
    files: List<Item>,
) {
    val ctx = LocalContext.current
    val revision by vm.revision.collectAsStateWithLifecycle()
    val disk by
        produceState<Pair<Long, Long>?>(null, revision) {
            value =
                withContext(Dispatchers.IO) {
                    runCatching {
                            StatFs(Environment.getDataDirectory().path).run {
                                availableBytes to totalBytes
                            }
                        }
                        .getOrNull()
                }
        }
    Heading("Device storage")
    Pane(Modifier.fillMaxWidth(), scene = null) {
        Column(Modifier.padding(18.dp)) {
            disk?.let { Meter(it.first, it.second) }
            Spacer(Modifier.height(10.dp))
            ActionRow(
                if (copies != null) "Show large and old"
                else if (files.isEmpty()) "Scan library for copies"
                else "Scan current folder for copies",
                Icons.Default.Search,
            ) {
                if (copies != null) vm.copies.value = null
                else
                    vm.runIO {
                        vm.copies.value = runInterruptible {
                            duplicates(if (files.isEmpty()) media else files) {
                                ctx.contentResolver.read(it)
                            }
                        }
                    }
            }
        }
    }
    Heading(
        if (copies == null) "Review large and old items"
        else remember(rows) { "Verified copies · " + sizeLabel(totalBytes(rows)) }
    )
    if (copies == null)
        Text(
            "${sizeLabel(LARGE_FILE)} or larger, or screenshots older than 90 days",
            Modifier.padding(bottom = 12.dp),
            color = palette.onSurfaceVariant,
            fontSize = 14.sp,
        )
}

@Composable
fun SettingsPage(
    scroll: ScrollState,
    get: (String) -> Int,
    set: (String, Int) -> Unit,
    clear: () -> Unit,
    cache: () -> Unit,
) {
    val ctx = LocalContext.current
    var managing by remember { mutableStateOf(false) }
    if (managing)
        androidx.compose.ui.window.Dialog(
            { managing = false },
            properties =
                androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Setup(palette.background.luminance() < .5f, true) { managing = false }
        }
    Column(
        Modifier.verticalScroll(scroll)
            .padding(horizontal = 18.dp)
            .padding(
                top = headerSpace(),
                bottom = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding() + 24.dp,
            )
    ) {
        mapOf(
                "Theme" to listOf("System", "Light", "Dark"),
                "Glass" to listOf("Auto", "High", "Lightweight", "Balanced"),
                "Motion" to listOf("Standard", "Reduced"),
                "Haptics" to listOf("On", "Off"),
                "Columns" to listOf("3", "4", "5", "2"),
                "Files" to listOf("List", "Grid"),
                "Vault lock" to listOf("30 seconds", "15 seconds", "5 seconds"),
            )
            .forEach { (k, v) ->
                Heading(k)
                Choices(
                    if (k == "Columns") v.sorted()
                    else if (k == "Glass") listOf("Auto", "High", "Balanced", "Lightweight") else v,
                    v[get(k)],
                ) {
                    set(k, v.indexOf(it))
                }
                if (k == "Files") {
                    val show = get("Hidden") == 1
                    Pane(Modifier.fillMaxWidth().padding(top = 8.dp), scene = null) {
                        Row(
                            Modifier.fillMaxWidth()
                                .toggleable(show, role = Role.Switch) {
                                    set("Hidden", if (it) 1 else 0)
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Show hidden files", fontWeight = FontWeight.Medium)
                                Text(
                                    "Display hidden files and folders",
                                    color = palette.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            Switch(checked = show, onCheckedChange = null)
                        }
                    }
                }
            }
        Heading("Privacy")
        Pane(scene = null) {
            Column {
                ActionRow("Manage permissions", Icons.Default.Lock) { managing = true }
                ActionRow("Clear search history", Icons.Default.Search, click = clear)
                ActionRow("Clear thumbnail cache", Icons.Default.Delete, click = cache)
            }
        }
        Row(
            Modifier.padding(start = 16.dp, top = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.foundation.Image(
                androidx.compose.ui.res.painterResource(R.mipmap.bloom_layer),
                null,
                Modifier.size(54.dp)
                    .background(
                        androidx.compose.ui.graphics.Color(0xff08152f),
                        androidx.compose.foundation.shape.CircleShape,
                    ),
            )
            Text(
                "About Prism",
                Modifier.padding(start = 14.dp),
                style = MaterialTheme.typography.titleLarge,
            )
        }
        Text(
            "Prism ${BuildConfig.VERSION_NAME} · Photos. Files. Intelligence.\nOffline processing. Notes stay in app storage. Providers and external apps may use their own networks.\n\nDeveloped by Abhay Singh Rajawat\nGitHub: iAbhay-Stack\nEmail: abhay18rajawat@gmail.com\n\n100% offline · No tracking · No ads",
            Modifier.padding(16.dp),
            fontSize = 13.sp,
            color = palette.onSurfaceVariant,
        )
    }
}

@Composable
fun OperationProgress(vm: Library, modifier: Modifier) {
    val update by vm.progress.collectAsStateWithLifecycle()
    Column(modifier) {
        val transfer = update
        if (transfer != null) Text(transfer.label(), fontSize = 13.sp)
        if (transfer != null && transfer.total > 0 && transfer.bytes < transfer.total)
            LinearProgressIndicator(
                progress = { (transfer.bytes.toDouble() / transfer.total).toFloat() },
                modifier = Modifier.fillMaxWidth(),
            )
        else LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
fun Categories(open: (String) -> Unit) {
    Heading("Categories")
    val labels = listOf("Images", "Videos", "Downloads", "Audio", "Documents", "Archives")
    val colors = listOf(0xff13876b, 0xff8051c7, 0xff0b6fda, 0xffd63d63, 0xff2272ce, 0xffb76b14)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.chunked(3).forEach { group ->
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                group.forEach { label ->
                    val index = labels.indexOf(label)
                    val ink =
                        if (palette.background.luminance() < .5f)
                            lerp(Color(colors[index]), Color.White, .32f)
                        else Color(colors[index])
                    Pane(
                        Modifier.weight(1f).fillMaxHeight().clickable { open(label) },
                        scene = null,
                        round = 19,
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Canvas(Modifier.size(26.dp)) {
                                val w = size.width / 24f
                                val stroke =
                                    androidx.compose.ui.graphics.drawscope.Stroke(
                                        width = 1.9f * w,
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round,
                                    )
                                fun shape(vararg points: Int) {
                                    val path =
                                        Path().apply {
                                            moveTo(points[0] * w, points[1] * w)
                                            for (n in 2 until points.size step 2) lineTo(
                                                points[n] * w,
                                                points[n + 1] * w,
                                            )
                                        }
                                    drawPath(path, ink, style = stroke)
                                }
                                if (index == 0 || index == 1 || index == 5)
                                    drawRoundRect(
                                        ink,
                                        Offset(w * 2, w * 3),
                                        Size(w * 20, w * 18),
                                        CornerRadius(4 * w),
                                        style = stroke,
                                    )
                                when (index) {
                                    0 -> {
                                        drawCircle(ink, w * 2, Offset(8 * w, 9 * w))
                                        shape(3, 18, 9, 13, 12, 16, 17, 10, 22, 16)
                                    }
                                    1 ->
                                        drawPath(
                                            Path().apply {
                                                moveTo(10 * w, 8 * w)
                                                lineTo(16 * w, 12 * w)
                                                lineTo(10 * w, 16 * w)
                                                close()
                                            },
                                            ink,
                                        )
                                    2 -> {
                                        shape(12, 3, 12, 16)
                                        shape(6, 10, 12, 16, 18, 10)
                                        shape(3, 16, 3, 21, 21, 21, 21, 16)
                                    }
                                    3 -> {
                                        shape(8, 18, 8, 6, 20, 3, 20, 15)
                                        drawCircle(ink, w * 3.5f, Offset(5.5f * w, 18 * w))
                                        drawCircle(ink, 3.5f * w, Offset(17.5f * w, 15 * w))
                                    }
                                    4 -> {
                                        shape(5, 2, 14, 2, 20, 8, 20, 22, 5, 22, 5, 2)
                                        shape(14, 2, 14, 8, 20, 8)
                                        shape(9, 12, 16, 12)
                                        shape(9, 16, 14, 16)
                                    }
                                    else -> {
                                        shape(2, 9, 22, 9)
                                        shape(10, 13, 14, 13)
                                    }
                                }
                            }
                            Text(
                                label,
                                Modifier.padding(top = 6.dp),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun FolderTabs(tabs: List<SourceTab>, selected: String, pick: (String) -> Unit) {
    if (tabs.isEmpty()) return
    val state = rememberLazyListState()
    LaunchedEffect(selected) { if (selected.isEmpty()) state.scrollToItem(0) }
    LazyRow(
        state = state,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        contentPadding = PaddingValues(horizontal = 6.dp),
    ) {
        items(count = tabs.size + 1, key = { if (it == 0) "" else tabs[it - 1].key }) { index ->
            val entry = if (index == 0) SourceTab("", "All") else tabs[index - 1]
            val active = selected == entry.key
            Box(
                Modifier.heightIn(min = 48.dp).clip(CircleShape).selectable(
                    active,
                    role = Role.Tab,
                ) {
                    pick(entry.key)
                },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    entry.title,
                    Modifier.clip(CircleShape)
                        .background(
                            if (active) palette.primary else palette.surface.copy(alpha = .88f)
                        )
                        .padding(horizontal = 15.dp, vertical = 9.dp),
                    color = if (active) palette.onPrimary else palette.onSurface,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                )
            }
        }
    }
}

@Composable
fun CategoryNotice(
    count: Int,
    pages: List<CatalogPage>,
    authorized: Boolean,
    searching: Boolean,
    refresh: () -> Unit,
    access: () -> Unit,
) {
    val loading = pages.any { it.loading }
    val failed = pages.any { it.failed }
    val status = categoryStatus(count, loading, failed, authorized)
    if (loading && count == 0) {
        val scanned = pages.sumOf { it.items.size }
        Text(
            if (scanned > 0) "Checking storage · $scanned files found"
            else "Checking accessible locations…",
            Modifier.padding(vertical = 6.dp),
            fontSize = 13.sp,
            color = palette.onSurfaceVariant,
        )
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    if (status == CategoryStatus.Permission || (!authorized && count == 0 && !loading)) {
        Text(
            "Allow access or choose a folder to browse these files.",
            Modifier.padding(vertical = 8.dp),
        )
        ActionRow("Manage access", Icons.Default.Lock, click = access)
    } else if (failed && !loading) {
        Text(
            "Some locations could not be read. Check access or reconnect the drive.",
            Modifier.padding(vertical = 8.dp),
        )
        ActionRow("Retry", Icons.Default.Refresh, click = refresh)
    } else if (status == CategoryStatus.Empty) {
        Text(
            if (searching) "No files match this search"
            else "No matching files in accessible locations",
            Modifier.padding(vertical = 14.dp),
        )
    }
}
