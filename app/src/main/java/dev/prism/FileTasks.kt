package dev.prism

import android.content.*
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract as Docs
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import java.io.*
import java.security.*
import java.util.zip.*
import kotlinx.coroutines.*

fun ContentResolver.children(parent: Uri): List<Item> {
    val uri = Docs.buildChildDocumentsUriUsingTree(parent, Docs.getDocumentId(parent))
    val columns = arrayOf("document_id", "_display_name", "mime_type", "_size", "last_modified")
    return (query(uri, columns, null, null, null) ?: error("Reconnect the folder")).use { c ->
        buildList {
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (reserved(name)) continue
                val mime = c.getString(2)
                add(
                    Item(
                        Docs.buildDocumentUriUsingTree(parent, c.getString(0)).toString(),
                        name,
                        mediaType(name, mime),
                        if (c.isNull(3)) -1L else c.getLong(3),
                        catalogMillis(c.getLong(4)),
                        folder = mime == Docs.Document.MIME_TYPE_DIR,
                        parent = parent.toString(),
                        location =
                            if (parent.authority == EXTERNAL)
                                Docs.buildDocumentUriUsingTree(parent, c.getString(0)).documentKey()
                            else "",
                    )
                )
            }
        }
    }
}

data class FileRights(
    val rename: Boolean = false,
    val delete: Boolean = false,
    val empty: Boolean = false,
    val moveDirectory: Boolean = false,
)

// Only resolve a SAF directory through the platform path provider and an
// independently accessible volume. Never infer a path from another provider.
internal fun Context.removalItem(i: Item): Item {
    if (!i.folder || i.direct || i.id.authority != EXTERNAL || !Docs.isTreeUri(i.id)) return i
    val key = i.id.documentKey()
    return TransferStorage(this).directory(key, emptyList())?.takeIf {
        it.direct && it.name == i.name && it.location == key
    } ?: i
}

fun Context.fileRights(i: Item): FileRights {
    if (i.direct) {
        val file = resolveShared(i.id)
        val writable =
            file.parentFile?.canWrite() == true && file.exists() && file.isDirectory == i.folder
        val safe =
            !i.folder ||
                volumes().any { v ->
                    allowedPath(v.root, file) &&
                        file != v.root &&
                        !file
                            .relativeTo(v.root)
                            .invariantSeparatorsPath
                            .substringBefore('/')
                            .equals("Android", true)
                }
        val empty =
            i.folder &&
                safe &&
                java.nio.file.Files.newDirectoryStream(file.toPath()).use {
                    !it.iterator().hasNext()
                }
        return FileRights(writable && safe, writable && safe, empty, writable && safe && i.folder)
    }
    if (i.id.authority == "media") return FileRights(delete = Build.VERSION.SDK_INT >= 30)
    if (
        i.parent.isEmpty() ||
            checkUriPermission(
                i.id,
                android.os.Process.myPid(),
                android.os.Process.myUid(),
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
    )
        return FileRights()
    val flags =
        contentResolver.query(i.id, arrayOf("flags"), null, null, null)?.use {
            if (it.moveToFirst()) it.getInt(0) else 0
        } ?: 0
    // Never invoke a recursive SAF delete, even if the provider offers it.
    val directDelete =
        i.folder &&
            runCatching { removalItem(i).let { it.direct && fileRights(it).delete } }
                .getOrDefault(false)
    return FileRights(
        flags and Docs.Document.FLAG_SUPPORTS_RENAME != 0,
        directDelete || (!i.folder && flags and Docs.Document.FLAG_SUPPORTS_DELETE != 0),
        moveDirectory = i.folder && flags and Docs.Document.FLAG_SUPPORTS_DELETE != 0,
    )
}

fun externalFileIntent(i: Item, share: Boolean): Intent {
    require(
        !i.folder &&
            i.id.scheme == ContentResolver.SCHEME_CONTENT &&
            !i.id.authority.isNullOrBlank()
    )
    return Intent(if (share) Intent.ACTION_SEND else Intent.ACTION_VIEW).apply {
        if (share) {
            type = i.type
            putExtra(Intent.EXTRA_STREAM, i.id)
        } else setDataAndType(i.id, i.type)
        clipData = ClipData.newRawUri(i.name, i.id)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

fun Library.openShortcut(key: String) {
    val app = getApplication<android.app.Application>()
    val ids = key.split('\n').map { it.toUri() }
    if (ids.first().authority == "dev.prism.shared") openShared(app.resolveShared(ids.first()))
    else {
        var dir = requireNotNull(DocumentFile.fromTreeUri(app, ids.first()))
        val path = mutableListOf(dir)
        for (id in ids.drop(1)) {
            dir =
                dir.listFiles().firstOrNull { it.uri == id && it.isDirectory }
                    ?: error("Folder moved or access expired")
            path.add(dir)
        }
        browse(path)
    }
}

private data class Member(val item: Item, val path: String)

private suspend fun Context.snapshot(root: Item, includeHidden: Boolean = true): List<Member> {
    val result = mutableListOf<Member>()
    val seen = hashSetOf<String>()
    val pending = ArrayDeque<Member>()
    pending.add(Member(root, safeName(root.name)))
    while (pending.isNotEmpty()) {
        currentCoroutineContext().ensureActive()
        val node = pending.removeFirst()
        val item = node.item
        check(seen.add(item.uri)) { "Repeated folder entry. Copy cancelled." }
        result.add(node)
        if (item.folder) {
            val list =
                if (item.direct) directItems(resolveShared(item.id))
                else contentResolver.children(item.id)
            for (child in list) {
                if (!includeHidden && child.name.startsWith(".")) continue
                check(result.size + pending.size < 2000) {
                    "Choose a smaller folder (2,000 entries maximum)"
                }
                val path = node.path + "/" + safeName(child.name)
                archivePath(path)
                pending.add(Member(child, path))
            }
        }
    }
    return result
}

suspend fun Context.exportFolder(
    i: Item,
    target: DocumentFile,
    zip: Boolean,
    report: (Long, Long) -> Unit,
) {
    // Snapshot before creating anything so a destination inside the source
    // cannot be discovered and copied recursively.
    val entries = snapshot(i)
    if (zip) return writeArchive(entries, target, i.name + ".zip", report)
    val cr = contentResolver
    val expected = entries.filterNot { it.item.folder }.map { it.item.bytes }
    val total = if (expected.any { it < 0 }) -1L else expected.sum()
    var bytes = 0L
    val dirs = mutableMapOf("" to target)
    for ((item, path) in entries) {
        currentCoroutineContext().ensureActive()
        val dir = dirs.getValue(path.substringBeforeLast('/', ""))
        if (item.folder) {
            check(dir.findFile(item.name) == null) { "Name already exists" }
            dirs[path] = dir.createDirectory(item.name) ?: error("Cannot create folder")
        } else {
            var copied = 0L
            cr.transfer(item, dir) { n, _ ->
                copied = n
                report(bytes + n, total)
            }
            bytes += copied
        }
    }
}

private suspend fun Context.archiveMembers(
    items: List<Item>,
    includeHidden: Boolean = true,
): List<Member> {
    val entries = ArrayList<Member>()
    val roots = hashSetOf<String>()
    for (item in items) {
        check(roots.add(safeName(item.name).lowercase())) {
            "Duplicate names. Compress separately."
        }
        entries.addAll(snapshot(item, includeHidden))
        check(entries.size <= 2000) { "Choose fewer items (2,000 entries maximum)" }
    }
    return entries
}

suspend fun Context.compressSelection(
    items: List<Item>,
    target: DocumentFile,
    report: (Long, Long) -> Unit,
) {
    writeArchive(archiveMembers(items), target, "Prism selection.zip", report)
}

suspend fun Context.shareArchive(items: List<Item>, report: (Long, Long) -> Unit): Intent {
    val dir = File(cacheDir, "share-zips").apply { mkdirs() }
    dir.listFiles()
        ?.filter { it.lastModified() < System.currentTimeMillis() - 86400000L }
        ?.forEach { it.delete() }
    val entries = archiveMembers(items, includeHidden = false)
    val file = File.createTempFile("Prism-", ".zip", dir)
    try {
        file.outputStream().use { archive(entries, it, { file.inputStream() }, report) }
        val uri = androidx.core.content.FileProvider.getUriForFile(this, "dev.prism.archives", file)
        return externalFileIntent(
            Item(uri.toString(), file.name, "application/zip", file.length(), file.lastModified()),
            true,
        )
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}

private suspend fun Context.archive(
    entries: List<Member>,
    output: OutputStream,
    readBack: () -> InputStream,
    report: (Long, Long) -> Unit,
) {
    val cr = contentResolver
    val expected = entries.filterNot { it.item.folder }.map { it.item.bytes }
    val total = if (expected.any { it < 0 }) -1L else expected.sum()
    var bytes = 0L
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(65536)
    ZipOutputStream(DigestOutputStream(output, hash)).use { stream ->
        for ((item, path) in entries) {
            currentCoroutineContext().ensureActive()
            archivePath(path)
            stream.putNextEntry(ZipEntry(if (item.folder) "$path/" else path))
            if (!item.folder)
                cr.read(item).use { input ->
                    val before = bytes
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        stream.write(buffer, 0, n)
                        bytes += n
                        report(bytes, total)
                    }
                    check(item.bytes < 0 || item.bytes == bytes - before) { "File length changed" }
                }
            stream.closeEntry()
        }
    }
    check(hash.digest().toList() == digest(readBack())) { "ZIP verification failed" }
}

private suspend fun Context.writeArchive(
    entries: List<Member>,
    target: DocumentFile,
    name: String,
    report: (Long, Long) -> Unit,
) {
    val cr = contentResolver
    val out = target.fresh(name, "application/zip")
    try {
        requireNotNull(cr.openOutputStream(out.uri)).use {
            archive(entries, it, { requireNotNull(cr.openInputStream(out.uri)) }, report)
        }
    } catch (e: Exception) {
        out.delete()
        throw e
    }
}

// Direct folders use a same-volume rename. SAF folders use a provider-native
// move, never a recursive copy followed by a blanket directory deletion.
fun Context.moveDirectory(item: Item, target: Uri) {
    require(item.folder && fileRights(item).moveDirectory)
    val resolver = contentResolver
    val id = Docs.getDocumentId(target)
    val name = safeName(item.name)
    if (item.direct) {
        check(target.authority == "com.android.externalstorage.documents" && ':' in id) {
            "Choose a folder on the same drive"
        }
        val source = resolveShared(item.id)
        val volume =
            volumes().firstOrNull {
                allowedPath(it.root, source) &&
                    storageKey(it.id, "") == storageKey(id.substringBefore(':'), "")
            } ?: error("Choose a folder on the same drive")
        val dir = File(volume.root, id.substringAfter(':'))
        moveWithin(volume.root, source, dir)
        rescan(source)
        rescan(File(dir, name))
    } else {
        check(item.id.authority == target.authority) { "Choose a folder in the same provider" }
        check(
            id != Docs.getDocumentId(item.id) && !Docs.isChildDocument(resolver, item.id, target)
        ) {
            "Cannot move a folder into itself"
        }
        check(!resolver.hasChild(target, name)) { "Name already exists" }
        checkNotNull(Docs.moveDocument(resolver, item.id, item.parent.toUri(), target)) {
            "Provider declined the move"
        }
    }
}

fun moveWithin(root: File, source: File, dir: File) {
    require(
        source != root &&
            allowedPath(root, source) &&
            allowedPath(root, dir) &&
            dir.isDirectory &&
            source.isDirectory
    )
    val out = File(dir, safeName(source.name))
    check(allowedPath(root, out) && !dir.toPath().startsWith(source.toPath())) {
        "Invalid destination"
    }
    check(!out.exists()) { "Name already exists" }
    java.nio.file.Files.move(source.toPath(), out.toPath())
}
