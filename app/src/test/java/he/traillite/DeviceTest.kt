package he.traillite

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import android.database.sqlite.SQLiteDatabase
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeviceTest {
    @get:Rule val screen = createAndroidComposeRule<MainActivity>()

    @Test fun locateButtonShowsNetworkThenCentersOnAccurateGps() {
        val app = RuntimeEnvironment.getApplication() as TrailApp
        org.robolectric.Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)
        val manager = screen.activity.getSystemService(android.location.LocationManager::class.java)
        val shadow = org.robolectric.Shadows.shadowOf(manager)
        shadow.setLocationEnabled(true)
        shadow.setProviderEnabled("gps", true)
        shadow.setProviderEnabled("network", true)
        screen.onNodeWithText("同意并进入").performClick()
        screen.onNodeWithContentDescription("定位并居中").performClick()
        screen.onNodeWithText("正在定位", substring = true).assertExists()
        fun send(provider: String, metres: Float, lat: Double) {
            screen.runOnIdle {
                shadow.simulateLocation(android.location.Location(provider).apply {
                    latitude = lat
                    longitude = 104.0665
                    accuracy = metres
                    time = System.currentTimeMillis()
                    elapsedRealtimeNanos = android.os.SystemClock.elapsedRealtimeNanos()
                })
            }
        }
        send("network", 220f, 30.55)
        screen.onNodeWithText("网络定位", substring = true).assertExists()
        send("gps", 5f, 30.5728)
        screen.onNodeWithText("30.57280", substring = true).assertExists()
        screen.waitForIdle()
        val bounds = requireNotNull(app.atlas.view).first
        val camera = World((bounds.west+bounds.east)/2, (bounds.north+bounds.south)/2).point()
        assertTrue(camera.distance(Point(30.5728,104.0665)) < 1.0)
        assertTrue(manager.allProviders.all { shadow.getLocationRequests(it).isEmpty() })
        assertNull(app.sessions.fix)
    }

    @Test fun coarseLocationResumesAfterSettingsAndStopsOnTabChange() {
        val app = RuntimeEnvironment.getApplication() as TrailApp
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_COARSE_LOCATION)
        org.robolectric.Shadows.shadowOf(app).denyPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val activity = screen.activity
        val manager = activity.getSystemService(android.location.LocationManager::class.java)
        val shadow = org.robolectric.Shadows.shadowOf(manager)
        shadow.setLocationEnabled(false)
        screen.onNodeWithText("同意并进入").performClick()
        screen.onNodeWithContentDescription("定位并居中").performClick()
        screen.onNodeWithText("系统定位未开启", substring = true).assertExists()
        screen.onNodeWithText("确认").performClick()
        screen.runOnIdle {
            val parent = org.robolectric.Shadows.shadowOf(activity)
            val intent = parent.nextStartedActivityForResult.intent
            assertEquals(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS, intent.action)
            shadow.setLocationEnabled(true)
            shadow.setProviderEnabled("network", true)
            parent.receiveResult(intent, android.app.Activity.RESULT_CANCELED, null)
        }
        screen.onNodeWithText("正在定位", substring = true).assertExists()
        assertTrue(shadow.getLocationRequests("gps").isEmpty())
        assertEquals(1, shadow.getLocationRequests("network").size)
        screen.onNodeWithText("轨迹").performClick()
        screen.waitForIdle()
        assertTrue(manager.allProviders.all { shadow.getLocationRequests(it).isEmpty() })
    }

    @Test fun firstLaunchAndNavigation() {
        screen.onNodeWithText("欢迎使用轻迹").assertIsDisplayed()
        screen.onNodeWithText("同意并进入").performClick()
        screen.onNodeWithText("开始记录").assertExists()
        screen.onNodeWithText("轨迹").performClick()
        screen.onNodeWithText("导入 GPX").assertExists()
        screen.onNodeWithText("设置").performClick()
        screen.onNodeWithText("选择离线包").assertExists()
        screen.onNodeWithText("深色").performScrollTo().performClick()
        screen.onNodeWithText("地图").performClick()
        screen.onNodeWithText("图源 · 离线地图").assertExists()
    }

    @Test fun diskRecoveryAndLibraryLifecycle() {
        val context = RuntimeEnvironment.getApplication()
        ShadowStatFs.registerStats(context.filesDir, 500000, 300000, 300000)
        val first = Point(31.0, 122.0, 21.0, 5000L)
        val second = Point(31.001, 122.0, null, 6000L)
        Library(context).use { db ->
            db.create("test", 5000L)
            db.mark("test", Waypoint("水源", first))
            db.append("test", Sample(first, true, 0.0), 5000L, 0, 0)
            db.append("test", Sample(second, true, 0.0), 6000L, 830, 1000)
        }
        Library(context).use { db ->
            val restored = requireNotNull(db.draft())
            assertEquals(listOf(listOf(first), listOf(second)), restored.segments)
            assertEquals("水源", restored.marks.single().name)
            val trail = Trail("测试", restored.segments, restored.marks)
            val entry = db.save(trail, "徒步", "", restored)
            assertNull(db.draft())
            assertEquals(1000L, entry.duration)
            assertEquals(830L, entry.active)
            assertThrows(IllegalStateException::class.java) { db.save(trail.copy(name = "重复"), "徒步", "", restored) }
            assertEquals(trail, db.open(entry))
            assertEquals(0.0, entry.metres, 0.0)
            db.edit(entry.copy(name = "山路"))
            val updated = db.list().single()
            assertEquals("山路", db.open(updated).name)
            db.delete(updated)
            assertTrue(db.list().isEmpty())
        }
    }

    @Test fun lowSpaceCannotOverwriteDraft() {
        val context = RuntimeEnvironment.getApplication()
        Library(context).use { db ->
            ShadowStatFs.registerStats(context.filesDir, 500000, 300000, 300000)
            db.create("old", 5000)
            ShadowStatFs.registerStats(context.filesDir, 500000, 100, 100)
            val error = assertThrows(IllegalStateException::class.java) { db.create("new", 7000) }
            assertTrue(error.message!!.contains("100 MB"))
            assertEquals("old", db.draft()!!.id)
        }
    }

    @Test fun mbtilesUsesInvertedTmsRows() {
        val app = RuntimeEnvironment.getApplication() as TrailApp
        val file = File(app.filesDir, "region.mbtiles")
        val bytes = android.util.Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=",
            android.util.Base64.DEFAULT)
        SQLiteDatabase.openOrCreateDatabase(file, null).use {
            it.execSQL("CREATE TABLE metadata(name TEXT, value TEXT)")
            it.execSQL("INSERT INTO metadata VALUES('format','png')")
            it.execSQL("CREATE TABLE tiles(zoom_level INTEGER,tile_column INTEGER,tile_row INTEGER,tile_data BLOB)")
            it.execSQL("INSERT INTO tiles VALUES(3,4,5,?)", arrayOf(bytes))
        }
        val atlas = app.atlas
        assertEquals(3, atlas.load()!!.zoom)
        assertNotNull(atlas.read(Tile(3,4,2)))
        assertNull(atlas.read(Tile(3,4,5)))
        atlas.delete("region.mbtiles")
        assertNull(atlas.load())
    }

    @Test fun independentSessionsAndStaleNotification() {
        val app = RuntimeEnvironment.getApplication() as TrailApp
        ShadowStatFs.registerStats(app.filesDir, 500000, 300000, 300000)
        screen.onNodeWithText("同意并进入").performClick()
        val sessions = app.sessions
        val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        fun until(condition: () -> Boolean) {
            screen.waitUntil(5000) {
                looper.idleFor(50, java.util.concurrent.TimeUnit.MILLISECONDS)
                check(sessions.error == null) { sessions.error.orEmpty() }
                condition()
            }
        }
        until { sessions.ready }
        val line = listOf(Point(31.0, 122.0), Point(31.001, 122.0))
        val reference = app.library.save(Trail("参考线", listOf(line)), "徒步", "")
        screen.runOnIdle {
            sessions.follow(Route(reference, line))
            sessions.record()
        }
        until { sessions.recording && sessions.route != null }
        val id = sessions.draft!!.id
        fun supply(point: Point) {
            val now = android.os.SystemClock.elapsedRealtime()
            sessions.locate(Fix(point.copy(utc = System.currentTimeMillis()), now, 5f))
        }
        screen.runOnIdle { supply(line.first()) }
        until { sessions.draft!!.segments.size == 1 }
        screen.runOnIdle { sessions.pause(id, true) }
        until { sessions.paused }
        val beforeActive = sessions.activeMillis()
        val beforeTotal = sessions.totalMillis()
        looper.idleFor(3000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(beforeActive, sessions.activeMillis())
        assertTrue(sessions.totalMillis() >= beforeTotal + 3000)
        screen.runOnIdle { supply(Point(31.0, 122.002)) }
        until { sessions.guidance.state == Guidance.FAR }
        assertEquals(1, sessions.draft!!.segments.single().size)
        screen.runOnIdle {
            sessions.stopRoute()
            sessions.pause(id, false)
            sessions.finish("previous-session")
        }
        until { !sessions.paused && sessions.route == null }
        assertTrue(sessions.recording)
        screen.runOnIdle { supply(line.last()) }
        until { sessions.draft!!.segments.size == 2 }
        screen.runOnIdle { sessions.finish(id) }
        until { !sessions.active }
        assertEquals(sessions.draft!!.total, app.library.draft()!!.total)
        assertEquals(2, app.library.draft()!!.segments.size)
        assertEquals(line, app.library.open(reference).segments.single())
    }
}
