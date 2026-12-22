package dev.prism

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

// Optional AOSP ExternalStorageProvider root flags. These are bits in the returned
// cursor, not hidden API calls. Many providers restrict root queries to the picker.
internal const val ROOT_SD = 1 shl 18
internal const val ROOT_USB = 1 shl 19
private val sdDescription = Regex("""\b(?:micro[ -]?)?sd[ -]?(?:card|karte|tarjeta|carte)\b|\b(?:tarjeta|carte|scheda|cartão) sd\b|SDカード|SD卡""", RegexOption.IGNORE_CASE)

internal fun identifiesCard(
    primary: Boolean, removable: Boolean, emulated: Boolean, flags: Int,
    description: String, usbPresent: Boolean,
): Boolean {
    if (primary || !removable || emulated || flags and ROOT_USB != 0 ||
        description.contains("USB", true) || description.contains("OTG", true)) return false
    if (flags and ROOT_SD != 0) return true
    // A removable UUID alone cannot distinguish an SD slot from a USB stick.
    return !usbPresent && sdDescription.containsMatchIn(description)
}

internal fun Context.cardVolumes(): Set<String> {
    val disks = getSystemService(StorageManager::class.java).storageVolumes.filter {
        it.isRemovable && !it.isPrimary && !it.isEmulated &&
            (it.state == Environment.MEDIA_MOUNTED || it.state == Environment.MEDIA_MOUNTED_READ_ONLY)
    }
    if (disks.isEmpty()) return emptySet()
    val flags = mutableMapOf<String, Int>()
    runCatching {
        contentResolver.query(DocumentsContract.buildRootsUri(EXTERNAL),
            arrayOf("document_id", "flags"), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)?.substringBefore(':')?.lowercase() ?: continue
                flags[id] = c.getInt(1)
            }
        }
    }
    val usb = runCatching {
        getSystemService(UsbManager::class.java).deviceList.values.any { dev ->
            dev.deviceClass == UsbConstants.USB_CLASS_MASS_STORAGE ||
                (0 until dev.interfaceCount).any {
                    dev.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE
                }
        }
    }.getOrDefault(true)
    return buildSet {
        for (disk in disks) {
            val id = disk.uuid?.lowercase() ?: continue
            if (identifiesCard(disk.isPrimary, disk.isRemovable, disk.isEmulated,
                    flags[id] ?: 0, disk.getDescription(this@cardVolumes), usb)) {
                add(id)
                if (Build.VERSION.SDK_INT >= 30) disk.mediaStoreVolumeName?.let { add(it.lowercase()) }
            }
        }
    }
}

internal val LocalCards = compositionLocalOf<Set<String>> { emptySet() }

internal fun onCard(location: String, cards: Set<String>): Boolean =
    cards.isNotEmpty() && ':' in location && location.substringBefore(':').lowercase() in cards

@Composable
internal fun CardBadge(location: String) {
    if (!onCard(location, LocalCards.current)) return
    val ink = palette.onSurfaceVariant
    Canvas(Modifier.size(18.dp).semantics { contentDescription = "SD card" }) {
        val u = size.minDimension / 24
        val outline = Path().apply {
            moveTo(5*u, 9*u); lineTo(11*u, 3*u); lineTo(19*u, 3*u)
            lineTo(19*u, 21*u); lineTo(5*u, 21*u); close()
        }
        drawPath(outline, ink, style = Stroke(1.8f*u))
        for (x in listOf(11f, 14f, 17f)) drawLine(ink, Offset(x*u, 6*u), Offset(x*u, 10*u), 1.5f*u)
    }
}
