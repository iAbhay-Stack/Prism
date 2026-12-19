package dev.prism

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.*

enum class SortField(
    val title: String,
    val ascending: String,
    val descending: String,
    val reverse: Boolean = false,
) {
    Name("Name", "A to Z", "Z to A"),
    Modified("Date modified", "Oldest first", "Newest first", true),
    Added("Date added", "Oldest first", "Newest first", true),
    Size("Size", "Smallest first", "Largest first", true),
    Type("Type", "A to Z", "Z to A"),
}

// Compare digit runs by magnitude without parsing into a fixed-width integer.
fun naturalName(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        if (a[i] in '0'..'9' && b[j] in '0'..'9') {
            while (i < a.length && a[i] == '0') i++
            while (j < b.length && b[j] == '0') j++
            val x = i
            val y = j
            while (i < a.length && a[i] in '0'..'9') i++
            while (j < b.length && b[j] in '0'..'9') j++
            val len = (i - x).compareTo(j - y)
            if (len != 0) return len
            for (n in 0 until i - x) if (a[x + n] != b[y + n]) return a[x + n].compareTo(b[y + n])
        } else {
            val d = a[i++].lowercaseChar().compareTo(b[j++].lowercaseChar())
            if (d != 0) return d
        }
    }
    return (a.length - i).compareTo(b.length - j)
}

private val orderKey = stringPreferencesKey("files.order")
private val descendingKey = booleanPreferencesKey("files.descending")
private val foldersKey = booleanPreferencesKey("files.foldersFirst")

data class FileOrder(
    val field: SortField = SortField.Name,
    val descending: Boolean = field.reverse,
    val foldersFirst: Boolean = true,
) : Comparator<Item> {
    companion object {
        fun read(p: Preferences, recent: Boolean = false): FileOrder {
            val f =
                SortField.entries.find { it.name == p[orderKey] }
                    ?: if (recent) SortField.Modified else SortField.Name
            return FileOrder(f, p[descendingKey] ?: f.reverse, p[foldersKey] ?: true)
        }
    }

    fun write(p: MutablePreferences) {
        p[orderKey] = field.name
        p[descendingKey] = descending
        p[foldersKey] = foldersFirst
    }

    private fun Item.number() =
        when (field) {
            SortField.Modified -> modified.takeIf { it > 0 }
            SortField.Added -> added.takeIf { it > 0 }
            else -> bytes.takeIf { !folder && it >= 0 }
        }

    private fun Item.extension() =
        if (folder) "" else name.substringAfterLast('.', "").ifBlank { type }

    override fun compare(a: Item, b: Item): Int {
        if (foldersFirst && a.folder != b.folder) return b.folder.compareTo(a.folder)
        val d =
            when (field) {
                SortField.Name -> naturalName(a.name, b.name)
                SortField.Type -> naturalName(a.extension(), b.extension())
                else -> {
                    val x = a.number()
                    val y = b.number()
                    if (x == null || y == null) return (x == null).compareTo(y == null)
                    x.compareTo(y)
                }
            }
        return if (descending) -d else d
    }
}

@Composable
fun SortControls(order: FileOrder, change: (FileOrder) -> Unit) {
    for (field in SortField.entries) {
        val active = field == order.field
        ActionRow(field.title, if (active) Icons.Default.Check else null) {
            if (!active) change(FileOrder(field, foldersFirst = order.foldersFirst))
        }
    }
    HorizontalDivider()
    for (reverse in listOf(order.field.reverse, !order.field.reverse)) {
        ActionRow(
            if (reverse) order.field.descending else order.field.ascending,
            if (order.descending == reverse) Icons.Default.Check else null,
        ) {
            change(order.copy(descending = reverse))
        }
    }
    Row(
        Modifier.fillMaxWidth()
            .toggleable(order.foldersFirst, role = Role.Switch) {
                change(order.copy(foldersFirst = it))
            }
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Folders first", Modifier.weight(1f))
        Switch(order.foldersFirst, null)
    }
    if (order.field == SortField.Added)
        Text(
            "Uses the date Android added a file to its media index. Unknown dates appear last.",
            Modifier.padding(12.dp),
        )
}
