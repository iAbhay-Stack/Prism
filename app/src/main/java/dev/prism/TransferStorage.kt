package dev.prism

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract as Docs
import androidx.core.net.toUri
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*
import kotlinx.coroutines.*

internal const val EXTERNAL = "com.android.externalstorage.documents"

internal fun validFolderName(name: String): Boolean =
    runCatching { safeName(name) }.isSuccess &&
        name.toByteArray().size <= 240 &&
        !reserved(name) &&
        !name.endsWith('.') &&
        name.none { it in "<>:\"|?*" }

internal fun folderOf(key: String): String {
    val path = key.substringAfter(':')
    return if ('/' in path) key.substringBeforeLast('/') else key.substringBefore(':') + ":"
}

internal fun Uri.documentKey(): String {
    val key =
        if (Docs.isTreeUri(this) && pathSegments.size == 2) Docs.getTreeDocumentId(this)
        else Docs.getDocumentId(this)
    // Only ExternalStorageProvider describes paths. Other providers can
    // use arbitrary opaque IDs, including colons, slashes and percent signs.
    if (authority != EXTERNAL) return "$authority|$key"
    val volume = key.substringBefore(':')
    require(':' in key && volume.isNotBlank())
    val parts = key.substringAfter(':').split('/').filter { it.isNotEmpty() }
    require(parts.none { it == "." || it == ".." })
    return storageKey(volume, parts.joinToString("/"))
}

internal fun treeFolder(tree: Uri): Item {
    val id = Docs.getTreeDocumentId(tree)
    val doc = Docs.buildDocumentUriUsingTree(tree, id)
    return Item(
        doc.toString(),
        id.substringAfterLast('/').substringAfter(':').ifBlank { "Storage" },
        "",
        0,
        0,
        folder = true,
        location = doc.documentKey(),
    )
}

internal fun Item.place() = location.ifEmpty { if (Docs.isTreeUri(id)) id.documentKey() else uri }

internal fun Item.sourceParent() =
    when {
        parent.isNotBlank() -> parent.toUri().documentKey()
        (direct || id.authority == EXTERNAL || id.authority == "media") && ':' in location ->
            folderOf(location)
        else -> ""
    }

internal open class TransferStorage(val ctx: Context, val disks: List<Volume> = ctx.volumes()) {
    protected val cr = ctx.contentResolver

    fun disk(key: String) =
        disks.firstOrNull { storageKey(it.id, "") == key.substringBefore(':') + ":" }

    private fun path(f: File): Volume {
        val volume =
            disks.firstOrNull { allowedPath(it.root, f) }
                ?: error("Storage disconnected or path protected")
        check(!Files.isSymbolicLink(f.toPath())) { "Links cannot be transferred" }
        return volume
    }

    fun file(i: Item): File {
        require(i.direct)
        return File(requireNotNull(i.id.path)).also { path(it) }
    }

    fun keyFor(i: Item): String {
        if (!i.direct) return i.location
        val f = File(requireNotNull(i.id.path))
        val v = disks.firstOrNull { f.toPath().startsWith(it.root.toPath()) } ?: return i.location
        return storageKey(v.id, f.relativeTo(v.root).invariantSeparatorsPath)
    }

    fun local(f: File): Item {
        val v = path(f)
        val attr =
            Files.readAttributes(
                f.toPath(),
                java.nio.file.attribute.BasicFileAttributes::class.java,
                java.nio.file.LinkOption.NOFOLLOW_LINKS,
            )
        check(f.canRead() && (attr.isDirectory || attr.isRegularFile)) {
            "Cannot read ${f.name}. Check storage access."
        }
        return Item(
            f.readerUri().toString(),
            f.name,
            f.mime(),
            if (attr.isRegularFile) attr.size() else 0,
            attr.lastModifiedTime().toMillis(),
            folder = attr.isDirectory,
            location = storageKey(v.id, f.relativeTo(v.root).invariantSeparatorsPath),
        )
    }

    fun directory(key: String, grants: List<Uri>): Item? {
        if (':' !in key || !visibleLocation(key, true)) return null
        disk(key)?.let { v ->
            return local(File(v.root, key.substringAfter(':'))).takeIf { it.folder }
        }
        for (grant in grants) {
            if (grant.authority != EXTERNAL) continue
            val root = treeFolder(grant)
            if (root.location == key) return root
            if (!under(key, root.location)) continue
            val id =
                Docs.getTreeDocumentId(grant).substringBefore(':') + ":" + key.substringAfter(':')
            val doc = Docs.buildDocumentUriUsingTree(grant, id)
            return root.copy(
                uri = doc.toString(),
                name = key.substringAfterLast('/').substringAfter(':'),
                location = key,
            )
        }
        return null
    }

    fun destination(i: Item): Item {
        check(i.folder) { "Choose a destination folder." }
        return when {
            i.direct ->
                local(file(i)).also { check(it.folder) { "Destination folder unavailable." } }
            Docs.isTreeUri(i.id) -> i.copy(location = i.id.documentKey())
            else -> error("Choose a writable folder using the storage picker.")
        }
    }

    fun source(i: Item): Item {
        val resolved =
            when {
                i.direct -> local(File(requireNotNull(i.id.path)))
                i.id.authority == "media" &&
                    disk(i.location) != null &&
                    i.location.substringAfterLast('/').substringAfter(':') == i.name -> {
                    val f =
                        File(requireNotNull(disk(i.location)).root, i.location.substringAfter(':'))
                    val actual = local(f)
                    check(actual.name == i.name && actual.folder == i.folder) {
                        "Source changed. Refresh and retry."
                    }
                    actual
                }
                Docs.isTreeUri(i.id) -> i.copy(location = i.id.documentKey())
                else -> i
            }
        if (resolved.direct || resolved.id.authority == "media") {
            check(visibleLocation(resolved.location, true)) {
                "Android protects this item. Choose a file outside protected, pending or trash folders."
            }
        }
        check(
            i.name == resolved.name &&
                i.folder == resolved.folder &&
                (i.folder || i.bytes < 0 || i.bytes == resolved.bytes)
        ) {
            "Source changed. Refresh and retry."
        }
        if (i.direct && !i.folder && i.modified > 0 && resolved.modified > 0)
            check(resolved.modified == i.modified) {
                "Source was modified. Refresh before transferring."
            }
        return resolved
    }

    // Filter picker rows only. Recursive transfers must still account for every child.
    suspend fun pickerFolders(
        dir: Item,
        hidden: Boolean,
        trail: List<Item> = listOf(dir),
    ): List<Item> {
        if (!destinationVisible(dir, hidden)) return emptyList()
        if (!dir.direct) {
            val prefix = trail.joinToString("/") { it.name }
            return children(dir).filter {
                destinationVisible(it, hidden) && visibleLocation("tree:$prefix/${it.name}", hidden)
            }
        }
        val parent = file(dir)
        val volume = path(parent)
        val job = currentCoroutineContext()
        return (parent.listFiles() ?: error("Folder inaccessible. Reconnect storage."))
            .mapNotNull {
                job.ensureActive()
                it.sharedEntry(volume)?.takeIf { child -> destinationVisible(child, hidden) }
            }
    }

    private fun pickerDocument(uri: Uri): Item {
        val name = cr.query(uri, arrayOf("_display_name"), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        return Item(uri.toString(), safeName(requireNotNull(name)), "", 0, 0,
            folder = true, location = uri.documentKey())
    }

    fun pickerRoot(uri: Uri): Item {
        val root = treeFolder(uri)
        return if (uri.authority == EXTERNAL) root else pickerDocument(root.id)
    }

    fun pickerBookmark(entry: String, hidden: Boolean): Item {
        val trail = entry.lines().map { pickerDocument(it.toUri()) }
        check(trail.all { destinationVisible(it, hidden) })
        check(visibleLocation("tree:" + trail.joinToString("/") { it.name }, hidden))
        return trail.last()
    }

    open suspend fun children(dir: Item): List<Item> {
        require(dir.folder)
        val job = currentCoroutineContext()
        if (dir.direct) {
            val list = file(dir).listFiles() ?: error("Folder inaccessible. Reconnect storage.")
            return list.map {
                job.ensureActive()
                local(it)
            }
        }
        val parent = dir.id
        val uri = Docs.buildChildDocumentsUriUsingTree(parent, Docs.getDocumentId(parent))
        return (cr.query(
                uri,
                arrayOf("document_id", "_display_name", "mime_type", "_size", "last_modified"),
                null,
                null,
                null,
            ) ?: error("Reconnect the folder"))
            .use { c ->
                check(
                    !c.extras.getBoolean(Docs.EXTRA_LOADING) &&
                        c.extras.getString(Docs.EXTRA_ERROR) == null
                ) {
                    "Folder is still loading or unavailable. Retry."
                }
                buildList {
                    while (c.moveToNext()) {
                        job.ensureActive()
                        val id =
                            Docs.buildDocumentUriUsingTree(parent, requireNotNull(c.getString(0)))
                        val name = safeName(requireNotNull(c.getString(1)))
                        val mime = c.getString(2)
                        add(
                            Item(
                                id.toString(),
                                name,
                                mediaType(name, mime),
                                if (c.isNull(3)) -1 else c.getLong(3),
                                c.getLong(4),
                                folder = mime == Docs.Document.MIME_TYPE_DIR,
                                location = id.documentKey(),
                                parent = parent.toString(),
                            )
                        )
                    }
                }
            }
    }

    open fun allowed(dir: Item): Boolean {
        if (dir.direct) return file(dir).let { it.isDirectory && it.canWrite() }
        if (dir.id.authority == EXTERNAL && !visibleLocation(dir.place(), true)) return false
        return cr.query(dir.id, arrayOf("flags"), null, null, null)?.use {
            it.moveToFirst() && it.getInt(0) and Docs.Document.FLAG_DIR_SUPPORTS_CREATE != 0
        } == true &&
            ctx.checkUriPermission(
                dir.id,
                android.os.Process.myPid(),
                android.os.Process.myUid(),
                android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    open fun space(dir: Item): Long? {
        if (dir.direct) {
            val f = file(dir)
            val stats = android.os.StatFs(f.path)
            return if (stats.totalBytes > 0) stats.availableBytes else null
        }
        if (dir.id.authority != EXTERNAL) return null
        return runCatching<Long?> {
                val root = Docs.getDocumentId(dir.id).substringBefore(':')
                cr.query(
                        Docs.buildRootsUri(EXTERNAL),
                        arrayOf("root_id", "available_bytes"),
                        null,
                        null,
                        null,
                    )
                    ?.use { c ->
                        while (c.moveToNext()) if (
                            root.equals(c.getString(0), true) && !c.isNull(1)
                        )
                            return c.getLong(1).takeIf { it >= 0 }
                    }
                null
            }
            .getOrNull()
    }

    fun descendant(src: Item, dest: Item): Boolean {
        if (src.place() == dest.place()) return true
        if (src.direct || src.id.authority == EXTERNAL) {
            return (dest.direct || dest.id.authority == EXTERNAL) &&
                under(dest.place(), src.place())
        }
        return !dest.direct &&
            src.id.authority == dest.id.authority &&
            Docs.isChildDocument(cr, src.id, dest.id)
    }

    suspend fun create(dir: Item, name: String, folder: Boolean, mime: String = ""): Item {
        safeName(name)
        check(!reserved(name)) { "Android reserves this name" }
        if (dir.direct) {
            val child = File(file(dir), name)
            path(child)
            check(if (folder) child.mkdir() else child.createNewFile()) {
                "Cannot create $name. Check space, access and name."
            }
            return local(child)
        }
        val uri =
            Docs.createDocument(
                cr,
                dir.id,
                if (folder) Docs.Document.MIME_TYPE_DIR
                else mime.ifBlank { "application/octet-stream" },
                name,
            ) ?: error("Provider cannot create $name")
        return Item(
            uri.toString(),
            name,
            mime,
            0,
            0,
            folder = folder,
            location = uri.documentKey(),
            parent = dir.uri,
        )
    }

    fun display(i: Item): String =
        if (i.direct) file(i).name
        else
            cr.query(i.id, arrayOf("_display_name"), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: error("Destination disconnected")

    fun checkOutputSpace(out: Item, length: Long) {
        if (out.direct || length < 0 || out.id.authority != EXTERNAL) return
        val bytes =
            runCatching {
                    cr.openFileDescriptor(out.id, "r")?.use {
                        val fs = android.system.Os.fstatvfs(it.fileDescriptor)
                        fs.f_bavail * fs.f_frsize
                    }
                }
                .getOrNull()
        check(bytes == null || bytes >= length) {
            "Insufficient storage. Free space on the destination drive."
        }
    }

    open fun input(i: Item): InputStream = if (i.direct) file(i).inputStream() else cr.read(i)

    open fun output(i: Item): OutputStream =
        if (i.direct) file(i).outputStream()
        else cr.openOutputStream(i.id, "w") ?: error("Destination is read-only")

    open fun remove(i: Item): Boolean =
        when {
            i.direct -> file(i).delete()
            i.id.authority == "media" -> cr.delete(i.id, null, null) == 1
            else -> Docs.deleteDocument(cr, i.id)
        }

    fun stamp(i: Item, time: Long) {
        if (i.direct && time > 0) runCatching { file(i).setLastModified(time) }
    }

    fun sameDisk(src: Item, dir: Item) =
        src.direct &&
            dir.direct &&
            path(File(requireNotNull(src.id.path))).root ==
                path(File(requireNotNull(dir.id.path))).root

    fun relocate(src: Item, dir: Item, name: String, replace: Boolean = false): Item {
        safeName(name)
        if (dir.direct) {
            val out = File(file(dir), name)
            path(out)
            if (replace) Files.move(file(src).toPath(), out.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            else Files.move(file(src).toPath(), out.toPath())
            val volume = path(out)
            return src.copy(
                uri = out.readerUri().toString(),
                name = name,
                location =
                    storageKey(volume.id, out.relativeTo(volume.root).invariantSeparatorsPath),
            )
        }
        require(!replace)
        val uri =
            Docs.renameDocument(cr, src.id, name) ?: error("Provider does not support safe rename")
        return src.copy(uri = uri.toString(), name = name, location = uri.documentKey())
    }

    suspend fun newFolder(parent: Item, name: String): Item {
        require(validFolderName(name)) { "Choose a valid folder name" }
        check(allowed(parent)) { "Folder is read-only. Choose a writable folder." }
        check(children(parent).none { it.name.equals(name, true) }) { "Name already exists" }
        return create(parent, name, true).also {
            check(display(it) == name) {
                "Provider changed the folder name. Review the destination."
            }
        }
    }
}

internal fun under(key: String, parent: String) =
    key == parent || key.startsWith(if (parent.endsWith(':')) parent else "$parent/")

internal fun destinationVisible(item: Item, hidden: Boolean) =
    item.folder && visibleLocation(item.name, hidden) && fileVisible(item, hidden)
