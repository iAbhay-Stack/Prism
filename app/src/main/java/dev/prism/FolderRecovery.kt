package dev.prism

import java.io.*
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.*
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

internal data class TreeEntry(
    val path: String,
    val dir: Boolean,
    val size: Long,
    val modified: Long,
)

// Resolve every member without following links. Never use recursive provider delete on a source.
internal fun treeEntries(root: File, checkActive: () -> Unit = {}): List<TreeEntry> {
    check(root.canonicalFile == root.absoluteFile && root.isDirectory) {
        "Folder unavailable or linked."
    }
    val entries = ArrayList<TreeEntry>()
    Files.walkFileTree(
        root.toPath(),
        object : SimpleFileVisitor<Path>() {
            fun add(path: Path, a: BasicFileAttributes) {
                checkActive()
                check(a.isDirectory || a.isRegularFile) {
                    "Unsupported link or special file. Original kept."
                }
                check(!reserved(path.fileName.toString())) {
                    "This folder contains pending or trashed files. Try again after Android finishes."
                }
                val relative = root.toPath().relativize(path).toString()
                entries.add(
                    TreeEntry(
                        relative,
                        a.isDirectory,
                        if (a.isDirectory) 0 else a.size(),
                        a.lastModifiedTime().toMillis(),
                    )
                )
            }

            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                add(dir, attrs)
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                add(file, attrs)
                return FileVisitResult.CONTINUE
            }
        },
    )
    return entries
}

// Use the root itself for the empty relative path. Do not construct
// a platform-dependent child path with a trailing separator.
private fun File.member(relative: String) = if (relative.isEmpty()) this else File(this, relative)

private fun File.attrs() =
    Files.readAttributes(toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)

// A failed restore may be on shared storage. Only unlink nodes this operation
// created and can still identify. Never traverse or delete a stranger's file.
internal class RestoreStage {
    private val created = mutableListOf<Pair<File, Any>>()

    fun record(file: File) {
        file.attrs().fileKey()?.let { created.add(file to it) }
    }

    fun discard() {
        for ((file, key) in created.asReversed()) runCatching {
            if (file.canonicalFile == file.absoluteFile && file.attrs().fileKey() == key)
                Files.delete(file.toPath())
        }
    }
}

internal fun deleteTree(root: File, entries: List<TreeEntry>, checkActive: () -> Unit = {}) {
    for (entry in entries.asReversed()) {
        checkActive()
        val f = root.member(entry.path)
        val attrs = f.attrs()
        check(
            f.canonicalFile == f.absoluteFile &&
                (if (entry.dir) attrs.isDirectory
                else
                    attrs.isRegularFile &&
                        attrs.size() == entry.size &&
                        attrs.lastModifiedTime().toMillis() == entry.modified)
        ) {
            "Contents changed. Check both locations."
        }
        Files.delete(f.toPath())
    }
}

// Copy into a new directory. Verify every byte of both trees before any removal.
// On an interrupted removal the complete published backup remains recoverable.
@android.annotation.SuppressLint(
    "UsableSpace"
) // Only count immediately free bytes. Never request eviction of caches.
internal fun verifiedTree(
    src: File,
    dst: File,
    entries: List<TreeEntry>,
    active: () -> Unit,
    report: (Long, Long) -> Unit,
    stage: RestoreStage? = null,
): String {
    val total = entries.sumOf { it.size }
    val free = requireNotNull(dst.parentFile).usableSpace
    check(free <= 0 || free >= total) { "Insufficient space. Original kept." }
    val buf = ByteArray(256 * 1024)
    var done = 0L
    for (e in entries) {
        active()
        val to = dst.member(e.path)
        val from = src.member(e.path)
        check(from.canonicalFile == from.absoluteFile && to.canonicalFile == to.absoluteFile) {
            "A folder path changed or contains a link. Reconnect the drive and retry."
        }
        if (e.dir) {
            check(to.mkdir()) {
                "Cannot create recovery folder. Check available space and permissions."
            }
            stage?.record(to)
        } else {
            from.inputStream().use { input ->
                FileChannel.open(
                        to.toPath(),
                        StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE,
                    )
                    .use { out ->
                        stage?.record(to)
                        val chunk = ByteBuffer.wrap(buf)
                        while (true) {
                            active()
                            val n = input.read(buf)
                            if (n < 0) break
                            chunk.clear()
                            chunk.limit(n)
                            while (chunk.hasRemaining()) out.write(chunk)
                            done += n
                            report(done, total)
                        }
                        out.force(true)
                    }
            }
        }
    }
    entries.asReversed().forEach { dst.member(it.path).setLastModified(it.modified) }
    val ordered = entries.sortedBy { it.path }
    fun fingerprint(root: File): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        for (e in ordered) {
            active()
            val f = root.member(e.path)
            val attrs = f.attrs()
            check(
                f.canonicalFile == f.absoluteFile &&
                    (if (e.dir) attrs.isDirectory else attrs.isRegularFile)
            ) {
                "Folder verification failed. A path or file type changed. Source kept."
            }
            md.update(("${e.path.length}:${e.path}:${e.dir}:${e.size}:").toByteArray())
            if (!e.dir) {
                check(attrs.size() == e.size) {
                    "File length changed during verification. Source kept. Check available space and retry."
                }
                f.inputStream().use { input ->
                    while (true) {
                        active()
                        val n = input.read(buf)
                        if (n < 0) break
                        md.update(buf, 0, n)
                    }
                }
            }
        }
        return md.digest()
    }
    val proof = fingerprint(dst)
    check(
        proof.contentEquals(fingerprint(src)) &&
            treeEntries(src, active).toSet() == entries.toSet() &&
            treeEntries(dst, active).map { it.path }.toSet() == entries.map { it.path }.toSet()
    ) {
        "Folder changed or verification failed. Original kept."
    }
    return android.util.Base64.encodeToString(proof, android.util.Base64.NO_WRAP)
}
