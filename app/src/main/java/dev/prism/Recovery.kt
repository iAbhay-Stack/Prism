package dev.prism

import android.content.*
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.net.toUri
import java.io.*
import java.nio.file.Files
import java.security.*
import java.util.Properties
import java.util.UUID
import kotlinx.coroutines.*

data class Recovery(
    val key: String,
    val item: Item,
    val deleted: Long,
    val expires: Long = 0,
    val checksum: String = "",
    val fileCount: Int = -1,
) {
    val system
        get() = key.startsWith("content://media/")
}

private suspend fun InputStream.copyChecked(
    out: OutputStream,
    total: Long,
    report: (Long, Long) -> Unit,
): String {
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(65536)
    var size = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = read(buffer)
        if (n < 0) break
        out.write(buffer, 0, n)
        hash.update(buffer, 0, n)
        size += n
        report(size, total)
    }
    check(total < 0 || total == size) { "File size changed. Check the original." }
    return android.util.Base64.encodeToString(hash.digest(), android.util.Base64.NO_WRAP)
}

private suspend fun InputStream.fingerprint() = use {
    it.copyChecked(
        object : OutputStream() {
            override fun write(b: Int) {}

            override fun write(b: ByteArray, off: Int, len: Int) {}
        },
        -1,
    ) { _, _ ->
    }
}

class LocalBin(
    root: File,
    private val privateFallback: Boolean = false,
    private val folderBin: (File) -> File = { error("Reconnect the drive") },
) {
    // The OS can alias the app data parent (e.g. /data/user/0 and /data/data).
    // Resolve just this trusted parent once, never a user-controlled tree member.
    private val root by lazy {
        File(requireNotNull(root.absoluteFile.parentFile).canonicalFile, root.name).also {
            check(it.canonicalFile == it && !Files.isSymbolicLink(it.toPath())) {
                "Private recovery folder unavailable. Check app storage."
            }
        }
    }

    private fun directory(key: String) = File(root, UUID.fromString(key).toString())

    private fun payload(rec: Recovery) = File(directory(rec.key), "data")

    fun previewUri(rec: Recovery): Uri =
        if (rec.system) rec.key.toUri() else Uri.fromFile(payload(rec))

    fun list(): List<Recovery> =
        root.listFiles().orEmpty().mapNotNull { folder ->
            val meta = File(folder, "record")
            if (!meta.isFile) return@mapNotNull null
            val props = Properties()
            meta.inputStream().use { props.load(it) }
            fun field(name: String) = requireNotNull(props.getProperty(name))
            val item =
                Item(
                    field("uri"),
                    safeName(field("name")),
                    field("mime"),
                    field("size").toLong(),
                    field("modified").toLong(),
                    location = field("location"),
                    parent = field("parent"),
                    folder = props.getProperty("folder").toBoolean(),
                )
            Recovery(
                folder.name,
                item,
                field("deleted").toLong(),
                checksum = field("digest"),
                fileCount = props.getProperty("files")?.toIntOrNull() ?: -1,
            )
        }

    suspend fun store(
        i: Item,
        open: () -> InputStream,
        report: (Long, Long) -> Unit = { _, _ -> },
        remove: () -> Unit,
    ): Recovery {
        safeName(i.name)
        require(!i.folder)
        val dir = directory(UUID.randomUUID().toString())
        check(dir.mkdirs()) { "Private storage is unavailable" }
        val data = File(dir, "data")
        var published = false
        try {
            val hash =
                FileOutputStream(data).use { out ->
                    val result = open().use { it.copyChecked(out, i.bytes, report) }
                    out.fd.sync()
                    result
                }
            check(data.inputStream().fingerprint() == hash) { "Backup verification failed" }
            check(open().fingerprint() == hash) { "Source changed. Original kept." }
            currentCoroutineContext().ensureActive()
            // A crash from here on may leave two copies. Never discard the verified one.
            val record = publishRecord(dir, i.copy(bytes = data.length()), hash)
            published = true
            remove()
            return record
        } finally {
            if (!published) dir.deleteRecursively()
        }
    }

    private fun publishRecord(dir: File, i: Item, hash: String, count: Int = -1): Recovery {
        val now = System.currentTimeMillis()
        val props =
            Properties().apply {
                setProperty("files", count.toString())
                setProperty("folder", i.folder.toString())
                setProperty("name", i.name)
                setProperty("uri", i.uri)
                setProperty("location", i.location)
                setProperty("parent", i.parent)
                setProperty("mime", i.type)
                setProperty("size", i.bytes.toString())
                setProperty("modified", i.time.toString())
                setProperty("deleted", now.toString())
                setProperty("digest", hash)
            }
        val temp = File(dir, "record.part")
        FileOutputStream(temp).use {
            props.store(it, null)
            it.fd.sync()
        }

        check(temp.renameTo(File(dir, "record"))) {
            "Cannot save the recovery record. Check private storage space."
        }
        return Recovery(dir.name, i, now, checksum = hash, fileCount = count)
    }

    // Legacy and atomic records have an empty digest. Verified private
    // copies have a tree digest and live beside their private metadata.
    private fun folderData(rec: Recovery): File {
        check(rec.item.folder && rec.item.direct) {
            "This folder record has no direct storage path."
        }
        if (rec.checksum.isNotEmpty()) return payload(rec)
        val source = File(requireNotNull(rec.item.id.path))
        return File(folderBin(source), directory(rec.key).name)
    }

    fun storeFolder(
        i: Item,
        source: File,
        active: () -> Unit = {},
        report: (Long, Long) -> Unit = { _, _ -> },
    ): Recovery {
        require(
            i.folder && i.direct && source.name == safeName(i.name) && source.readerUri() == i.id
        ) {
            "Folder identity changed. Refresh Files and try again."
        }
        check(!root.toPath().startsWith(source.canonicalFile.toPath())) {
            "Choose a folder outside Prism recovery storage."
        }
        val entries = treeEntries(source, active)
        val item = i.copy(bytes = entries.sumOf { it.size })
        val count = entries.count { !it.dir }
        val dir = directory(UUID.randomUUID().toString())
        check(dir.mkdirs()) { "Cannot create the recovery record. Check private storage space." }
        var published = false
        try {
            val rec = publishRecord(dir, item, "", count)
            active()
            try {
                val dest = folderData(rec)
                // Refuse ambiguous paths for relocation, but still allow the
                // independently verified private copy on a writable source.
                val parent = requireNotNull(dest.parentFile)
                if (
                    dest.toPath().startsWith(source.toPath()) ||
                        dest.canonicalFile != dest.absoluteFile ||
                        Files.exists(dest.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) ||
                        !(parent.isDirectory || parent.mkdirs()) ||
                        parent.canonicalFile != parent.absoluteFile
                )
                    throw IOException("No safe relocation directory on this drive.")
                Files.move(
                    source.toPath(),
                    dest.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
                published = true
                return rec
            } catch (e: Exception) {
                if (!source.exists()) {
                    published = true
                    throw IOException(
                        "Check the original drive and Recycle Bin before retrying.",
                        e,
                    )
                }
                if (!privateFallback || e is IllegalStateException) throw e
            }
            check(File(dir, "record").delete()) {
                "Cannot prepare a private backup. Check app storage. Original kept."
            }
            val hash = verifiedTree(source, File(dir, "data"), entries, active, report)
            active()
            val backup = publishRecord(dir, item, hash, count)
            published = true
            try {
                deleteTree(source, entries, active)
            } catch (e: Exception) {
                throw IOException(
                    "Backup verified. Some originals may remain. Check both locations.",
                    e,
                )
            }
            return backup
        } finally {
            if (!published) dir.deleteRecursively()
        }
    }

    private fun forget(rec: Recovery) {
        val dir = directory(rec.key)
        File(dir, "record").delete()
        dir.delete()
    }

    fun restoreFolder(
        rec: Recovery,
        source: File,
        active: () -> Unit = {},
        report: (Long, Long) -> Unit = { _, _ -> },
    ) {
        val data = folderData(rec)
        val parent = requireNotNull(source.parentFile)
        check(
            source.readerUri() == rec.item.id &&
                source.canonicalFile == source.absoluteFile &&
                data.canonicalFile == data.absoluteFile &&
                data.isDirectory
        ) {
            "Reconnect the original drive and grant access."
        }
        check(parent.isDirectory || parent.mkdirs()) {
            "Recreate the original parent folder and retry."
        }
        check(!source.exists()) { "Name already exists. Rename the existing folder first." }
        active()
        if (rec.checksum.isEmpty()) {
            try {
                Files.move(data.toPath(), source.toPath())
                forget(rec)
                return
            } catch (e: IOException) {
                if (!data.isDirectory || source.exists()) throw e
            }
        }
        val stage = File(parent, ".prism-restore-" + UUID.randomUUID())
        check(!stage.exists()) { "Restore destination is busy. Retry the restore." }
        val created = RestoreStage()
        try {
            val hash = verifiedTree(data, stage, treeEntries(data, active), active, report, created)
            check(rec.checksum.isEmpty() || hash == rec.checksum) {
                "Backup checksum changed. Stored folder kept."
            }
            active()
            check(!source.exists()) { "Name already exists. Stored folder kept." }
            Files.move(stage.toPath(), source.toPath())
        } catch (e: Exception) {
            created.discard()
            val detail = if (stage.exists()) " Check the destination for ${stage.name}." else ""
            throw IOException("Restore interrupted. Backup kept. ${e.message.orEmpty()}$detail", e)
        }
        purge(rec)
    }

    fun purge(rec: Recovery) {
        check(!rec.system)
        if (rec.item.folder) {
            val data = folderData(rec)
            check(data.isDirectory) { "Reconnect the original drive" }
            // Files.walkFileTree does not follow links. Only traverse our app-owned payload.
            Files.walkFileTree(
                data.toPath(),
                object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
                    override fun visitFile(
                        file: java.nio.file.Path,
                        attrs: java.nio.file.attribute.BasicFileAttributes,
                    ): java.nio.file.FileVisitResult {
                        Files.delete(file)
                        return java.nio.file.FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(
                        dir: java.nio.file.Path,
                        exc: IOException?,
                    ): java.nio.file.FileVisitResult {
                        if (exc != null) throw exc
                        Files.delete(dir)
                        return java.nio.file.FileVisitResult.CONTINUE
                    }
                },
            )
        } else check(payload(rec).delete()) { "Could not delete the stored copy" }
        forget(rec)
    }

    private suspend fun export(rec: Recovery, out: OutputStream, report: (Long, Long) -> Unit) {
        out.use { stream ->
            val hash =
                payload(rec).inputStream().use { it.copyChecked(stream, rec.item.bytes, report) }
            check(hash == rec.checksum) { "Stored copy failed verification" }
            if (stream is FileOutputStream) stream.fd.sync()
        }
    }

    suspend fun restoreFile(rec: Recovery, file: File, report: (Long, Long) -> Unit = { _, _ -> }) {
        check(file.parentFile?.isDirectory == true) {
            "Reconnect the drive or recreate the original folder"
        }
        check(file.name == safeName(rec.item.name) && file.createNewFile()) {
            "Name already exists. Rename the existing file first."
        }
        try {
            export(rec, file.outputStream(), report)
            check(file.inputStream().fingerprint() == rec.checksum) {
                "Restored file failed verification"
            }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
        file.setLastModified(rec.item.time)
        purge(rec)
    }

    suspend fun restoreDocument(
        rec: Recovery,
        cr: ContentResolver,
        report: (Long, Long) -> Unit,
    ): Uri {
        val parent = rec.item.parent.toUri()
        val name = safeName(rec.item.name)
        check(!cr.hasChild(parent, name)) { "Name already exists. Rename the existing file first." }
        val out =
            DocumentsContract.createDocument(cr, parent, rec.item.type, name)
                ?: error("Reconnect the original folder")
        try {
            export(rec, requireNotNull(cr.openOutputStream(out)), report)
            check(requireNotNull(cr.openInputStream(out)).fingerprint() == rec.checksum) {
                "Restored file failed verification"
            }
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(cr, out) }
            throw e
        }
        purge(rec)
        return out
    }
}

val Context.localBin
    get() =
        LocalBin(File(noBackupFilesDir, "recycle"), true) { source ->
            val root =
                volumes().firstOrNull { allowedPath(it.root, source) }?.root
                    ?: error("Reconnect drive")
            check(
                source != root &&
                    !source
                        .relativeTo(root)
                        .invariantSeparatorsPath
                        .substringBefore('/')
                        .equals("Android", true)
            ) {
                "Drive roots and the Android directory cannot be recycled."
            }
            val privateDir =
                getExternalFilesDirs(null).filterNotNull().firstOrNull {
                    it.toPath().startsWith(root.toPath())
                } ?: throw IOException("No private folder on this drive")
            File(privateDir, "recycle-folders")
        }

fun Context.rescan(file: File) {
    MediaScannerConnection.scanFile(this, arrayOf(file.path), null, null)
}

fun Context.systemTarget(i: Item): Uri? {
    if (Build.VERSION.SDK_INT < 30) return null
    if (i.id.authority == "media") return i.id
    if (i.folder) return null
    if (!i.visual && !i.type.startsWith("audio/")) return null
    if (!i.direct) return runCatching { MediaStore.getMediaUri(this, i.id) }.getOrNull()
    val base =
        when {
            i.image -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            i.visual -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
    val path = resolveShared(i.id).path
    return contentResolver.query(base, arrayOf("_id"), "_data=?", arrayOf(path), null)?.use {
        if (it.moveToFirst()) ContentUris.withAppendedId(base, it.getLong(0)) else null
    }
}

private val trashPrefix = Regex("""^\.trashed-\d+-""")
val Context.trashTimes
    get() = getSharedPreferences("trash_dates", Context.MODE_PRIVATE)

fun Context.systemTrash(): List<Recovery> {
    if (Build.VERSION.SDK_INT < 30) return emptyList()
    val times = trashTimes
    val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY) }
    val base = MediaStore.Files.getContentUri("external")
    return buildList {
        contentResolver
            .query(
                base,
                arrayOf(
                    "_id",
                    "_display_name",
                    "mime_type",
                    "_size",
                    "volume_name",
                    "relative_path",
                    "date_expires",
                    "is_trashed",
                    "media_type",
                ),
                args,
                null,
            )
            ?.use { c ->
                while (c.moveToNext()) {
                    if (c.getInt(7) != 1) continue
                    val id = c.getLong(0)
                    val collection =
                        when (c.getInt(8)) {
                            1 -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                            2 -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                            3 -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                            else -> base
                        }
                    val uri = ContentUris.withAppendedId(collection, id).toString()
                    val name = trashPrefix.replaceFirst(c.getString(1).orEmpty(), "")
                    val location =
                        storageKey(c.getString(4).orEmpty(), c.getString(5).orEmpty() + name)
                    if (!visibleLocation(location, true)) continue
                    val i =
                        Item(
                            uri,
                            name,
                            c.getString(2).orEmpty(),
                            if (c.isNull(3)) -1 else c.getLong(3),
                            0,
                            location = location,
                        )
                    add(Recovery(uri, i, times.getLong(id.toString(), 0), c.getLong(6) * 1000))
                }
            }
    }
}

internal fun stillTrashed(reviewed: List<Recovery>, current: List<Recovery>): Boolean {
    val snapshot = current.associateBy(Recovery::key)
    return reviewed.all { it.system && snapshot[it.key] == it }
}

// Absolute expiry is only a secondary clock. Never infer a deletion date from a policy.
val recoveryOrder =
    compareByDescending<Recovery> { it.deleted > 0 }
        .thenByDescending { it.deleted.takeIf { time -> time > 0 } ?: it.expires.coerceAtLeast(0) }
        .thenBy { it.key }
