package dev.prism

import android.util.AtomicFile
import java.io.*
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class Collision {
    Skip,
    Replace,
    Both,
}

internal data class Clash(val name: String, val replace: Boolean)

internal data class Choice(val mode: Collision, val all: Boolean = false)

internal data class MeterState(
    val file: String = "",
    val stage: String = "Checking storage",
    val source: String = "",
    val destination: String = "",
    val done: Int = 0,
    val count: Int = 0,
    val current: Long = 0,
    val length: Long = -1,
    val bytes: Long = 0,
    val total: Long = -1,
    val rate: Long = 0,
)

internal data class Receipt(val source: Item, val target: Item, val removed: Boolean)

internal class Delivery {
    val files = mutableListOf<Receipt>()
    var skipped = 0
    var folders = 0
    var retained = 0
    val changed
        get() = files.isNotEmpty() || folders > 0

    fun summary(move: Boolean): String =
        buildList {
                if (move) {
                    val n = files.count { it.removed }
                    if (n > 0) add("Moved $n")
                    if (n < files.size)
                        add("Copied ${files.size-n}, originals kept. Check delete access.")
                } else if (files.isNotEmpty()) add("Copied ${files.size}")
                if (folders > 0) add("$folders folders created")
                if (retained > 0) add("$retained original folders kept")
                if (skipped > 0) add("$skipped skipped")
            }
            .joinToString(" · ")
}

// An interrupted provider can return a different URI after rename. Keep recovery
// details privately. Never infer ownership on restart or auto-delete by filename.
internal class TransferLog(dir: File) {
    private val log = AtomicFile(File(dir, "transfer-in-progress"))

    fun pending() = runCatching { log.readFully().decodeToString() }.getOrNull()

    fun mark(text: String) {
        val stream = log.startWrite()
        try {
            stream.write(text.toByteArray())
            log.finishWrite(stream)
        } catch (e: Exception) {
            log.failWrite(stream)
            throw e
        }
    }

    fun clear() = log.delete()
}

internal fun alternate(name: String, used: (String) -> Boolean): String {
    val ext = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
    var n = 2
    while (true) {
        val candidate = name.take(ext) + " ($n)" + name.drop(ext)
        if (!used(candidate)) return candidate
        n++
    }
}

internal class Transfers(
    private val store: TransferStorage,
    private val move: Boolean,
    private val log: TransferLog,
    private val report: (MeterState) -> Unit = {},
    private val resolve: suspend (Clash) -> Choice = { Choice(Collision.Skip) },
) {
    private val lock = Mutex()
    var result = Delivery()
        private set

    // Keep partial receipts available to the picker on cancellation, but never
    // reuse a previous plan, conflict decision, progress counter or reservation.
    suspend fun run(items: List<Item>, dir: Item, create: String? = null): Delivery =
        lock.withLock {
            result = Delivery()
            TransferRun(store, move, log, report, resolve, result).run(items, dir, create)
        }
}

private class TransferRun(
    private val store: TransferStorage,
    private val move: Boolean,
    private val log: TransferLog,
    private val report: (MeterState) -> Unit,
    private val resolve: suspend (Clash) -> Choice,
    private val result: Delivery,
) {
    private var policy: Collision? = null
    private val buffer = ByteArray(256 * 1024)
    private val digest by lazy { MessageDigest.getInstance("SHA-256") }
    private var meter = MeterState()
    private var last = 0L
    private var started = 0L
    private var transferred = 0L
    private var pause = 0L
    private val sources = hashSetOf<String>()
    private val outputs = hashSetOf<String>()
    private val keepFolders = hashSetOf<String>()

    private fun protected(key: String) = key in sources || key in outputs

    private val journalName = ".prism-" + UUID.randomUUID().toString()

    private fun tick(force: Boolean = false, inFlight: Long = 0) {
        val now = System.nanoTime()
        if (!force && now - last < 100_000_000L) return
        last = now
        val elapsed = now - started - pause
        report(
            meter.copy(
                current = meter.current + inFlight,
                bytes = meter.bytes + inFlight,
                rate =
                    if (started > 0 && elapsed > 250_000_000L)
                        (transferred.toDouble() * 1e9 / elapsed).toLong()
                    else 0
            )
        )
    }

    private suspend fun hash(i: Item): ByteArray {
        val md = digest.apply { reset() }
        val job = currentCoroutineContext()
        store.input(i).use { input ->
            while (true) {
                job.ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                md.update(buffer, 0, n)
            }
        }
        return md.digest()
    }

    private suspend fun stream(src: Item, out: Item): ByteArray {
        val md = digest.apply { reset() }
        val job = currentCoroutineContext()
        var written = 0L
        store.input(src).use { input ->
            store.output(out).use { sink ->
                while (true) {
                    job.ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    sink.write(buffer, 0, n)
                    md.update(buffer, 0, n)
                    transferred += n
                    written += n
                    tick(inFlight = written)
                }
                sink.flush()
                if (out.direct && sink is FileOutputStream) sink.fd.sync()
            }
        }
        meter = meter.copy(current = written, bytes = meter.bytes + written)
        check(src.bytes < 0 || src.bytes == written) {
            "Source length changed. Original kept."
        }
        meter = meter.copy(stage = "Verifying")
        tick()
        val bytes = md.digest()
        check(bytes.contentEquals(hash(out))) { "Destination verification failed. Original kept." }
        return bytes
    }

    private data class Node(val item: Item, val original: Item, val parent: Node? = null)

    private suspend fun snapshot(items: List<Item>, target: Item, creating: Boolean): List<Node> {
        check(items.isNotEmpty()) { "Select files first" }
        val plan = ArrayList<Node>()
        val destination = target.place()
        val job = currentCoroutineContext()

        // Register roots first. Only previously seen identities can conflict.
        // Expand in place so each folder is read once, before any writes.
        fun register(node: Node) {
            val item = node.item
            safeName(item.name)
            val key = item.place()
            if (item.id.authority == EXTERNAL) {
                check(visibleLocation(key, true)) {
                    "Android protects this folder. Choose another source."
                }
            }
            if (key in sources) {
                if (node.parent == null) error("The same item was selected twice. Select it once.")
                error("An item is inside another selected folder or was listed twice.")
            }
            if (item.folder && key == destination) {
                if (node.parent == null) error("A folder cannot be transferred into itself.")
                error("The destination is inside the selected folder.")
            }
            sources.add(key)
            plan.add(node)
        }
        for (original in items) {
            job.ensureActive()
            val item = store.source(original)
            check(!reserved(item.name)) { "Android is saving this item or has moved it to trash." }
            register(Node(item, original))
            if (item.folder)
                check(!store.descendant(item, target)) {
                    "The destination is inside the selected folder."
                }
            if (move && !creating)
                check(item.sourceParent() != destination) {
                    "This item is already in the destination folder."
                }
        }
        var index = 0
        while (index < plan.size) {
            job.ensureActive()
            val parent = plan[index++]
            if (!parent.item.folder) continue
            for (child in store.children(parent.item)) {
                job.ensureActive()
                // The browser hides Android trash and pending entries. Never
                // transfer them. The final emptiness check must still see them.
                if (reserved(child.name)) {
                    var ancestor: Node? = parent
                    while (ancestor != null && keepFolders.add(ancestor.item.uri)) {
                        ancestor = ancestor.parent
                    }
                    result.skipped++
                    continue
                }
                register(Node(child, child, parent))
            }
        }
        return plan
    }

    private suspend fun choose(src: Item, names: MutableMap<String, Item>): Pair<String, Item?>? {
        val old = names[src.name.lowercase()] ?: return src.name to null
        val canReplace = !old.folder && !src.folder && !protected(old.place())
        val answer =
            policy?.takeUnless { it == Collision.Replace && !canReplace }
                ?: run {
                    val before = System.nanoTime()
                    val choice = resolve(Clash(src.name, canReplace))
                    pause += System.nanoTime() - before
                    if (choice.all) policy = choice.mode
                    choice.mode
                }
        return when (answer) {
            Collision.Skip -> null
            Collision.Both -> alternate(src.name) { it.lowercase() in names } to null
            Collision.Replace -> {
                check(canReplace) { "Cannot replace a source or a whole folder" }
                old.name to old
            }
        }
    }

    private suspend fun send(
        node: Node,
        dir: Item,
        name: String,
        old: Item?,
        existing: Set<String>,
    ): Item {
        val src = node.item
        if (src.direct) store.source(src)
        val prefix = if (move) "Moving" else "Copying"
        val dest = dir.place()
        meter =
            meter.copy(
                file = src.name,
                stage = prefix,
                current = 0,
                length = src.bytes,
                source = src.sourceParent().ifBlank { src.name },
                destination = dest,
            )
        tick()
        var stage: Item? = null
        var backup: Item? = null
        var committed = false
        val temp =
            if (dir.direct) "$journalName.part" else if (old == null) name else "$journalName-$name"
        val backupName = "$journalName.previous"
        val record =
            "$prefix ${src.name} from ${meter.source} to $dest/$name. Check $temp" +
                if (old != null && !dir.direct) " and $backupName before removing any files."
                else " for an unfinished transfer."
        log.mark(record)
        try {
            if (move && old == null && store.sameDisk(src, dir)) {
                currentCoroutineContext().ensureActive()
                val moved =
                    try {
                        store.relocate(src, dir, name)
                    } catch (e: IOException) {
                        if (!store.file(src).exists()) throw e
                        null
                    }
                if (moved != null) {
                    committed = true
                    result.files.add(Receipt(node.original, moved, true))
                    meter = meter.copy(current = src.bytes, bytes = meter.bytes + src.bytes)
                    return moved
                }
            }
            val available = store.space(dir)
            check(available == null || src.bytes < 0 || src.bytes <= available) {
                "Insufficient destination storage for ${src.name}"
            }
            val out = store.create(dir, temp, false, src.type)
            check(!protected(out.place()) && out.place() !in existing) {
                "Provider returned an existing file. Transfer stopped."
            }
            stage = out
            if (old == null && !dir.direct)
                check(store.display(out) == name) {
                    "Provider changed the filename. Choose another destination."
                }
            store.checkOutputSpace(out, src.bytes)
            val proof = stream(src, out)
            store.stamp(out, src.modified)
            currentCoroutineContext().ensureActive()
            if (old != null) {
                val previous = store.children(dir).singleOrNull { it.place() == old.place() }
                check(
                    previous != null &&
                        previous.name == old.name &&
                        previous.modified == old.modified &&
                        previous.bytes == old.bytes
                ) {
                    "Destination changed. Retry."
                }
            }
            val final =
                when {
                    dir.direct -> store.relocate(out, dir, name, old != null)
                    old == null -> out
                    else -> {
                        check(store.children(dir).none { it.name.equals(backupName, true) }) {
                            "Backup name unavailable"
                        }
                        backup = store.relocate(old, dir, backupName)
                        val placed = store.relocate(out, dir, name)
                        stage = placed
                        check(store.display(placed) == name && proof.contentEquals(hash(placed))) {
                            "Replacement verification failed"
                        }
                        placed
                    }
                }
            committed = true
            // A staging file has a .part extension. Publish the actual media type
            // and the timestamp stored by the destination filesystem.
            val stamp = if (final.direct) store.file(final).lastModified() else src.modified
            val receipt =
                Receipt(
                    node.original,
                    final.copy(
                        type = src.type,
                        bytes = meter.current,
                        modified = stamp,
                        time = node.original.time,
                    ),
                    false,
                )
            result.files.add(receipt)
            backup?.let {
                check(runCatching { store.remove(it) }.getOrDefault(false)) {
                    "New copy verified. Previous file kept as $backupName"
                }
            }
            if (move) {
                meter = meter.copy(stage = "Checking original")
                tick()
                check(proof.contentEquals(hash(final)) && proof.contentEquals(hash(src))) {
                    "Files changed. Original kept."
                }
                currentCoroutineContext().ensureActive()
                val removed = runCatching { store.remove(src) }.getOrDefault(false)
                if (removed) result.files[result.files.lastIndex] = receipt.copy(removed = true)
            }
            return receipt.target
        } finally {
            if (!committed) {
                val cleaned =
                    stage?.let { runCatching { store.remove(it) }.getOrDefault(false) } ?: true
                val restored =
                    backup?.let {
                        runCatching {
                                store.relocate(it, dir, name)
                                true
                            }
                            .getOrDefault(false)
                    } ?: true
                check(cleaned && restored) { "Check destination. $record" }
            }
            log.clear()
        }
    }

    suspend fun run(items: List<Item>, parentDir: Item, create: String?): Delivery {
        val parentFolder = store.destination(parentDir)
        check(store.allowed(parentFolder)) {
            "Destination is read-only or disconnected. Choose a writable folder."
        }
        meter = meter.copy(destination = parentFolder.place())
        tick(true)
        val plan = snapshot(items, parentFolder, create != null)
        currentCoroutineContext().ensureActive()
        val dir =
            if (create == null) parentFolder
            else
                store.newFolder(parentFolder, create).also {
                    check(!protected(it.place())) { "The provider returned a selected folder." }
                }
        val files = plan.filterNot { it.item.folder }
        val total = if (files.any { it.item.bytes < 0 }) -1L else files.sumOf { it.item.bytes }
        meter = meter.copy(total = total, count = files.size)
        val dirs = mutableMapOf<String, Item>()
        val skipped = hashSetOf<String>()
        var previous: Item? = null
        var names = mutableMapOf<String, Item>()
        var existing = setOf<String>()
        started = System.nanoTime()
        for (node in plan) {
            currentCoroutineContext().ensureActive()
            val src = node.item
            val parent = node.parent?.item?.uri
            val dest = if (parent == null) dir else dirs[parent]
            if (dest != null && previous != dest) {
                val entries = store.children(dest)
                names = entries.associateByTo(mutableMapOf()) { it.name.lowercase() }
                existing = entries.mapTo(hashSetOf()) { it.place() }
                previous = dest
            }
            val pick = dest?.let { choose(src, names) }
            if (dest == null || pick == null) {
                skipped.add(src.uri)
                result.skipped++
                if (!src.folder)
                    meter =
                        meter.copy(
                            count = meter.count - 1,
                            total = if (total < 0) -1 else meter.total - src.bytes,
                        )
                continue
            }
            val (name, old) = pick
            val created =
                if (src.folder) {
                    val folder = store.create(dest, name, true)
                    check(
                        !protected(folder.place()) &&
                            folder.place() !in existing &&
                            folder.place() != dest.place()
                    ) {
                        "The provider returned an existing folder. Transfer stopped."
                    }
                    check(store.display(folder) == name) {
                        "Provider changed the folder name. Check destination."
                    }
                    dirs[src.uri] = folder
                    result.folders++
                    folder
                } else {
                    val target = send(node, dest, name, old, existing)
                    meter = meter.copy(done = meter.done + 1)
                    tick()
                    target
                }
            names[name.lowercase()] = created
            outputs.add(created.place())
        }
        for (node in plan.asReversed()) {
            currentCoroutineContext().ensureActive()
            val src = node.item
            if (!src.folder || src.uri in skipped) continue
            store.stamp(dirs.getValue(src.uri), src.modified)
            if (move) {
                // A provider can hide entries and implement delete as a recursive
                // purge. Only remove empty directories on known local storage.
                val empty =
                    src.uri !in keepFolders &&
                        (src.direct || src.id.authority == EXTERNAL) &&
                        store.children(src).isEmpty()
                currentCoroutineContext().ensureActive()
                if (!empty || !runCatching { store.remove(src) }.getOrDefault(false))
                    result.retained++
            }
        }
        meter = meter.copy(stage = "Completed")
        tick(true)
        return result
    }
}
