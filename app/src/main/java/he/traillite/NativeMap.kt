package he.traillite

import android.content.Context
import androidx.core.graphics.createBitmap
import android.graphics.Paint
import android.view.MotionEvent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.amap.api.maps.*
import com.amap.api.maps.model.*
import kotlinx.coroutines.*
import kotlin.math.roundToInt

// Invert only a dragged camera centre for switching back to a WGS84 renderer.
// Never apply this approximation to stored fixes, tracks, guidance or exported GPX.
internal fun cameraGps(target: Point, project: (Point) -> Point): Point {
    var guess = target
    repeat(4) {
        val mapped = project(guess)
        if (mapped.distance(target) < 0.25) return guess
        guess = Point(guess.lat + target.lat - mapped.lat, guess.lon + target.lon - mapped.lon)
    }
    return guess
}

private class ProjectionCache(private val context: Context) {
    private val cache = android.util.LruCache<Point, LatLng>(12000)
    fun project(p: Point): LatLng {
        cache.get(p)?.let { return it }
        val raw = LatLng(p.lat, p.lon)
        val result = if (CoordinateConverter.isAMapDataAvailable(p.lat, p.lon)) {
            requireNotNull(CoordinateConverter(context).from(CoordinateConverter.CoordType.GPS).coord(raw).convert())
        } else raw
        cache.put(p, result)
        return result
    }
}

private fun dot(color: Int, dp: Float): BitmapDescriptor {
    val radius = 8 * dp
    val side = (radius * 2).roundToInt()
    val bitmap = createBitmap(side, side)
    val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    android.graphics.Canvas(bitmap).apply {
        brush.color = android.graphics.Color.WHITE
        drawCircle(radius, radius, radius, brush)
        brush.color = color
        drawCircle(radius, radius, 6 * dp, brush)
    }
    return BitmapDescriptorFactory.fromBitmap(bitmap)
}

private inline fun sdkCall(fail: () -> Unit, body: () -> Unit) {
    try { body() }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { fail() }
    catch (_: LinkageError) { fail() }
}

@Composable
fun NativeMap(modifier: Modifier, selection: Selection, center: Point, zoom: Int, lines: List<Segment>,
              reference: Segment?, marks: List<Waypoint>, fix: Fix?, old: Boolean, following: Boolean,
              follow: (Boolean) -> Unit, locate: () -> Unit, recenter: Int, moved: (Point, Int) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val app = context.applicationContext as TrailApp
    val source = selection.source
    var attempt by remember(selection) { mutableIntStateOf(0) }
    val notifyMove by rememberUpdatedState(moved)
    val notifyFollow by rememberUpdatedState(follow)
    val projection = remember { ProjectionCache(app) }
    var handled by remember { mutableIntStateOf(0) }
    key(selection, attempt) {
        var current by remember { mutableStateOf<TextureMapView?>(null) }
        var loaded by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        val fail = { error = "高德加载失败，请检查设备和 Key" }
        DisposableEffect(owner) {
            var view: TextureMapView? = null
            var live = true
            val observer = LifecycleEventObserver { _, event ->
                sdkCall(fail) {
                    if (event == Lifecycle.Event.ON_RESUME) view?.onResume()
                    if (event == Lifecycle.Event.ON_PAUSE) view?.onPause()
                }
            }
            sdkCall(fail) {
                check(selection.token.isNotEmpty() && app.atlas.sources.permitted(Provider.AMAP))
                MapsInitializer.updatePrivacyShow(app, true, true)
                MapsInitializer.updatePrivacyAgree(app, true)
                MapsInitializer.setApiKey(selection.token)
                MapsInitializer.setProtocol(MapsInitializer.HTTPS)
                MapsInitializer.setNetWorkEnable(true)
                val type = if (source == MapSource.SATELLITE) AMap.MAP_TYPE_SATELLITE else AMap.MAP_TYPE_NORMAL
                val options = AMapOptions().mapType(type).rotateGesturesEnabled(false).tiltGesturesEnabled(false)
                    .scaleControlsEnabled(true).zoomControlsEnabled(true)
                    .camera(CameraPosition(projection.project(center), zoom.toFloat(), 0f, 0f))
                val widget = TextureMapView(context, options)
                view = widget
                widget.onCreate(null)
                val map = requireNotNull(widget.map)
                map.mapType = type
                map.setMaxZoomLevel(source.levels.last.toFloat())
                map.setOnMapLoadedListener { if (live) loaded = true }
                map.setOnMapTouchListener { event ->
                    if (live && event.actionMasked == MotionEvent.ACTION_MOVE) notifyFollow(false)
                }
                map.setOnCameraChangeListener(object : AMap.OnCameraChangeListener {
                    override fun onCameraChange(camera: CameraPosition) = Unit
                    override fun onCameraChangeFinish(camera: CameraPosition) {
                        if (!live || app.atlas.sources.current !== selection) return
                        sdkCall(fail) {
                            val target = Point(camera.target.latitude, camera.target.longitude)
                            val gps = cameraGps(target) { projection.project(it).let { ll -> Point(ll.latitude, ll.longitude) } }
                            notifyMove(gps, camera.zoom.roundToInt())
                        }
                    }
                })
                owner.lifecycle.addObserver(observer)
                current = widget
            }
            onDispose {
                live = false
                owner.lifecycle.removeObserver(observer)
                sdkCall({}) { view?.onPause() }
                sdkCall({}) { view?.onDestroy() }
                sdkCall({}) {
                    MapsInitializer.setNetWorkEnable(false)
                    if (!app.atlas.sources.permitted(Provider.AMAP)) MapsInitializer.updatePrivacyAgree(app, false)
                }
            }
        }
        LaunchedEffect(loaded) {
            if (!loaded) {
                delay(15000)
                if (!loaded && error == null) error = "请检查网络、Key、包名和签名"
            }
        }
        Box(modifier.clip(RoundedCornerShape(20.dp))) {
            current?.let { widget ->
                AndroidView(factory = { widget }, modifier = Modifier.fillMaxSize())
                val map = widget.map
                val dp = context.resources.displayMetrics.density
                LaunchedEffect(following, fix, recenter, loaded) {
                    if (following && fix != null && (!old || android.os.SystemClock.elapsedRealtime() - fix.at <= 120_000)) sdkCall(fail) {
                        val level = if (zoom < 10 || recenter != handled) fix.mapZoom() else zoom
                        if (!old && fix.accuracy <= 120f) handled = recenter
                        map.moveCamera(CameraUpdateFactory.newLatLngZoom(projection.project(fix.point), level.toFloat()))
                    }
                }
                LaunchedEffect(lines, reference, marks, fix, old, loaded) {
                    sdkCall(fail) {
                        val parts = listOfNotNull(reference) + lines
                        val (paths, pins) = withContext(Dispatchers.Default) {
                            fun convert(point: Point): LatLng {
                                ensureActive()
                                return projection.project(point)
                            }
                            parts.map { it.map(::convert) } to marks.map { convert(it.point) }
                        }
                        map.clear()
                        val icons = mutableMapOf<Int, BitmapDescriptor>()
                        fun pin(point: LatLng, color: Int, z: Float) {
                            map.addMarker(MarkerOptions().position(point).anchor(.5f,.5f).zIndex(z)
                                .icon(icons.getOrPut(color) { dot(color, dp) }))
                        }
                        paths.forEachIndexed { index, path ->
                            if (path.isEmpty()) return@forEachIndexed
                            val route = reference != null && index == 0
                            if (path.size > 1) {
                                map.addPolyline(PolylineOptions().addAll(path).width(7 * dp).color(-1).setDottedLine(route))
                                map.addPolyline(PolylineOptions().addAll(path).width(4 * dp).setDottedLine(route)
                                    .color(if (route) 0xff366bd6.toInt() else 0xffee6b32.toInt()))
                                pin(path.last(), 0xffbf3824.toInt(), 1f)
                            }
                            pin(path.first(), 0xff00865c.toInt(), 1f)
                        }
                        pins.forEach { pin(it, 0xff764aaf.toInt(), 2f) }
                        fix?.let {
                            val ll = projection.project(it.point)
                            map.addCircle(CircleOptions().center(ll).radius(it.accuracy.toDouble())
                                .strokeWidth(0f).fillColor(0x252765dc))
                            pin(ll, if (old) 0xff777777.toInt() else 0xff2765dc.toInt(), 3f)
                        }
                    }
                }
            }
            FilledTonalIconButton(locate,
                Modifier.align(Alignment.CenterStart).padding(8.dp)) {
                Icon(Icons.Default.LocationOn, "定位并居中")
            }
            if (error != null) FilledTonalButton({ attempt++ }, Modifier.align(Alignment.TopCenter).padding(8.dp)) {
                Text(error + " · 重试")
            } else if (!loaded || old) Surface(Modifier.padding(10.dp), shape = MaterialTheme.shapes.medium) {
                Text(if (old) "位置已过期" else "正在加载高德地图", Modifier.padding(8.dp))
            }
        }
    }
}
