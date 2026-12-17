package he.traillite

import androidx.compose.foundation.Canvas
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

private fun fit(parts: List<Segment>): Pair<World, Int> {
    var left = 1.0
    var right = 0.0
    var top = 1.0
    var bottom = 0.0
    for (part in parts) for (pt in part) {
        val w = pt.world()
        left = min(left, w.x)
        right = max(right, w.x)
        top = min(top, w.y)
        bottom = max(bottom, w.y)
    }
    val span = max(right - left, bottom - top)
    return World((left+right)/2, (top+bottom)/2) to
        floor(log2(0.60 / max(0.00001, span))).toInt().coerceIn(0, 16)
}

@Composable
fun TrailMap(
    modifier: Modifier, lines: List<Segment>, reference: Segment? = null, fix: Fix? = null,
    region: Region? = null, focus: Any? = null, locate: (() -> Unit)? = null, old: Boolean = false
) {
    val app = LocalContext.current.applicationContext as TrailApp
    val base = remember(focus, region) {
        when {
            reference != null -> fit(listOf(reference))
            lines.isNotEmpty() -> fit(lines)
            fix != null -> fix.point.world() to 15
            region != null -> region.center.world() to region.zoom
            else -> World(0.5, 0.5) to 1
        }
    }
    var center by remember(base) { mutableStateOf(base.first) }
    var z by remember(base) { mutableIntStateOf(base.second) }
    var following by remember(focus) { mutableStateOf(locate != null && reference == null) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val side = with(LocalDensity.current) { 256.dp.toPx() }
    val n = 1 shl z
    val span = side.toDouble() * n
    val left = center.x * n - size.width * 0.5 / side
    val top = center.y * n - size.height * 0.5 / side
    val col = floor(left).toInt()
    val row = floor(top).toInt()
    val bitmaps by produceState<Map<Tile, ImageBitmap>>(emptyMap(), region, z, col, row, size) {
        value = emptyMap()
        if (region != null && size != IntSize.Zero) {
            val level = z
            value = withContext(Dispatchers.IO) {
                buildMap {
                    for (x in col..col+ceil(size.width / side).toInt())
                        for (y in row..row+ceil(size.height / side).toInt()) {
                            ensureActive()
                            val key = Tile(level, x, y)
                            runCatching { app.atlas.read(key) }.getOrNull()?.let { put(key, it) }
                        }
                }
            }
        }
    }
    LaunchedEffect(following, fix, base) {
        if (following && fix != null) {
            center = fix.point.world()
            if (z < 10) z = 15
        }
    }
    val grid = MaterialTheme.colorScheme.outlineVariant
    val bg = MaterialTheme.colorScheme.surfaceVariant
    val ink = MaterialTheme.colorScheme.primary
    val stale = MaterialTheme.colorScheme.outline
    val track = Color(0xFFEE6B32)
    val metresPerPixel = 40075016.69 * cos(Math.toRadians(center.point().lat)) / span
    val scale = (metresPerPixel * side * 0.3).roundToInt().coerceAtLeast(1)
    Box(modifier.onSizeChanged { size = it }) {
        Canvas(Modifier.fillMaxSize().pointerInput(side, base) {
            var factor = 1f
            detectTransformGestures { _, pan, zoom, _ ->
                following = false
                val pixels = side.toDouble() * (1 shl z)
                center = World(center.x - pan.x / pixels, (center.y - pan.y / pixels).coerceIn(0.0, 1.0))
                factor *= zoom
                if (factor > 1.5 || factor < 0.66) {
                    z = (z + if (factor > 1) 1 else -1).coerceIn(0, 22)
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
            bitmaps.forEach { (tile, bmp) ->
                if (tile.z == z) drawImage(bmp, dstOffset = IntOffset(((tile.x-left)*side).roundToInt(),
                    ((tile.y-top)*side).roundToInt()), dstSize = IntSize(ceil(side).toInt(), ceil(side).toInt()))
            }
            fun pos(p: Point): Offset {
                val world = p.world()
                return Offset(w/2 + (Math.IEEEremainder(world.x-center.x, 1.0)*span).toFloat(),
                    h/2 + ((world.y-center.y)*span).toFloat())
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
                drawPath(path, if (dashed) Color(0xFF366BD6) else track,
                    style = Stroke(4.dp.toPx(), cap = StrokeCap.Round, pathEffect = dash))
                drawCircle(ink, 5.dp.toPx(), pos(part.first()))
                if (part.size > 1) drawCircle(track, 5.dp.toPx(), pos(part.last()))
            }
            reference?.let { line(it, true) }
            lines.forEach { line(it, false) }
            fix?.let {
                val a = pos(it.point)
                val c = if (old) stale else Color(0xFF2765DC)
                drawCircle(c.copy(alpha = .16f), (it.accuracy/metresPerPixel).toFloat(), a)
                drawCircle(Color.White, 9.dp.toPx(), a)
                drawCircle(c, 6.dp.toPx(), a)
            }
        }
        Surface(Modifier.padding(10.dp).align(Alignment.TopStart), shape = RoundedCornerShape(10.dp)) {
            Text(when {
                old -> "上次位置 · 已过期"
                bitmaps.isEmpty() -> "无底图 · 轨迹视图"
                else -> region?.label.orEmpty()
            } + "   z" + z, Modifier.padding(8.dp), style = MaterialTheme.typography.labelMedium)
        }
        Column(Modifier.align(Alignment.CenterEnd).padding(8.dp)) {
            FilledTonalIconButton({ z = min(z+1, 22) }) { Text("＋") }
            FilledTonalIconButton({ z = max(z-1, 0) }) { Text("−") }
            if (locate != null) FilledTonalIconButton({
                following = true
                if (fix != null) { center = fix.point.world(); z = max(z, 15) }
                locate()
            }) { Text("◎", fontSize = 22.sp) }
        }
        Surface(Modifier.align(Alignment.BottomStart).padding(10.dp), shape = RoundedCornerShape(8.dp)) {
            Column(Modifier.padding(6.dp)) {
                HorizontalDivider(Modifier.width(with(LocalDensity.current) { (scale / metresPerPixel).toFloat().toDp() }), color = ink)
                Text((if (scale < 1000) "$scale m" else "%.1f km".format(scale / 1000.0)) +
                    if (bitmaps.isEmpty()) "" else "  " + region?.attribution.orEmpty(),
                    style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
