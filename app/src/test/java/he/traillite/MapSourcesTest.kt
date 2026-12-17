package he.traillite

import android.util.Base64
import androidx.core.content.edit
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MapSourcesTest {
    private val app get() = RuntimeEnvironment.getApplication() as TrailApp
    private val token = "12345678".repeat(4)
    private var stops = 0
    private val vault = object : MapVault {
        override fun seal(provider: Provider, text: String) = provider.name + text.reversed()
        override fun open(provider: Provider, text: String): String {
            require(text.startsWith(provider.name))
            return text.removePrefix(provider.name).reversed()
        }
    }
    private fun state() = MapSources(app, vault) { stops++ }

    @Test fun consentSwitchRestoreAndRevoke() = runBlocking {
        val first = state()
        assertTrue(first.restore())
        assertEquals(MapSource.LOCAL, first.source)
        assertThrows(IllegalArgumentException::class.java) { first.select(MapSource.AMAP) }
        assertFalse(first.valid(" "))
        first.authorize(MapSource.AMAP, token)
        first.select(MapSource.SATELLITE)
        assertEquals(1, stops)
        assertEquals(token, first.current.token)
        assertFalse(first.permitted(Provider.TDT))
        assertFalse(app.prefs.all.toString().contains(token))
        val restored = state()
        assertTrue(restored.restore())
        assertEquals(MapSource.SATELLITE, restored.source)
        restored.authorize(MapSource.VECTOR, "b".repeat(32))
        restored.select(MapSource.TERRAIN)
        restored.select(MapSource.IMAGE)
        assertEquals("b".repeat(32), restored.current.token)
        restored.forget(Provider.TDT)
        assertEquals(MapSource.LOCAL, restored.source)
        assertFalse(app.prefs.contains("key.TDT"))
        restored.select(MapSource.AMAP)
        assertEquals(token, restored.current.token)
    }

    @Test fun migratedOsmAndMissingKeyFailClosed() = runBlocking {
        app.prefs.edit { putBoolean("osm", true) }
        val first = state()
        first.restore()
        assertEquals(MapSource.OSM, first.source)
        first.select(MapSource.LOCAL)
        val second = state()
        second.restore()
        assertEquals(MapSource.LOCAL, second.source)
        second.authorize(MapSource.IMAGE, token)
        app.prefs.edit { putString("key.TDT", "corrupt") }
        val broken = state()
        assertFalse(broken.restore())
        assertEquals(MapSource.LOCAL, broken.source)
        assertFalse(broken.configured(Provider.TDT))
        assertFalse(broken.permitted(Provider.TDT))
    }

    @Test fun mercatorLayersAndZoomLimits() {
        val pairs = mapOf(MapSource.VECTOR to "vec/cva", MapSource.IMAGE to "img/cia", MapSource.TERRAIN to "ter/cta")
        for ((source, layers) in pairs) {
            val s = Selection(source, token)
            val tile = Tile(5,-1,9)
            for ((index, layer) in layers.split("/").withIndex()) {
                val url = tdtUrl(s,tile,index == 1)
                assertEquals("https", url.scheme)
                assertEquals("t0.tianditu.gov.cn", url.host)
                assertEquals("/" + layer + "_w/wmts", url.encodedPath)
                assertEquals(layer, url.queryParameter("LAYER"))
                assertEquals("31", url.queryParameter("TILECOL"))
                assertEquals("9", url.queryParameter("TILEROW"))
                assertEquals("5", url.queryParameter("TILEMATRIX"))
                assertEquals(token, url.queryParameter("tk"))
            }
            assertThrows(IllegalArgumentException::class.java) { tdtUrl(s, Tile(source.levels.last + 1, 0, 0), false) }
        }
        assertThrows(IllegalArgumentException::class.java) { tdtUrl(Selection(MapSource.AMAP, token), Tile(5,0,0),false) }
    }

    @Test fun separateAnnotationsMemoryCacheAndThrottling() {
        val requests = mutableListOf<String>()
        var code = 200
        val png = Base64.decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=", Base64.DEFAULT)
        val service = Tianditu(OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            requests += requireNotNull(req.url.queryParameter("LAYER"))
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("test")
                .code(code).body(png.toResponseBody()).build()
        }.build())
        fun get(source: MapSource) = service.get(Selection(source, token), Tile(5,2,3)) { true }
        assertNotNull(get(MapSource.VECTOR).annotations)
        get(MapSource.VECTOR)
        get(MapSource.IMAGE)
        assertEquals(listOf("vec","cva","img","cia"), requests)
        service.stop()
        code = 403
        val failure = assertThrows(TileFailure::class.java) { get(MapSource.VECTOR) }
        assertFalse(failure.hint.contains(token))
        code = 429
        repeat(2) { assertThrows(TileFailure::class.java) { get(MapSource.VECTOR) } }
        assertEquals(6, requests.size)
    }

    @Test fun cameraRoundTripDoesNotMutateTrackCoordinates() {
        val gps = Point(39.911, 116.391)
        fun transform(point: Point) = Point(point.lat + .001, point.lon + .006)
        val back = cameraGps(transform(gps), ::transform)
        assertTrue(back.distance(gps) < .25)
        assertEquals(gps, cameraGps(gps) { it })
    }
}
