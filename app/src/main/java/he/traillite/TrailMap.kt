package he.traillite

import androidx.compose.foundation.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.*
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlin.math.*

private class Places(context: android.content.Context, regional: Boolean) {
    private val cities = context.resources.openRawResource(if (regional) R.raw.regional_places else R.raw.places).bufferedReader().useLines { lines ->
        lines.map {
            val (x, y, title) = it.split('\t')
            World(x.toDouble(), y.toDouble()) to title
        }.toList()
    }

    fun paint(canvas: android.graphics.Canvas, center: World, span: Double, dp: Float, dark: Boolean) {
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 12 * dp
            textAlign = android.graphics.Paint.Align.CENTER
        }
        val ink = if (dark) 0xFFFFFFFF.toInt() else 0xFF31594F.toInt()
        val halo = if (dark) 0xCC213C32.toInt() else 0xDDFAFFF5.toInt()
        val occupied = mutableListOf<android.graphics.RectF>()
        val width = canvas.clipBounds.width()
        val height = canvas.clipBounds.height()
        for ((loc, title) in cities) {
            val x = width/2 + (Math.IEEEremainder(loc.x - center.x, 1.0) * span).toFloat()
            val y = height/2 + ((loc.y - center.y) * span).toFloat()
            if (x < 22*dp || x > width-22*dp || y < 22*dp || y > height-45*dp) continue
            val r = paint.measureText(title)/2 + 15*dp
            val bounds = android.graphics.RectF(x-r,y-12*dp,x+r,y+33*dp)
            if (occupied.any { android.graphics.RectF.intersects(it,bounds) }) continue
            occupied += bounds
            paint.color = halo
            paint.style = android.graphics.Paint.Style.STROKE
            paint.strokeWidth = 3*dp
            canvas.drawText(title,x,y+17*dp,paint)
            canvas.drawCircle(x,y,3*dp,paint)
            paint.style = android.graphics.Paint.Style.FILL
            paint.color = ink
            canvas.drawCircle(x,y,2.5f*dp,paint)
            canvas.drawText(title,x,y+17*dp,paint)
        }
    }
}

private fun fit(parts: List<Segment>): Pair<World, Int> {
    val origin = parts.first().first().world().x
    var left = Double.POSITIVE_INFINITY
    var right = Double.NEGATIVE_INFINITY
    var top = 1.0
    var bottom = 0.0
    for (part in parts) for (pt in part) {
        val w = pt.world()
        val x = origin + Math.IEEEremainder(w.x - origin, 1.0)
        left = min(left, x)
        right = max(right, x)
        top = min(top, w.y)
        bottom = max(bottom, w.y)
    }
    val span = max(right - left, bottom - top)
    return World((left+right)/2, (top+bottom)/2) to
        floor(log2(0.72 / max(0.00001, span))).toInt().coerceIn(0, 16)
}

@Composable
fun TrailMap(
    modifier: Modifier, lines: List<Segment>, reference: Segment? = null, fix: Fix? = null,
    region: Region? = null, focus: Any? = null, locate: (() -> Unit)? = null, old: Boolean = false,
    marks: List<Waypoint> = emptyList(), requestId: Int = 0
) {
    val app = LocalContext.current.applicationContext as TrailApp
    val atlas = app.atlas
    fun preferredZoom(position: Fix): Int {
        if (atlas.sources.source == MapSource.LOCAL && atlas.packages.isEmpty() &&
            reference == null && lines.isEmpty() && position.point.lat in 9.0..55.0 && position.point.lon in 68.0..140.0)
            return 10
        return position.mapZoom()
    }
    val base = remember(focus, region) {
        when {
            reference != null -> fit(listOf(reference))
            lines.isNotEmpty() -> fit(lines)
            fix != null -> fix.point.world() to preferredZoom(fix)
            region != null -> region.center.world() to region.zoom
            else -> Point(34.0, 108.0).world() to 6
        }
    }
    var center by remember(base) { mutableStateOf(base.first) }
    var z by remember(base) { mutableIntStateOf(base.second) }
    var following by remember(focus) { mutableStateOf(locate != null && reference == null) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val side = with(LocalDensity.current) { 256.dp.toPx() }
    var previousRequest by remember { mutableIntStateOf(requestId) }
    var autoZoom by remember(focus) { mutableStateOf(true) }
    LaunchedEffect(requestId) {
        if (previousRequest != requestId) {
            previousRequest = requestId
            following = true
            autoZoom = true
        }
    }
    // Opening a GPX file must never send its location to an online provider.
    val local = remember { Selection(MapSource.LOCAL) }
    val selection = if (locate == null) local else atlas.sources.current
    val source = selection.source
    val limits = source.levels
    if (source.provider == Provider.AMAP && locate != null) {
        SideEffect { atlas.view = null }
        NativeMap(modifier, selection, center.point(), z.coerceIn(limits), lines, reference, marks, fix, old,
            following, { following = it }, locate, requestId) { point, zoom ->
            center = point.world()
            z = zoom
        }
        return
    }
    LaunchedEffect(selection) { z = z.coerceIn(limits) }
    val n = 1 shl z
    val span = side.toDouble() * n
    val projection = remember(source) { DisplayProjection(source) }
    val display = projection.camera(center)
    val left = display.x * n - size.width * 0.5 / side
    val top = display.y * n - size.height * 0.5 / side
    val col = floor(left).toInt()
    val row = floor(top).toInt()
    val endCol = ceil(left + size.width / side).toInt()
    val endRow = ceil(top + size.height / side).toInt()
    val packages = atlas.packages
    val online = source != MapSource.LOCAL
    val showRegion = !online && z in 6..10 && size != IntSize.Zero
    val regional by key(showRegion) {
        val cols = floor(left*128/n).toInt() until ceil((left+size.width/side)*128/n).toInt()
        val rows = floor(top*128/n).toInt() until ceil((top+size.height/side)*128/n).toInt()
        val sampled = z == 6
        produceState<Map<Tile, ImageBitmap>>(emptyMap(), sampled, cols, rows) {
            if (showRegion) value = withContext(Dispatchers.IO) {
                atlas.regional.visible(cols, rows, sampled)
            }
        }
    }
    val places by produceState<Places?>(null, app, showRegion) {
        value = withContext(Dispatchers.IO) { Places(app, showRegion) }
    }
    val overview = if (z <= 5) ImageBitmap.imageResource(R.drawable.overview) else null
    if (locate != null && size != IntSize.Zero) SideEffect {
        atlas.view = if (source.community) null else Coverage(left/n, top/n, (left + size.width / side)/n, (top + size.height / side)/n) to z
    }
    var retry by remember(selection) { mutableIntStateOf(0) }
    var warning by remember(selection) { mutableStateOf<String?>(null) }
    var fetching by remember(selection) { mutableStateOf(false) }
    val bitmaps by key(selection) {
        produceState<Map<Tile, Rendered>>(emptyMap(), region, packages, z, col, row, endCol, endRow, retry) {
            warning = null
            fetching = online
            val level = z
            val keys = (col until endCol).flatMap { x ->
                (max(0, row) until min(1 shl level, endRow)).map { y -> Tile(level, x, y) }
            }
            if (!online) {
                value = withContext(Dispatchers.IO) {
                    keys.mapNotNull { key -> atlas.read(key, region?.key)?.let { key to it } }.toMap()
                }
                return@produceState
            }
            if (level !in limits || keys.isEmpty()) return@produceState
            value = value.filterKeys { it in keys }
            delay(350)
            val results = mutableMapOf<Tile, Rendered?>()
            val job = coroutineContext.job
            fun active() = job.isActive && selection === atlas.sources.current
            for (tile in keys) {
                if (!active()) return@produceState
                if (tile in value) continue
                val normalized = tile.normalized()
                if (!results.containsKey(normalized)) {
                    try {
                        results[normalized] = withContext(Dispatchers.IO) {
                            if (!active()) null
                            else if (source.community) atlas.network.community.get(source, tile, ::active)
                            else if (source.provider == Provider.TDT) atlas.network.tianditu.get(selection, tile, ::active)
                            else atlas.network.get(tile)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        warning = (e as? TileFailure)?.hint ?: "地图加载失败，请检查网络"
                        break
                    }
                }
                if (!active()) return@produceState
                results[normalized]?.let { value = value + (tile to it) }
            }
            if (value.size < keys.size && warning == null) warning = "部分底图未加载"
            fetching = false
        }
    }
    LaunchedEffect(following, fix, base, selection, autoZoom, lines.isEmpty()) {
        if (following && fix != null && (!old || android.os.SystemClock.elapsedRealtime() - fix.at <= 120_000)) {
            center = fix.point.world()
            if (autoZoom) z = preferredZoom(fix).coerceIn(limits)
        }
    }
    val grid = MaterialTheme.colorScheme.outlineVariant
    val bg = MaterialTheme.colorScheme.surfaceVariant
    val ink = MaterialTheme.colorScheme.primary
    val stale = MaterialTheme.colorScheme.outline
    val track = Color(0xFFEE6B32)
    val metresPerPixel = 40075016.69 * cos(Math.toRadians(center.point().lat)) / span
    val maximum = metresPerPixel * side * .32
    val unit = 10.0.pow(floor(log10(maximum)))
    val scale = (unit * when { maximum >= 5*unit -> 5; maximum >= 2*unit -> 2; else -> 1 }).coerceAtLeast(1.0)
    Box(modifier.clip(RoundedCornerShape(20.dp)).onSizeChanged { size = it }) {
        Canvas(Modifier.fillMaxSize().pointerInput(side, base, selection) {
            var factor = 1f
            detectTransformGestures { _, pan, zoom, _ ->
                following = false
                val pixels = side.toDouble() * (1 shl z)
                val view = projection.camera(center)
                val shift = view.x - pan.x / pixels
                center = projection.unproject(World(shift - floor(shift), (view.y - pan.y / pixels).coerceIn(0.0, 1.0)))
                factor *= zoom
                if (factor > 1.5 || factor < 0.66) {
                    z = (z + if (factor > 1) 1 else -1).coerceIn(limits)
                    factor = 1f
                }
            }
        }) {
            drawRect(bg)
            val w = this.size.width
            val h = this.size.height
            for (i in 0..ceil(w/side*3).toInt()) {
                val x = ((i - left*3 % 1) * side / 3).toFloat()
                drawLine(grid, Offset(x,0f), Offset(x,h))
            }
            for (i in 0..ceil(h/side*3).toInt()) {
                val y = ((i - top*3 % 1) * side / 3).toFloat()
                drawLine(grid, Offset(0f,y), Offset(w,y))
            }
            if (overview != null) {
                val offsetY = (-top * side).roundToInt()
                for (world in floor(left / n).toInt()..floor((left + w/side)/n).toInt()) {
                    drawImage(overview, dstOffset = IntOffset(((world*n-left)*side).roundToInt(), offsetY),
                        dstSize = IntSize(span.roundToInt(), span.roundToInt()))
                }
            }
            regional.forEach { (tile, bitmap) ->
                val extent = ceil(span / 128).toInt()
                drawImage(bitmap, dstOffset = IntOffset(((tile.x/128.0-left/n)*span).roundToInt(),
                    ((tile.y/128.0-top/n)*span).roundToInt()), dstSize = IntSize(extent,extent))
            }
            if (overview != null || regional.isNotEmpty()) {
                val dark = bg.luminance() < .4f
                if (dark) drawRect(Color(0xAB142E2C))
                drawIntoCanvas { places?.paint(it.nativeCanvas, center, span, density, dark) }
            }
            bitmaps.forEach { (tile, rendered) ->
                if (tile.z == z) {
                    val dst = IntOffset(((tile.x-left)*side).roundToInt(), ((tile.y-top)*side).roundToInt())
                    val extent = IntSize(ceil(side).toInt(), ceil(side).toInt())
                    drawImage(rendered.bitmap, dstOffset = dst, dstSize = extent)
                    rendered.annotations?.let { drawImage(it, dstOffset = dst, dstSize = extent) }
                }
            }
            fun pos(p: Point): Offset {
                val world = projection.world(p)
                return Offset(w/2 + (Math.IEEEremainder(world.x-display.x, 1.0)*span).toFloat(),
                    h/2 + ((world.y-display.y)*span).toFloat())
            }
            fun line(part: Segment, dashed: Boolean) {
                val path = Path()
                var last: Offset? = null
                for (p in part) {
                    val a = pos(p)
                    val prev = last
                    if (prev == null || abs(a.x - prev.x) > span / 2) path.moveTo(a.x, a.y)
                    else if ((a-prev).getDistance() < 1f) continue
                    else path.lineTo(a.x, a.y)
                    last = a
                }
                val dash = if (dashed) PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(), 6.dp.toPx())) else null
                drawPath(path, Color.White.copy(alpha = .85f),
                    style = Stroke(7.dp.toPx(), cap = StrokeCap.Round, pathEffect = dash))
                drawPath(path, if (dashed) Color(0xFF366BD6) else track,
                    style = Stroke(4.dp.toPx(), cap = StrokeCap.Round, pathEffect = dash))
                drawCircle(Color.White, 8.dp.toPx(), pos(part.first()))
                drawCircle(Color(0xFF00865C), 6.dp.toPx(), pos(part.first()))
                if (part.size > 1) {
                    drawCircle(Color.White, 6.dp.toPx(), pos(part.last()))
                    drawCircle(Color(0xFFBF3824), 4.dp.toPx(), pos(part.last()))
                }
            }
            reference?.let { line(it, true) }
            lines.forEach { line(it, false) }
            for (mark in marks) {
                val anchor = pos(mark.point)
                drawCircle(Color.White, 7.dp.toPx(), anchor)
                drawCircle(Color(0xFF764AAF), 5.dp.toPx(), anchor)
            }
            fix?.let {
                val a = pos(it.point)
                val c = if (old) stale else Color(0xFF2765DC)
                drawCircle(c.copy(alpha = .16f), (it.accuracy/metresPerPixel).toFloat(), a)
                drawCircle(Color.White, 9.dp.toPx(), a)
                drawCircle(c, 6.dp.toPx(), a)
            }
        }
        val credits = bitmaps.values.map { it.credit }.filter { it.isNotBlank() }.distinct()
        val osm = OSM_CREDIT in credits
        val desc = when {
            old -> "位置已过期"
            fetching && bitmaps.isEmpty() -> "加载中"
            (source.community || source.provider == Provider.TDT) && bitmaps.isNotEmpty() -> source.title
            bitmaps.isNotEmpty() -> if (osm) "在线地图 / 缓存" else "离线地图"
            regional.isNotEmpty() -> "道路概览"
            overview != null -> "地理概览"
            else -> "此范围无底图"
        }
        Surface(Modifier.padding(12.dp).align(Alignment.TopStart), shape = RoundedCornerShape(12.dp), shadowElevation = 2.dp) {
            Row(Modifier.padding(10.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(7.dp)) { drawCircle(if (old || bitmaps.isEmpty() && overview == null && regional.isEmpty()) track else ink) }
                Text("  $desc  ·  $z 级", style = MaterialTheme.typography.labelMedium)
            }
        }
        if (locate != null && size.height > 280 * LocalDensity.current.density) Surface(Modifier.align(Alignment.TopEnd).padding(12.dp),
            shape = androidx.compose.foundation.shape.CircleShape, shadowElevation = 2.dp) {
            Canvas(Modifier.size(42.dp).semantics { contentDescription = "地图上方为北" }) {
                val x = this.center.x
                val y = this.center.y
                val r = 13.dp.toPx()
                for (sign in listOf(-1,1)) drawPath(Path().apply {
                    moveTo(x, y + sign*r)
                    lineTo(x-r*.37f,y)
                    lineTo(x+r*.37f,y)
                    close()
                }, if (sign < 0) Color(0xFFE45834) else stale)
            }
        }
        Surface(Modifier.align(Alignment.CenterEnd).padding(10.dp),
            shadowElevation = 3.dp, shape = RoundedCornerShape(16.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                IconButton({ autoZoom = false; z = min(z+1, limits.last) }, enabled = z < limits.last) { Icon(Icons.Default.Add, "放大地图") }
                HorizontalDivider(Modifier.width(24.dp))
                IconButton({ autoZoom = false; z = max(z-1, limits.first) }, enabled = z > limits.first) {
                    Canvas(Modifier.size(18.dp).semantics { contentDescription = "缩小地图" }) {
                        drawLine(ink, Offset(0f,this.center.y), Offset(this.size.width,this.center.y), 2.dp.toPx())
                    }
                }
                if (locate != null) {
                    HorizontalDivider(Modifier.width(24.dp))
                    IconButton(onClick = locate) { Icon(Icons.Default.LocationOn, "定位并居中", tint = if (following) ink else stale) }
                }
            }
        }
        if (warning != null) {
            Surface(Modifier.align(Alignment.BottomCenter).padding(bottom = 52.dp).padding(horizontal = 10.dp),
                color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(12.dp)) {
                Row(Modifier.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(warning.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                    TextButton({ retry++ }) { Text("重试") }
                    TextButton({
                        atlas.sources.select(MapSource.LOCAL)
                        if (packages.isEmpty()) z = min(z, 10)
                    }) { Text("转离线") }
                }
            }
        } else if (!online && locate != null && bitmaps.isEmpty() && z > 10 &&
            center.x in 88.0/128..114.0/128 && center.y in 40.0/128..61.0/128) {
            FilledTonalButton({ following = false; z = 10 },
                Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = 48.dp)) {
                Text("查看道路概览")
            }
        }
        val uriHandler = LocalUriHandler.current
        Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.SpaceBetween) {
            Surface(shape = RoundedCornerShape(8.dp)) {
                Column(Modifier.padding(6.dp)) {
                    HorizontalDivider(Modifier.width(with(LocalDensity.current) { (scale / metresPerPixel).toFloat().toDp() }), color = ink)
                    Text(if (scale < 1000) scale.toInt().toString() + " m" else (scale/1000).toInt().toString() + " km",
                        style = MaterialTheme.typography.labelSmall)
                }
            }
            val source = credits.joinToString(" · ").ifBlank { if (overview != null || regional.isNotEmpty()) "Natural Earth" else "" }
            if (source.isNotEmpty()) Surface(shape = RoundedCornerShape(6.dp),
                modifier = Modifier.padding(start = 4.dp).clickable(enabled = osm) {
                    runCatching { uriHandler.openUri("https://www.openstreetmap.org/copyright") }
                }) {
                Text(source, Modifier.padding(5.dp, 2.dp), fontSize = 11.sp, lineHeight = 13.sp)
            }
        }
    }
}
