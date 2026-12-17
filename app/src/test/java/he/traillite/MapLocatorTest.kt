package he.traillite

import android.Manifest
import android.location.Location
import android.location.LocationManager
import android.location.LocationManager.GPS_PROVIDER
import android.location.LocationManager.NETWORK_PROVIDER
import android.os.Looper
import android.os.SystemClock
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MapLocatorTest {
    private val app get() = RuntimeEnvironment.getApplication() as TrailApp
    private val manager get() = app.getSystemService(LocationManager::class.java)
    private val providers get() = shadowOf(manager)
    private val loop get() = shadowOf(Looper.getMainLooper())
    private val locator by lazy { MapLocator(manager) }

    @Before fun prepare() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        providers.setLocationEnabled(true)
        providers.setProviderEnabled(GPS_PROVIDER, true)
        providers.setProviderEnabled(NETWORK_PROVIDER, true)
        loop.idleFor(130, TimeUnit.SECONDS)
    }

    private fun position(provider: String, error: Float, age: Long = 0) = Location(provider).apply {
        latitude = 30.5728
        longitude = 104.0665
        accuracy = error
        elapsedRealtimeNanos = (SystemClock.elapsedRealtime() - age) * 1_000_000
        time = System.currentTimeMillis() - age
    }

    private fun send(location: Location) {
        providers.simulateLocation(location)
        loop.idle()
    }

    @Test fun weakFirstResultContinuesUntilGpsAndDoesNotFeedRecorder() {
        locator.start(precise = true, reuseGps = false)
        repeat(2) { locator.start(true, false) }
        assertEquals(1, providers.getLocationRequests(GPS_PROVIDER).size)
        assertEquals(1, providers.getLocationRequests(NETWORK_PROVIDER).size)
        send(position(NETWORK_PROVIDER, 400f))
        assertEquals("网络定位", locator.reading?.label)
        send(position(GPS_PROVIDER, 85f))
        assertTrue(locator.searching)
        assertEquals(85f, locator.reading!!.fix.accuracy)
        loop.idleFor(1100, TimeUnit.MILLISECONDS)
        send(position(GPS_PROVIDER, 7f))
        assertEquals(7f, locator.reading!!.fix.accuracy)
        assertFalse(locator.searching)
        assertTrue(manager.allProviders.all { providers.getLocationRequests(it).isEmpty() })
        assertNull(app.sessions.fix)
    }

    @Test fun rejectExpiredAndFutureFixesThenTimeOutAndRetry() {
        send(position(GPS_PROVIDER, 7f, 125_000))
        locator.start(true, false)
        assertNull(locator.reading)
        send(position(NETWORK_PROVIDER, 5f, -2000))
        send(position(GPS_PROVIDER, 6f, 15_000))
        assertNull(locator.reading)
        loop.idleFor(30, TimeUnit.SECONDS)
        assertFalse(locator.searching)
        assertNotNull(locator.failure)
        assertTrue(manager.allProviders.all { providers.getLocationRequests(it).isEmpty() })
        locator.start(true, false)
        assertNull(locator.failure)
        send(position(GPS_PROVIDER, 6f))
        assertFalse(locator.searching)
        assertFalse(locator.reading!!.cached)
    }

    @Test fun recentCacheIsLabelledAndCannotEndLiveSearch() {
        send(position(GPS_PROVIDER, 8f, 23_000))
        locator.start(true, false)
        assertTrue(locator.reading!!.cached)
        assertTrue(locator.searching)
        send(position(NETWORK_PROVIDER, 190f))
        assertFalse(locator.reading!!.cached)
        assertTrue(locator.searching)
        locator.stop()
        loop.idleFor(31, TimeUnit.SECONDS)
        assertTrue(manager.allProviders.all { providers.getLocationRequests(it).isEmpty() })
        assertNull(locator.failure)
    }

    @Test fun coarseMapDoesNotNeedGps() {
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        providers.setProviderEnabled(GPS_PROVIDER, false)
        locator.start(false, false)
        assertTrue(providers.getLocationRequests(GPS_PROVIDER).isEmpty())
        send(position(NETWORK_PROVIDER, 1800f))
        assertEquals("大致位置", locator.reading!!.label)
        assertEquals(12, locator.reading!!.fix.mapZoom())
        assertFalse(locator.searching)
        assertNull(app.sessions.fix)
    }

    @Test fun goodNetworkEstimateStillAllowsBetterGps() {
        locator.start(true, false)
        send(position(NETWORK_PROVIDER, 25f))
        assertTrue(locator.searching)
        send(position(GPS_PROVIDER, 5f))
        assertEquals("GPS", locator.reading?.label)
        assertFalse(locator.searching)
    }

    @Test fun activeSessionReusesItsGps() {
        locator.start(true, true)
        assertTrue(providers.getLocationRequests(GPS_PROVIDER).isEmpty())
        send(position(NETWORK_PROVIDER, 320f))
        val service = position(GPS_PROVIDER, 9f).asFix()
        locator.serviceFix(service)
        assertEquals(service, locator.display(service, SystemClock.elapsedRealtime())?.fix)
        assertFalse(locator.searching)
        assertTrue(manager.allProviders.all { providers.getLocationRequests(it).isEmpty() })
    }
}
