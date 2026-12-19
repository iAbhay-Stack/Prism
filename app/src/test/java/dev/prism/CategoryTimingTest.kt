package dev.prism

import java.io.File
import kotlinx.coroutines.*
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CategoryTimingTest {
    @get:Rule val temp = org.junit.rules.TemporaryFolder()

    @Test
    fun firstCategoryBatch() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val roots =
            listOf("primary", "1234-ABCD").map {
                Volume(it, temp.newFolder(it).canonicalFile, 0, 0)
            }
        for (v in roots) {
            for (n in 0 until 1500) {
                val f = File(v.root, "Download/group${n%10}/$n.pdf")
                f.parentFile!!.mkdirs()
                f.createNewFile()
            }
        }
        val photos =
            List(5000) {
                Item(
                    "content://media/external/images/media/$it",
                    "$it.jpg",
                    "image/jpeg",
                    5000,
                    100,
                    location = "external_primary:DCIM/$it.jpg",
                )
            }
        val times = mutableListOf<Long>()
        repeat(6) {
            val start = System.nanoTime()
            val index = CategoryIndex(ctx, roots, emptyList(), false)
            val page =
                categoryItems(photos, index.pages.map { it.value }, false, "Images").take(100)
            check(page.size == 100)
            times.add((System.nanoTime() - start) / 1000)
        }
        File("build/category-after.txt").writeText(times.toString())
        // Measure the cold, supplemental walk separately from the fast photo path.
        val index = CategoryIndex(ctx, roots, emptyList(), false)
        val start = System.nanoTime()
        index.load(kotlinx.coroutines.flow.flowOf(0))
        val ms = (System.nanoTime() - start) / 1_000_000
        val pages = index.pages.map { it.value }
        check(pages.none { it.loading })
        check(categoryItems(photos, pages, false, "Documents").size == 3000)
        check(categoryItems(photos, pages, false, "Downloads").size == 3000)
        check(categoryItems(photos, pages, false, "Images").size == 5000)
        val warm = System.nanoTime()
        index.load(kotlinx.coroutines.flow.flowOf(1))
        check(
            index.locations.zip(pages.drop(1)).all { (source, cached) ->
                source.state.value === cached
            }
        )
        File("build/category-volumes.txt")
            .writeText(
                "Cold ms $ms. Refresh with cached volumes (us) " + (System.nanoTime() - warm) / 1000
            )
    }
}
