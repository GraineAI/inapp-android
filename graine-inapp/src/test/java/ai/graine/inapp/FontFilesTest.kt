package ai.graine.inapp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Two agents in one app, drawn in the same typeface, on a first launch: both
 * want the same file at the same moment. A file handed out must stay whole,
 * because Android reads a typeface from it as mapped memory.
 */
class FontFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val font = ByteArray(200_000) { (it % 251).toByte() }.also { it[0] = 0; it[1] = 1; it[2] = 0; it[3] = 0 }
    private val name = "a".repeat(64) + ".ttf"

    @Test fun `one typeface wanted by several agents at once is fetched once`() {
        val dir = File(tmp.root, "fonts")
        val fetches = AtomicInteger()
        val second = CountDownLatch(2)
        val got = Collections.synchronizedList(ArrayList<File?>())
        val agents = (1..4).map {
            thread {
                got += FontFiles.obtain(dir, name) {
                    fetches.incrementAndGet()
                    // Held open long enough for another agent to start its own fetch, if it could.
                    second.countDown(); second.await(300, TimeUnit.MILLISECONDS)
                    font
                }
            }
        }
        agents.forEach { it.join(10_000) }
        assertEquals(1, fetches.get())
        assertEquals(4, got.size)
        got.forEach { assertArrayEquals(font, it!!.readBytes()) }
        assertEquals("nothing is left beside the font", listOf(name), dir.list()!!.toList())
    }

    @Test fun `a file handed out is never touched by another writer's side file`() {
        val dir = tmp.newFolder("fonts")
        // Another process of the same app, half way through its own write under the name earlier versions used.
        val other = File(dir, "$name.part").outputStream()
        other.write(font, 0, 1000); other.flush()
        val file = FontFiles.obtain(dir, name) { font }!!
        other.write(ByteArray(1000) { 7 }); other.close()
        assertArrayEquals(font, file.readBytes())
    }

    @Test fun `agents that want different typefaces do not wait for each other`() {
        val dir = File(tmp.root, "fonts")
        val slow = CountDownLatch(1)
        val started = CountDownLatch(1)
        val waiting = thread { FontFiles.obtain(dir, "slow.ttf") { started.countDown(); slow.await(10, TimeUnit.SECONDS); font } }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        assertNotNull(FontFiles.obtain(dir, "quick.ttf") { font })
        assertTrue("the slow one is still on its way", waiting.isAlive)
        slow.countDown(); waiting.join(10_000)
    }

    @Test fun `a failed fetch leaves nothing, and the next agent tries again`() {
        val dir = File(tmp.root, "fonts")
        assertNull(FontFiles.obtain(dir, name) { null })
        assertNull(FontFiles.obtain(dir, name) { "<html>sign in to the network</html>".toByteArray() })
        assertEquals(0, dir.list()!!.size)
        assertArrayEquals(font, FontFiles.obtain(dir, name) { font }!!.readBytes())
    }

    @Test fun `what is on disk is used, unless it is no font`() {
        val dir = tmp.newFolder("fonts")
        File(dir, name).writeText("<html>")
        assertArrayEquals(font, FontFiles.obtain(dir, name) { font }!!.readBytes())
        assertArrayEquals(font, FontFiles.obtain(dir, name) { throw AssertionError("fetched again") }!!.readBytes())
    }
}
