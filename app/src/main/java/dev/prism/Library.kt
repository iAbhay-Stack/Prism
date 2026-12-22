package dev.prism

import android.app.Application
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.datastore.preferences.preferencesDataStore
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.*
import androidx.room.*
import java.io.*
import java.util.zip.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

val Context.settings by preferencesDataStore("preferences")

@Entity
data class Memo(
    @PrimaryKey val uri: String,
    val favorite: Boolean = false,
    val note: String = "",
    // Preserve the original Room schema and legacy data across upgrades.
    val text: String = "",
    val album: String = "",
)

@Dao
interface Notes {
    @Query("SELECT * FROM Memo") fun observe(): Flow<List<Memo>>

    @Upsert suspend fun save(m: Memo)

    @Query("UPDATE OR IGNORE Memo SET uri=:next WHERE uri=:previous")
    suspend fun changeKey(previous: String, next: String)

    @Transaction suspend fun relocate(m: Memo, next: String) = changeKey(m.uri, next)

    @Transaction
    suspend fun relocateBatch(changes: List<Pair<String, String>>) {
        for ((old, next) in changes) changeKey(old, next)
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun addMissing(rows: List<Memo>)

    @Query("UPDATE Memo SET favorite=1 WHERE uri IN (:keys)")
    suspend fun favorite(keys: List<String>)

    @Query("UPDATE Memo SET album=:name WHERE uri IN (:keys)")
    suspend fun assign(keys: List<String>, name: String)

    @Transaction
    suspend fun updateSelection(keys: List<String>, album: String?) {
        // Stay below the SQLite bind limit and never replace existing memo data.
        for (batch in keys.chunked(500)) {
            addMissing(batch.map { Memo(it) })
            if (album == null) favorite(batch) else assign(batch, album)
        }
    }
}

@Database(entities = [Memo::class], version = 1, exportSchema = false)
abstract class Store : RoomDatabase() {
    abstract fun notes(): Notes
}

val Item.id
    get() = uri.toUri()

fun ContentResolver.read(i: Item) = requireNotNull(openInputStream(i.id))

fun ContentResolver.media(checkActive: () -> Unit = {}, first: (List<Item>) -> Unit): List<Item> =
    buildList {
            for (base in
                listOf(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                )) {
                try {
                    query(
                            base,
                            arrayOf(
                                "_id",
                                "_display_name",
                                "mime_type",
                                "_size",
                                "date_modified",
                                "bucket_display_name",
                                "datetaken",
                                "volume_name",
                                "relative_path",
                                "date_added",
                            ),
                            "is_pending=0" + (if (android.os.Build.VERSION.SDK_INT >= 30) " AND is_trashed=0" else ""),
                            null,
                            "date_modified DESC",
                        )
                        ?.use { c ->
                            while (c.moveToNext()) {
                                if (size % 128 == 0) checkActive()
                                if (size == 160) first(toList())
                                val name = c.getString(1).orEmpty()
                                val volume = c.getString(7).orEmpty()
                                val location = mediaLocation(volume, c.getString(8), name)
                                add(
                                    Item(
                                        ContentUris.withAppendedId(base, c.getLong(0)).toString(),
                                        name,
                                        mediaType(name, c.getString(2)).takeIf {
                                            it.startsWith("image/") || it.startsWith("video/")
                                        } ?: if (base == MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
                                            "image/*" else "video/*",
                                        if (c.isNull(3)) -1L else c.getLong(3),
                                        c.getLong(6).takeIf { it > 0 } ?: catalogMillis(c.getLong(4), seconds = true),
                                        c.getString(5).orEmpty(),
                                        modified = catalogMillis(c.getLong(4), seconds = true),
                                        added = catalogMillis(c.getLong(9), seconds = true),
                                        location = location,
                                        mediaVolume = if (location.isEmpty()) volume else "",
                                    )
                                )
                            }
                        }
                } catch (_: SecurityException) {
                    /* Partial image/video grants are independent. */
                }
            }
        }
        .sortedByDescending { it.time }

class Library(app: Application) : AndroidViewModel(app) {
    internal var readingWrite: Job? = null
    private val resolver = app.contentResolver
    private val db = Room.databaseBuilder(app, Store::class.java, "library").build()
    val notes = db.notes()
    val memos =
        notes
            .observe()
            .map { rows -> rows.associateBy { it.uri } }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val photos = MutableStateFlow<List<Item>>(emptyList())
    val files = MutableStateFlow<List<Item>>(emptyList())
    val copies = MutableStateFlow<List<Item>?>(null)
    val progress = MutableStateFlow<TransferProgress?>(null)
    private var lastProgress = 0L

    fun reportProgress(bytes: Long, total: Long) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (progress.value == null || now - lastProgress >= 150 || bytes == total) {
            lastProgress = now
            progress.value = TransferProgress(bytes, total)
        }
    }

    // One application-scoped directory for discovery, import and disposal.
    val recoveryStore by lazy { app.localBin }
    val folderRevision = MutableStateFlow(0)
    val revision = MutableStateFlow(0)
    internal var awaitingBin: Plan? = null
    internal val lastTrash = MutableStateFlow<List<Recovery>>(emptyList())
    val permanentRequest = MutableStateFlow<List<Item>>(emptyList())
    val trashRequest = MutableStateFlow<List<Item>>(emptyList())
    val busy = MutableStateFlow(false)
    val message = MutableStateFlow("")
    @Volatile var path = listOf<DocumentFile>()
    @Volatile
    internal var treeVolumeTitle: String? = null
        private set

    val crumbs = MutableStateFlow<List<String>>(emptyList())
    val roots = MutableStateFlow<List<Volume>>(emptyList())
    val cards = MutableStateFlow<Set<String>>(emptySet())
    val access = MutableStateFlow(app.mediaAccess())

    private fun canReadAudio() =
        getApplication<Application>()
            .checkSelfPermission(audioPermission(android.os.Build.VERSION.SDK_INT)) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    val audioGranted = MutableStateFlow(canReadAudio())
    val manager = MutableStateFlow(allFiles())
    val loading = MutableStateFlow(true)
    val saved = MutableStateFlow<List<Pair<String, android.net.Uri>>>(emptyList())

    internal val information = FolderCache()
    internal val actions = AlbumActions(this)

    internal suspend fun awaitPhotos() {
        refresh?.join()
    }

    fun resume() {
        val app = getApplication<Application>()
        val next = app.mediaAccess()
        if (access.value != next || next == LibraryAccess.Limited) photos.value = emptyList()
        access.value = next
        manager.value = allFiles()
        audioGranted.value = canReadAudio()
        if (!manager.value && path.firstOrNull()?.uri?.scheme == "file") browse(emptyList())
        viewModelScope.launch(Dispatchers.IO) {
            roots.value = runCatching { app.volumes() }.getOrDefault(emptyList())
            cards.value = runCatching { app.cardVolumes() }.getOrDefault(emptySet())
            saved.value =
                runCatching { resolver.persistedUriPermissions }
                    .getOrDefault(emptyList())
                    .filter {
                        it.isReadPermission && android.provider.DocumentsContract.isTreeUri(it.uri)
                    }
                    .map { it.uri.lastPathSegment.orEmpty().substringAfterLast('/') to it.uri }
        }
        sync()
    }

    fun enter(i: Item) {
        runIO {
            if (i.direct) openShared(getApplication<Application>().resolveShared(i.id))
            else {
                val child =
                    requireNotNull(DocumentFile.fromTreeUri(getApplication<Application>(), i.id))
                val resolved =
                    if (child.uri == i.id) child
                    else requireNotNull(path.last().listFiles().find { it.uri == i.id })
                browse(path + resolved)
            }
        }
    }

    private var job: Job? = null

    fun cancel() = job?.cancel() ?: Unit

    fun runIO(block: suspend () -> Unit) {
        if (busy.value) {
            message.value = "Another operation is in progress"
            return
        }
        busy.value = true
        job =
            viewModelScope.launch {
                try {
                    withContext(Dispatchers.IO) { block() }
                } catch (e: CancellationException) {
                    message.value = "Cancelled. Check destination for partial files."
                } catch (e: Exception) {
                    message.value = e.localizedMessage ?: "Storage unavailable"
                } finally {
                    progress.value = null
                    busy.value = false
                }
            }
    }

    private var refresh: Job? = null

    fun sync() {
        revision.update { it + 1 }
        refresh?.cancel()
        loading.value = true
        copies.value = null
        refresh =
            viewModelScope.launch {
                try {
                    val active = currentCoroutineContext()
                    withContext(Dispatchers.IO) {
                        val results =
                            resolver.media({ active.ensureActive() }) {
                                if (active.isActive && photos.value.isEmpty()) photos.value = it
                            }
                        active.ensureActive()
                        photos.value = results
                    }
                } catch (e: Exception) {
                    if (e !is CancellationException) message.value = "Check media access"
                } finally {
                    if (isActive) loading.value = false
                }
            }
    }

    fun refreshFiles() {
        folderRevision.update { it + 1 }
        browse(path)
    }

    fun browse(next: List<DocumentFile>) {
        val previous = path
        val currentNames = crumbs.value
        val root = next.lastOrNull()
        // Directory navigation is not a MediaStore mutation. Read first so
        // a failed navigation leaves the current directory and header intact.
        val children =
            when {
                root == null -> emptyList()
                root.uri.scheme == "file" ->
                    getApplication<Application>().directItems(File(requireNotNull(root.uri.path)))
                else -> {
                    check(root.canRead()) { "Reconnect this folder" }
                    resolver.children(root.uri)
                }
            }
        val labels =
            next.mapIndexed { n, dir ->
                if (previous.getOrNull(n)?.uri == dir.uri && n < currentNames.size) currentNames[n]
                else dir.name ?: "Storage"
            }
        // Tree grants also work without All Files Access. Resolve their volume
        // once on entry, on the same worker that read the directory.
        val tree = next.firstOrNull()?.uri
        val title =
            when {
                tree?.authority != EXTERNAL -> null
                tree == previous.firstOrNull()?.uri -> treeVolumeTitle
                else ->
                    runCatching {
                            val id = tree.documentKey().substringBefore(':')
                            val app = getApplication<Application>()
                            if (id == "external_primary") "Internal storage"
                            else
                                app.getSystemService(android.os.storage.StorageManager::class.java)
                                    .storageVolumes
                                    .firstOrNull { it.uuid.equals(id, true) }
                                    ?.getDescription(app)
                        }
                        .getOrNull()
            }
        if (path !== previous) return
        treeVolumeTitle = title
        if (next === previous) revision.update { it + 1 }
        copies.value = null
        path = next
        files.value = children
        crumbs.value = labels
    }

    override fun onCleared() {
        db.close()
    }
}

fun DocumentFile.fresh(name: String, type: String): DocumentFile {
    check(findFile(safeName(name)) == null) { "Name already exists" }
    return requireNotNull(createFile(type, name))
}

suspend fun ContentResolver.transfer(
    i: Item,
    target: DocumentFile,
    zip: Boolean = false,
    report: (Long, Long) -> Unit = { _, _ -> },
): DocumentFile {
    val out =
        target.fresh(if (zip) i.name + ".zip" else i.name, if (zip) "application/zip" else i.type)
    val hash = java.security.MessageDigest.getInstance("SHA-256")
    try {
        requireNotNull(openOutputStream(out.uri)).use { stream ->
            val sink = java.security.DigestOutputStream(stream, hash)
            val archive = if (zip) ZipOutputStream(sink) else null
            archive?.putNextEntry(ZipEntry(safeName(i.name)))
            read(i).use { input ->
                val buf = ByteArray(65536)
                var total = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    (archive ?: sink).write(buf, 0, n)
                    total += n
                    report(total, i.bytes)
                }
                check(i.bytes <= 0 || total == i.bytes)
            }
            archive?.close()
        }
        check(hash.digest().toList() == digest(requireNotNull(openInputStream(out.uri)))) {
            "Verification failed"
        }
        return out
    } catch (e: Exception) {
        out.delete()
        throw e
    }
}

suspend fun ContentResolver.unpack(
    i: Item,
    target: DocumentFile,
    report: (Long, Long) -> Unit = { _, _ -> },
) {
    val name = safeName(i.name + " extracted")
    check(target.findFile(name) == null)
    val root = requireNotNull(target.createDirectory(name))
    var budget = 1024L * 1024 * 1024
    var count = 0
    ZipInputStream(read(i).buffered()).use { input ->
        while (true) {
            val entry = input.nextEntry ?: break
            check(++count <= 2000)
            val path = archivePath(entry.name)
            var dir = root
            for (part in path.dropLast(if (entry.isDirectory) 0 else 1)) {
                dir = dir.findFile(part) ?: requireNotNull(dir.createDirectory(part))
                check(dir.isDirectory)
            }
            if (entry.isDirectory) {
                check(input.read() == -1)
                continue
            }
            val out = dir.fresh(path.last(), "application/octet-stream")
            requireNotNull(openOutputStream(out.uri)).use { stream ->
                val buf = ByteArray(65536)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    budget -= n
                    check(budget >= 0)
                    stream.write(buf, 0, n)
                    report(1_073_741_824L - budget, -1L)
                }
            }
        }
        check(count > 0) { "Empty or invalid ZIP" }
    }
}
