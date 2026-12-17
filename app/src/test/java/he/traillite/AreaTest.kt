package he.traillite

import android.util.Base64
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AreaTest {
    @Test fun datelineAndBoundaryCounting() {
        val area = Coverage(.875, .125, 1.125, .25)
        assertEquals(2L, area.count(3..3))
        assertEquals(listOf(Tile(3,7,1), Tile(3,0,1)), area.tiles(3..3).toList())
        val all = Coverage(0.0,0.0,1.0,1.0)
        assertEquals(1L shl 44, all.count(22..22))
        assertThrows(IllegalArgumentException::class.java) { all.tiles(0..22).first() }
    }

    @Test fun checkpointsAndFallbackAcrossPackages() {
        val app = RuntimeEnvironment.getApplication() as TrailApp
        val atlas = app.atlas
        val area = Coverage(0.0, 0.0, .25, .25)
        val input = AreaRequest(area, 3..3, "区域")
        assertEquals(input, AreaRequest.decode(input.encode()))
        val keys = area.tiles(3..3).toList()
        val png = Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=",
            Base64.DEFAULT)
        val file = File(app.filesDir, "test.partdb")
        PackageWriter(file, input, "A").use {
            it.add(keys.first(), png)
            assertThrows(IllegalStateException::class.java) { it.verify(input.count) }
            assertThrows(IllegalArgumentException::class.java) { it.add(keys.last(), byteArrayOf()) }
        }
        assertNull(atlas.load())
        PackageWriter(file, input, "A").use {
            assertTrue(it.has(keys.first()))
            for (key in keys) if (!it.has(key)) it.add(key, png)
            it.verify(input.count)
        }
        val a = atlas.publish(file)
        PackageWriter(file, input, "B").use { it.add(keys.first(), png) }
        val b = atlas.publish(file)
        assertEquals("B", atlas.read(keys.first(), b.key)?.credit)
        assertEquals("A", atlas.read(keys.last(), b.key)?.credit)
        File(app.filesDir, "bad.mbtiles").writeText("broken")
        atlas.load()
        assertTrue("bad.mbtiles" in atlas.damaged)
        atlas.delete(b.key)
        assertEquals("A", atlas.read(keys.first())?.credit)
        atlas.delete(a.key)
        assertNull(atlas.read(keys.first()))
        assertFalse(atlas.online)
    }
}
