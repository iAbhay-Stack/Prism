package dev.prism

import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CategoryStateTest {
    private fun sample(n: Int) =
        Item(
            "content://example/$n",
            "$n.pdf",
            "application/pdf",
            123,
            1,
            location = "primary:Download/$n.pdf",
        )

    @Test
    fun permissionAndEmptyStates() {
        assertEquals(CategoryStatus.Permission, categoryStatus(0, false, false, false))
        assertEquals(CategoryStatus.Empty, categoryStatus(0, false, false, true))
        assertEquals(CategoryStatus.Loading, categoryStatus(0, true, false, true))
        assertEquals(CategoryStatus.Error, categoryStatus(0, false, true, true))
        assertEquals(CategoryStatus.Content, categoryStatus(1, true, true, true))
    }

    @Test
    fun timeoutsAndRetry() = runBlocking {
        var attempt = 0
        val source = CatalogSource { _, _, add ->
            when (++attempt) {
                1 -> throw SecurityException("revoked")
                2 -> delay(60000)
                3 -> throw IOException("disconnected")
                else -> add(sample(1))
            }
        }
        repeat(3) {
            source.load(1, 150)
            assertTrue(source.state.value.failed)
            assertFalse(source.state.value.loading)
        }
        source.load(1)
        assertFalse(source.state.value.failed)
        assertEquals(listOf(sample(1)), source.state.value.items)
        source.load(1)
        assertEquals(4, attempt)
        source.load(2)
        assertEquals(5, attempt)
    }

    @Test
    fun partialResultsThenCancel() = runBlocking {
        val stopped = CompletableDeferred<Boolean>()
        val continueScan = CompletableDeferred<Unit>()
        val source = CatalogSource { _, warn, add ->
            warn()
            try {
                add(sample(0))
                continueScan.await()
                for (n in 1 until 100) add(sample(n))
                awaitCancellation()
            } finally {
                stopped.complete(true)
            }
        }
        val task = launch { source.load(0) }
        val first = withTimeout(5000) { source.state.first { it.items.isNotEmpty() } }
        assertTrue(first.loading)
        assertTrue(first.failed)
        assertEquals(listOf(sample(0)), first.items)
        continueScan.complete(Unit)
        val batch = withTimeout(5000) { source.state.first { it.items.size == 100 } }
        assertTrue(batch.loading)
        assertTrue(batch.failed)
        task.cancelAndJoin()
        assertTrue(stopped.isCompleted)
        assertFalse(source.state.value.loading)
        assertEquals(100, source.state.value.items.size)
    }

    @Test
    fun completedCancellationPreservesRowsAndAllowsRetry() = runBlocking {
        var first = true
        val source = CatalogSource { _, _, add ->
            add(sample(0))
            if (first) {
                first = false
                currentCoroutineContext().cancel()
                ensureActive()
            }
            add(sample(1))
        }
        source.load(0)
        assertFalse(source.state.value.loading)
        assertEquals(listOf(sample(0)), source.state.value.items)
        source.load(0)
        assertFalse(source.state.value.loading)
        assertEquals(listOf(sample(0), sample(1)), source.state.value.items)
    }

    @Test
    fun partialFolderDoesNotBlockLargeLibrary() = runBlocking {
        val source = CatalogSource { _, warn, add ->
            repeat(10000) {
                if (it == 200) warn()
                add(sample(it))
            }
        }
        source.load(1)
        assertTrue(source.state.value.failed)
        assertFalse(source.state.value.loading)
        assertEquals(
            10000,
            categoryItems(
                    emptyList(),
                    listOf(source.state.value, source.state.value),
                    false,
                    "Downloads",
                )
                .size,
        )
    }

    @Test
    fun binOrderHasDeterministicFallback() {
        fun row(id: Int, deleted: Long, expires: Long) =
            Recovery(id.toString(), sample(id), deleted, expires)
        val entries =
            listOf(
                row(1, 8, 0),
                row(2, 10, 0),
                row(3, 0, 25),
                row(4, 0, 30),
                row(5, 0, 0),
                row(6, 0, 6),
                row(7, 0, 1),
                row(8, 0, 1),
            )
        repeat(10) {
            assertEquals(
                listOf("2", "1", "4", "3", "6", "7", "8", "5"),
                entries.shuffled().sortedWith(recoveryOrder).map { it.key },
            )
        }
        assertEquals(0L, entries[2].deleted)
        assertEquals(25L, entries[2].expires)
    }
}
