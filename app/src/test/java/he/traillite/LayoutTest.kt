package he.traillite

import android.graphics.Bitmap
import androidx.core.view.drawToBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LayoutTest {
    @get:Rule val screen = createAndroidComposeRule<MainActivity>()

    private fun capture(name: String, dialog: Boolean = false) {
        screen.waitForIdle()
        screen.runOnIdle {
            val view = if (dialog) requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog().window).decorView
                else screen.activity.window.decorView
            val bitmap = view.drawToBitmap()
            val dir = File("build/reports/screens").apply { mkdirs() }
            File(dir, "$name.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
    }

    @Test fun chooseAndCancelOnlineProviders() {
        val app = RuntimeEnvironment.getApplication() as TrailApp
        screen.onNodeWithText("同意并进入").performClick()
        screen.onNodeWithText("图源 · 离线地图").performClick()
        screen.onNodeWithText("街道").assertIsDisplayed()
        screen.onNodeWithText("混合").assertIsDisplayed()
        screen.onNodeWithText("社区地图").assertIsDisplayed()
        screen.onNodeWithText("高德卫星").assertDoesNotExist()
        capture("06-sources", dialog = true)
        screen.onNodeWithText("卫星").performClick()
        screen.onNodeWithText("输入 32 位 Key").assertDoesNotExist()
        screen.onNodeWithText("返回").performClick()
        Assert.assertFalse(app.atlas.online)
        screen.onNodeWithText("更多 · 已有 Key 的图源").performClick()
        screen.onNodeWithText("高德卫星").performScrollTo().assertIsDisplayed()
        screen.onNodeWithText("影像").performScrollTo().assertIsDisplayed()
        screen.onNodeWithText("地形").performClick()
        screen.onNodeWithText("同意并切换").performClick()
        screen.onNodeWithText("请填写 32 位有效 Key").assertExists()
        screen.onNodeWithText("返回").performClick()
        screen.onNodeWithText("高德地图").performScrollTo().performClick()
        screen.onNodeWithText("申请高德 Key").assertExists()
        screen.onNodeWithText("返回").performClick()
        screen.onNodeWithText("OpenStreetMap").performScrollTo().performClick()
        screen.onNodeWithText("同意并切换").performClick()
        screen.onNodeWithText("图源 · OpenStreetMap").performClick()
        screen.onNodeWithText("离线地图").performClick()
        screen.onNodeWithText("图源 · 离线地图").assertIsDisplayed()
        Assert.assertFalse(app.atlas.online)
    }

    @Test fun retryAfterTimeoutDisplaysNewPosition() {
        val app = RuntimeEnvironment.getApplication() as TrailApp
        org.robolectric.Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.ACCESS_COARSE_LOCATION, android.Manifest.permission.ACCESS_FINE_LOCATION)
        val manager = screen.activity.getSystemService(android.location.LocationManager::class.java)
        val shadow = org.robolectric.Shadows.shadowOf(manager)
        shadow.setLocationEnabled(true)
        shadow.setProviderEnabled("gps", true)
        screen.onNodeWithText("同意并进入").performClick()
        screen.onNodeWithContentDescription("定位并居中").performClick()
        val loop = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        loop.idleFor(31, java.util.concurrent.TimeUnit.SECONDS)
        screen.onNodeWithText("重试定位").assertIsDisplayed().performClick()
        screen.runOnIdle {
            shadow.simulateLocation(android.location.Location("gps").apply {
                latitude = 30.5728
                longitude = 104.0665
                accuracy = 8f
                time = System.currentTimeMillis()
                elapsedRealtimeNanos = android.os.SystemClock.elapsedRealtimeNanos()
            })
        }
        screen.onNodeWithText("重试定位").assertDoesNotExist()
        screen.onNodeWithText("30.57280", substring = true).assertIsDisplayed()
        capture("07-location")
    }

    @Test fun walkthrough() {
        val app = RuntimeEnvironment.getApplication() as TrailApp
        val demo = File("../samples/walk.gpx").inputStream().use { Gpx.read(it).single() }
        app.library.save(demo.copy(name = "林间环线 · 模拟"), "徒步", "")
        screen.onNodeWithText("同意并进入").performClick()
        screen.onNodeWithText("开始记录").assertIsDisplayed()
        screen.waitUntil(8000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            screen.onAllNodesWithText("道路概览", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        capture("01-map")
        screen.onNodeWithText("轨迹").performClick()
        screen.onNodeWithText("搜索名称、类型或备注").assertExists()
        capture("02-tracks")
        screen.onNodeWithText("搜索名称、类型或备注").performTextInput("无结果")
        screen.onNodeWithText("没有匹配的轨迹，试试其他关键词。").assertExists()
        screen.onNodeWithContentDescription("清除搜索").performClick()
        screen.onNodeWithText("林间环线 · 模拟").performClick()
        screen.waitUntil(5000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            screen.onAllNodesWithText("轨迹详情").fetchSemanticsNodes().isNotEmpty()
        }
        screen.onNodeWithText("开始跟随").assertIsDisplayed()
        capture("03-detail")
        screen.onNodeWithText("设置").performClick()
        screen.onNodeWithText("切换图源 · 离线地图").assertIsDisplayed()
        capture("04-settings")
    }

    @Test fun darkOutdoorWorkflow() {
        val app = RuntimeEnvironment.getApplication() as TrailApp
        org.robolectric.shadows.ShadowStatFs.registerStats(app.filesDir, 500000, 300000, 300000)
        val s = app.sessions
        val loop = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        fun until(ok: () -> Boolean) {
            screen.waitUntil(8000) {
                loop.idleFor(25, java.util.concurrent.TimeUnit.MILLISECONDS)
                check(s.error == null) { s.error.orEmpty() }
                ok()
            }
        }
        val demo = File("../samples/waypoints.gpx").inputStream().use { Gpx.read(it).single() }
        val trail = demo.copy(name = "林间环线")
        val entry = app.library.save(trail, "徒步", "")
        screen.onNodeWithText("同意并进入").performClick()
        screen.onNodeWithText("设置").performClick()
        screen.onNodeWithText("深色").performScrollTo().performClick()
        screen.onNodeWithText("地图").performClick()
        until { s.ready }
        val line = trail.segments.single()
        screen.runOnIdle {
            s.follow(Route(entry, line, trail.marks))
            s.record()
        }
        until { s.recording && s.route != null }
        val start = android.os.SystemClock.elapsedRealtime()
        for ((index, point) in line.take(6).withIndex()) {
            loop.idleFor(2200, java.util.concurrent.TimeUnit.MILLISECONDS)
            val t = android.os.SystemClock.elapsedRealtime()
            screen.runOnIdle { s.locate(Fix(point, t, 4f, 1.2f)) }
            until { s.draft!!.segments.firstOrNull()?.size == index + 1 }
        }
        check(android.os.SystemClock.elapsedRealtime() > start)
        screen.onNodeWithText("暂停").assertIsDisplayed()
        screen.onNodeWithText("打点 · 0").performClick()
        screen.onNodeWithText("营地").performClick()
        screen.onNodeWithText("保存航点").performClick()
        until { s.draft!!.marks.size == 1 }
        capture("05-follow-dark")
        screen.onNodeWithText("退出跟随").performClick()
        until { s.route == null }
        screen.onNodeWithText("结束").performClick()
        screen.onNodeWithText("确认").performClick()
        until { !s.recording }
        screen.onNodeWithText("保存").performClick()
        screen.onAllNodesWithText("保存").onLast().performClick()
        until { s.draft == null }
        val saved = app.library.list().single { !it.imported }
        Assert.assertTrue(requireNotNull(saved.duration) >= requireNotNull(saved.active))
        val actual = app.library.open(saved)
        Assert.assertEquals("营地", actual.marks.single().name)
        Assert.assertEquals(line.take(6), actual.segments.single())
        Assert.assertEquals(trail, app.library.open(entry))
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h568dp-xhdpi")
    fun smallDevice() {
        screen.onNodeWithText("同意并进入").performClick()
        screen.onNodeWithText("开始记录").assertIsDisplayed()
        screen.onNodeWithContentDescription("定位并居中").assertIsDisplayed()
        screen.onNodeWithText("设置").performClick()
        screen.onNodeWithText("选择离线包").assertIsDisplayed()
        screen.onNodeWithText("切换图源 · 离线地图").assertIsDisplayed()
    }
}
