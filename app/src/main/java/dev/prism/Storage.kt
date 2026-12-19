package dev.prism

import android.Manifest.permission.*
import android.content.*
import android.content.pm.PackageManager
import android.database.MatrixCursor
import android.net.Uri
import android.os.*
import android.os.storage.StorageManager
import android.provider.*
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import java.io.File

enum class LibraryAccess {
    Full,
    Limited,
    None,
}

fun accessFor(images: Boolean, videos: Boolean, selected: Boolean) =
    when {
        images && videos -> LibraryAccess.Full
        images || videos || selected -> LibraryAccess.Limited
        else -> LibraryAccess.None
    }

fun Context.mediaAccess(): LibraryAccess {
    fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    return if (Build.VERSION.SDK_INT >= 33)
        accessFor(
            has(READ_MEDIA_IMAGES),
            has(READ_MEDIA_VIDEO),
            Build.VERSION.SDK_INT >= 34 && has(READ_MEDIA_VISUAL_USER_SELECTED),
        )
    else if (has(READ_EXTERNAL_STORAGE)) LibraryAccess.Full else LibraryAccess.None
}

fun libraryPermissions() =
    when {
        Build.VERSION.SDK_INT >= 34 ->
            arrayOf(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO, READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 -> arrayOf(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO)
        else -> arrayOf(READ_EXTERNAL_STORAGE)
    }

fun allFiles() =
    Build.VERSION.SDK_INT >= 30 &&
        runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)

fun Context.requestAllFiles(): Boolean {
    if (Build.VERSION.SDK_INT < 30) return false
    return listOf(
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.fromParts("package", packageName, null),
            ),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        )
        .any { runCatching { startActivity(it) }.isSuccess }
}

data class Volume(
    val title: String,
    val root: File,
    val free: Long,
    val total: Long,
    val id: String = root.name,
)

fun Context.volumes(): List<Volume> {
    if (Build.VERSION.SDK_INT < 30 || !allFiles()) return emptyList()
    return getSystemService(StorageManager::class.java).storageVolumes.mapNotNull { disk ->
        // A removable drive may detach between enumeration and reading capacity.
        runCatching {
                disk.directory
                    ?.canonicalFile
                    ?.takeIf { it.isDirectory && it.canRead() }
                    ?.let {
                        val stats = StatFs(it.path)
                        Volume(
                            if (disk.isPrimary) "Internal storage" else disk.getDescription(this),
                            it,
                            stats.availableBytes,
                            stats.totalBytes,
                            disk.mediaStoreVolumeName ?: disk.uuid ?: it.name,
                        )
                    }
            }
            .getOrNull()
    }
}

fun allowedPath(root: File, candidate: File): Boolean {
    val path = candidate.absoluteFile.toPath()
    val base = root.toPath()
    if (!path.startsWith(base) || candidate.canonicalFile != candidate.absoluteFile) return false
    val start = base.nameCount
    if (path.nameCount < start + 2 || !path.getName(start).toString().equals("android", true))
        return true
    return when (path.getName(start + 1).toString().lowercase()) {
        "data",
        "obb",
        "sandbox" -> false
        else -> true
    }
}

private const val authority = "dev.prism.shared"
val Item.direct
    get() = uri.startsWith("content://$authority/") || id.authority == authority

fun File.readerUri(): Uri =
    Uri.Builder().scheme("content").authority(authority).path(absolutePath).build()

fun Context.resolveShared(uri: Uri): File {
    require(uri.authority == authority && uri.scheme == "content")
    val f = File(requireNotNull(uri.path))
    check(volumes().any { allowedPath(it.root, f) }) {
        "Storage access changed or folder is protected"
    }
    return f
}

internal fun File.mime() = mediaType(name, null)

// Providers and OEM MIME maps can return null or a generic binary type for common formats.
internal fun mediaType(name: String, reported: String?): String {
    if (!reported.isNullOrBlank() && reported != "application/octet-stream") return reported
    val extension = name.substringAfterLast('.', "").lowercase()
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        ?: when (extension) {
            "jpg",
            "jpeg" -> "image/jpeg"
            "png",
            "gif",
            "webp",
            "heic",
            "heif",
            "avif",
            "bmp" -> "image/$extension"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "flac",
            "aac",
            "ogg",
            "wav",
            "opus" -> "audio/$extension"
            "mp4",
            "m4v" -> "video/mp4"
            "mov" -> "video/quicktime"
            "mkv" -> "video/x-matroska"
            "3gp",
            "webm",
            "avi" -> "video/$extension"
            "pdf" -> "application/pdf"
            "txt" -> "text/plain"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }
}

// Only explicit read grants for individual files leave the process. Revalidate on every open.
class SharedReader : ContentProvider() {
    override fun onCreate() = true

    private fun file(uri: Uri) =
        requireNotNull(context).resolveShared(uri).also { require(it.isFile) }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        require(mode == "r")
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri) = file(uri).mime()

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        args: Array<out String>?,
        sort: String?,
    ): MatrixCursor {
        val f = file(uri)
        val cols =
            projection?.toList() ?: listOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols.toTypedArray()).apply {
            addRow(
                cols.map {
                    when (it) {
                        OpenableColumns.DISPLAY_NAME -> f.name
                        OpenableColumns.SIZE -> f.length()
                        else -> null
                    }
                }
            )
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        args: Array<out String>?,
    ) = 0
}

// One metadata read per entry for both browsing and the supplemental volume
// index. Keep the root and link checks independent of the cached UI metadata.
internal fun File.sharedEntry(volume: Volume): Item? {
    if (reserved(name) || name.startsWith(".prism-restore-", true)) return null
    val attrs =
        try {
            if (!allowedPath(volume.root, this) || !canRead()) return null
            java.nio.file.Files.readAttributes(
                toPath(),
                java.nio.file.attribute.BasicFileAttributes::class.java,
                java.nio.file.LinkOption.NOFOLLOW_LINKS,
            )
        } catch (_: java.io.IOException) {
            return null
        } catch (_: SecurityException) {
            return null
        }
    if (!attrs.isDirectory && !attrs.isRegularFile) return null
    return Item(
        readerUri().toString(),
        name,
        mime(),
        if (attrs.isDirectory) 0 else attrs.size(),
        attrs.lastModifiedTime().toMillis(),
        folder = attrs.isDirectory,
        location = storageKey(volume.id, relativeTo(volume.root).invariantSeparatorsPath),
    )
}

fun Context.directItems(dir: File): List<Item> {
    val drive =
        volumes().firstOrNull { allowedPath(it.root, dir) }
            ?: error("Reauthorize shared storage or open a folder")
    return (dir.listFiles() ?: error("Folder unavailable or protected")).mapNotNull {
        it.sharedEntry(drive)
    }
}

fun Context.removeItem(i: Item) {
    if (i.direct) {
        val f = resolveShared(i.id)
        check(f.isFile && f.delete()) { "Cannot delete this file" }
    } else check(DocumentsContract.deleteDocument(contentResolver, i.id))
}

fun Context.renameItem(i: Item, name: String) {
    safeName(name)
    if (i.direct) {
        val f = resolveShared(i.id)
        val target = File(f.parentFile, name)
        check(!target.exists() && !reserved(name)) { "Name already exists or is reserved" }
        resolveShared(target.readerUri())
        java.nio.file.Files.move(f.toPath(), target.toPath())
        rescan(f)
        rescan(target)
    } else {
        check(!contentResolver.hasChild(i.parent.toUri(), name)) { "Name already exists" }
        requireNotNull(DocumentsContract.renameDocument(contentResolver, i.id, name))
    }
}

fun Library.openShared(file: File) {
    val app = getApplication<android.app.Application>()
    val root = app.volumes().first { allowedPath(it.root, file) }.root
    val chain =
        generateSequence(file) { if (it == root) null else it.parentFile }.toList().asReversed()
    browse(chain.map(DocumentFile::fromFile))
}

fun ContentResolver.hasChild(parent: Uri, name: String): Boolean {
    val children =
        DocumentsContract.buildChildDocumentsUriUsingTree(
            parent,
            DocumentsContract.getDocumentId(parent),
        )
    val c =
        query(children, arrayOf("_display_name"), null, null, null)
            ?: error("Reconnect the original folder")
    c.use { while (it.moveToNext()) if (it.getString(0).equals(name, true)) return true }
    return false
}
