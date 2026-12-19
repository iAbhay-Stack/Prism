package dev.prism

import kotlin.system.measureNanoTime
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FileViewsTest {
    private fun file(n: Int) =
        Item(
            "content://drive/$n",
            "doc$n.pdf",
            "application/pdf",
            n.toLong(),
            n.toLong() + 1,
            location = "sd:Download/group${n%10}/doc$n.pdf",
        )

    @Test
    fun recentTracksSingleEditsAndRefills() = runBlocking {
        val views = FileViews()
        val files = List(100, ::file)
        val pages = listOf(CatalogPage(files, false))
        val changes = linkedMapOf<String, Item?>()
        val opens = mapOf(files.first().uri to 500L)
        suspend fun compare() {
            val actual = views.recent(emptyList(), pages, false, changes.toMap(), opens, false)
            val all =
                recentFiles(categoryItems(emptyList(), pages, false, "Recent", changes), opens)
            assertEquals(all.take(3), actual)
            assertEquals(all, views.recent(emptyList(), pages, false, changes.toMap(), opens, true))
        }
        compare()
        val fresh = file(200)
        changes[fresh.location] = fresh
        compare()
        changes[fresh.location] = null
        changes[files.last().location] = files.last().copy(bytes = 12345)
        compare()
        for (item in files.takeLast(15)) changes[item.location] = null
        compare()
        changes["sd:Download/group0/"] = null
        compare()
    }

    @Test
    fun cachedSortAndFilter() = runBlocking {
        val files = List(10000, ::file)
        val pages = listOf(CatalogPage(files, false))
        val views = FileViews()
        val sort = FileOrder(SortField.Modified, true)
        suspend fun listing(data: List<CatalogPage> = pages) =
            views.category(emptyList(), data, false, emptyMap(), "Documents", sort)
        val cold = measureNanoTime { assertEquals(files.last(), listing().files.first()) }
        val initial = listing()
        assertSame(initial, listing(listOf(pages.single().copy(loading = true))))
        val cached = measureNanoTime {
            repeat(100) {
                val rows = listing().rows("sd:Download/group${it%10}")
                assertEquals(1000, rows.size)
                assertEquals(9990 + it % 10, rows.first().bytes.toInt())
            }
        }
        val old = measureNanoTime {
            repeat(100) {
                val rows =
                    initial
                        .rows("sd:Download/group${it%10}")
                        .filter { it.name.contains("", true) }
                        .sortedWith(sort)
                assertEquals(1000, rows.size)
            }
        }
        val opens = emptyMap<String, Long>()
        val updates = List(10) { file(10000 + it) }
        val oldRecent = measureNanoTime {
            for (item in updates) assertEquals(
                item,
                recentFiles(
                        categoryItems(
                            emptyList(),
                            pages,
                            false,
                            "Recent",
                            mapOf(item.location to item),
                        ),
                        opens,
                        3,
                    )
                    .first(),
            )
        }
        views.recent(emptyList(), pages, false, emptyMap(), opens, false)
        val newRecent = measureNanoTime {
            for (item in updates) assertEquals(
                item,
                views
                    .recent(emptyList(), pages, false, mapOf(item.location to item), opens, false)
                    .first(),
            )
        }
        println(
            "FILES_10K_US cold=${cold/1000} filters100_old=${old/1000} filters100_cached=${cached/1000} recent10_old=${oldRecent/1000} recent10_cached=${newRecent/1000}"
        )
        assertTrue(listing(emptyList()).files.isEmpty())
    }
}
