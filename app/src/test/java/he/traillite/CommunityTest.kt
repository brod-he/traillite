package he.traillite

import android.util.Base64
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommunityTest {
    private val app get() = RuntimeEnvironment.getApplication() as TrailApp

    @Test fun noKeySelectionAndConsentAreIsolated() = runBlocking {
        val first = MapSources(app) {}
        assertTrue(first.restore())
        assertThrows(IllegalArgumentException::class.java) { first.select(MapSource.ROADS) }
        first.authorize(MapSource.ROADS, "")
        first.select(MapSource.AERIAL)
        first.select(MapSource.HYBRID)
        assertFalse(first.permitted(Provider.GEOQ))
        assertFalse(first.permitted(Provider.AMAP))
        assertFalse(first.configured(Provider.AMAP_WEB))
        assertTrue(first.current.token.isEmpty())
        assertTrue(app.prefs.all.keys.none { it.startsWith("key.") })
        val again = MapSources(app) {}
        assertTrue(again.restore())
        assertEquals(MapSource.HYBRID, again.source)
        again.forget(Provider.AMAP_WEB)
        assertEquals(MapSource.LOCAL, again.source)
        assertFalse(again.permitted(Provider.AMAP_WEB))
    }

    @Test fun limitedToExplicitHostsAndLayers() {
        val t = Tile(8, -46, 97)
        for (source in MapSource.entries.filter { it.community }) {
            val url = communityUrl(source, t)
            assertTrue(url.isHttps)
            if (source == MapSource.GEOQ) {
                assertEquals("map.geoq.cn", url.host)
                assertTrue(url.encodedPath.endsWith("/tile/8/97/210"))
                assertNull(url.query)
            } else {
                val street = source == MapSource.ROADS
                assertEquals(if (street) "webrd01.is.autonavi.com" else "webst01.is.autonavi.com", url.host)
                assertEquals(if (street) "8" else "6", url.queryParameter("style"))
                assertEquals("210", url.queryParameter("x"))
                assertEquals("97", url.queryParameter("y"))
                assertEquals("8", url.queryParameter("z"))
                assertFalse(url.queryParameterNames.any { it in setOf("key", "tk", "token") })
            }
        }
        assertEquals("8", communityUrl(MapSource.HYBRID,t,true).queryParameter("style"))
        assertThrows(IllegalArgumentException::class.java) { communityUrl(MapSource.IMAGE,t) }
        assertThrows(IllegalArgumentException::class.java) { communityUrl(MapSource.AMAP,t) }
        assertThrows(IllegalArgumentException::class.java) { communityUrl(MapSource.ROADS,t.copy(y = -1)) }
    }

    @Test fun hybridLayersStopAndBackOffTogether() {
        val requests = mutableListOf<Request>()
        var code = 200
        val png = Base64.decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=", Base64.DEFAULT)
        val service = CommunityTiles(OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            requests += req
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("test")
                .code(code).body(png.toResponseBody()).build()
        }.build())
        val tile = Tile(8,210,97)
        fun get(source: MapSource) = service.get(source,tile) { true }
        assertNotNull(get(MapSource.HYBRID).annotations)
        get(MapSource.HYBRID)
        assertEquals(listOf("6","8"),requests.map { it.url.queryParameter("style") })
        assertTrue(requests.all { it.header("Referer") == null && it.header("Authorization") == null })
        service.stop()
        assertThrows(IOException::class.java) { service.get(MapSource.HYBRID,tile) { requests.size == 2 } }
        assertEquals(3, requests.size)
        code = 403
        assertThrows(TileFailure::class.java) { get(MapSource.ROADS) }
        assertThrows(TileFailure::class.java) { get(MapSource.AERIAL) }
        assertEquals(4, requests.size)
        code = 200
        assertNull(get(MapSource.GEOQ).annotations)
        assertEquals(5, requests.size)
    }

    @Test fun cameraAndGpsAgreeWithGcoordFixtures() {
        val controls = listOf(
            Point(39.908,116.397) to Point(39.90940335390724,116.40324337854781),
            Point(31.2304,121.4737) to Point(31.22845773757727,121.47822305927693),
            Point(22.5431,114.0579) to Point(22.54038281422246,114.06301399856547),
            Point(30.5728,104.0665) to Point(30.570345719673213,104.06900492845789))
        for (source in MapSource.entries.filter { it.community }) {
            val projection = DisplayProjection(source)
            for ((gps, expected) in controls) {
                val center = projection.camera(gps.world())
                assertTrue(center.point().distance(expected) < .01)
                assertTrue(projection.world(gps).point().distance(expected) < .01)
                assertTrue(projection.unproject(center).point().distance(gps) < .25)
                assertEquals(gps.world(), DisplayProjection(MapSource.LOCAL).world(gps))
            }
        }
        val outside = Point(51.5,-.13)
        assertEquals(outside,gcjDisplay(outside))
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun offlineOverviewCoversRegionalControlPoints() {
        val regional = app.atlas.regional
        for (p in listOf(Point(39.9,116.4), Point(31.2,121.5), Point(22.5,114.0), Point(30.6,104.0),
            Point(29.6,91.1),Point(43.8,87.6))) {
            val c = p.world()
            val image = regional.read(Tile(7,(c.x*128).toInt(),(c.y*128).toInt()))
            assertEquals(512,requireNotNull(image).width)
            val sampled = regional.read(Tile(7,(c.x*128).toInt(),(c.y*128).toInt()), sampled = true)
            assertEquals(256, requireNotNull(sampled).width)
        }
        assertNull(regional.read(Tile(7,0,0)))
    }
}
