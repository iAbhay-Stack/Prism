package dev.prism

import android.content.*
import android.content.pm.ProviderInfo
import android.database.*
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import androidx.core.content.edit
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrashProviderTest {
    @Test
    fun trashOnlyAndOriginalLocations() {
        val ctx = RuntimeEnvironment.getApplication()
        val provider =
            object : ContentProvider() {
                override fun onCreate() = true

                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    queryArgs: Bundle?,
                    cancellationSignal: CancellationSignal?,
                ): Cursor {
                    assertEquals(
                        MediaStore.MATCH_ONLY,
                        queryArgs?.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED),
                    )
                    return MatrixCursor(projection!!).apply {
                        addRow(
                            arrayOf<Any?>(
                                4,
                                ".trashed-1893456000-trip.jpg",
                                "image/jpeg",
                                982,
                                "external_primary",
                                "Pictures/",
                                1893456000,
                                1,
                                1,
                            )
                        )
                        addRow(
                            arrayOf<Any?>(
                                5,
                                "movie.mp4",
                                "video/mp4",
                                1054,
                                "1234-cd",
                                "DCIM/",
                                1893456001,
                                1,
                                3,
                            )
                        )
                        addRow(
                            arrayOf<Any?>(
                                6,
                                "visible.jpg",
                                "image/jpeg",
                                500,
                                "external_primary",
                                "DCIM/",
                                null,
                                0,
                                1,
                            )
                        )
                        addRow(
                            arrayOf<Any?>(
                                7,
                                "private.jpg",
                                "image/jpeg",
                                50,
                                "external_primary",
                                "Android/data/app/",
                                null,
                                1,
                                1,
                            )
                        )
                    }
                }

                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    args: Array<out String>?,
                    sort: String?,
                ): Cursor? = null

                override fun getType(uri: Uri): String? = null

                override fun insert(uri: Uri, values: ContentValues?): Uri? = null

                override fun delete(uri: Uri, selection: String?, args: Array<out String>?) =
                    error("Query must never delete")

                override fun update(
                    uri: Uri,
                    values: ContentValues?,
                    selection: String?,
                    args: Array<out String>?,
                ) = error("Query must never mutate")
            }
        provider.attachInfo(ctx, ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", provider)
        ctx.trashTimes.edit { putLong("4", 1800000000000) }
        val list = ctx.systemTrash()
        assertEquals(2, list.size)
        assertEquals("trip.jpg", list.first().item.name)
        assertEquals("external_primary:Pictures/trip.jpg", list.first().item.location)
        assertEquals(1800000000000, list.first().deleted)
        assertEquals(1893456000000, list.first().expires)
        assertEquals(0L, list.last().deleted)
        assertTrue(stillTrashed(list, list.reversed()))
        assertFalse(stillTrashed(list, list.drop(1)))
        assertFalse(stillTrashed(list, list.map { it.copy(expires = it.expires + 1000) }))
        assertTrue(list.last().system)
        assertTrue(list.last().key.endsWith("/video/media/5"))
    }
}
