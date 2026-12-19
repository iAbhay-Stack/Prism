package dev.prism

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BatchPerformanceTest {
    @get:Rule val temp = TemporaryFolder()
    @Test fun manySmallFiles() = runBlocking {
        val a = temp.newFolder("primary")
        val b = temp.newFolder("card")
        val app = RuntimeEnvironment.getApplication()
        val store = object: TransferStorage(app,listOf(a,b).map { Volume(it.name,it,100000000,200000000) }) {
            var reads=0
            override suspend fun children(dir:Item):List<Item> { reads++; return super.children(dir) }
        }
        val count=2000
        val src=File(a,"src").apply { mkdir() }
        val files=List(count){ File(src,"$it.txt").apply { writeText(it.toString()) } }
        val total=files.sumOf { it.length() }
        val log=TransferLog(temp.root)
        for (move in listOf(false,true)) {
            val to=if(move) File(a,"dst").apply{mkdir()} else b
            val items=files.map(store::local)
            val events=mutableListOf<MeterState>()
            store.reads=0
            val start=System.nanoTime()
            val result=Transfers(store,move,log,{events.add(it)}).run(items,store.local(to))
            val ms=(System.nanoTime()-start)/1000000
            println("BATCH move=$move ms=$ms reports=${events.size} listings=${store.reads}")
            assertEquals(count,result.files.size)
            assertEquals(count,events.last().done)
            assertEquals(total,events.last().bytes)
            assertTrue(events.zipWithNext().all { (x,y)-> x.bytes<=y.bytes && x.done<=y.done })
            assertEquals(1,store.reads)
            assertTrue(events.size<=ms/100+3)
            files.forEachIndexed { n,f ->
                assertEquals(!move,f.exists())
                assertEquals(n.toString(),File(to,f.name).readText())
            }
        }
    }
}
