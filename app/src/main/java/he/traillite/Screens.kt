package he.traillite

import android.os.SystemClock
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay

@Composable
fun Confirm(text: String, dismiss: () -> Unit, accept: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, text = { Text(text) },
        confirmButton = { TextButton(accept) { Text("确认") } },
        dismissButton = { TextButton(dismiss) { Text("取消") } })
}

@Composable
private fun Title(title: String, action: String, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (title == "轻迹") {
            Icon(painterResource(R.drawable.trail), null, tint = Color.Unspecified, modifier = Modifier.size(32.dp))
            Spacer(Modifier.width(8.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (title == "轻迹") Text("TRAILLITE", fontSize = 9.sp, lineHeight = 11.sp, letterSpacing = 1.4.sp,
                fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
        FilledTonalButton(click, contentPadding = PaddingValues(horizontal = 16.dp)) {
            Text(action, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun Metrics(values: List<Pair<String, String>>) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        values.forEach { (label, value) ->
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(value, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
fun Dashboard(s: Sessions, region: Region?, locator: MapLocator, locate: () -> Unit, maps: () -> Unit,
              record: () -> Unit, end: () -> Unit, save: () -> Unit, discard: () -> Unit) {
    var tick by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) { while (true) { tick = SystemClock.elapsedRealtime(); delay(1000) } }
    val d = s.draft
    val pt = s.fix
    DisposableEffect(locator) { onDispose { locator.stop() } }
    LaunchedEffect(pt) { locator.serviceFix(pt) }
    val position = locator.display(pt, tick)
    val mapPoint = position?.fix
    val mapOld = position?.cached == true || (mapPoint != null && tick - mapPoint.at > 10_000)
    val mapFailure = locator.failure
    val waitingSince = remember(s.active) { SystemClock.elapsedRealtime() }
    val old = pt != null && tick - pt.at > 10000
    val parts = d?.segments.orEmpty()
    val distance = d?.distance ?: 0.0
    val count = parts.sumOf { it.size }
    val route = s.route
    val sources = (LocalContext.current.applicationContext as TrailApp).atlas.sources
    var choosing by remember { mutableStateOf(false) }
    if (choosing) SourceDialog(sources, { choosing = false }, maps)
    var markAt by remember { mutableStateOf<Fix?>(null) }
    markAt?.let { location ->
        var name by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { markAt = null },
            properties = DialogProperties(usePlatformDefaultWidth = false),
            modifier = Modifier.padding(20.dp).widthIn(max = 380.dp).fillMaxWidth(), title = { Text("标记当前位置") },
            text = {
                Column {
                    Text("已锁定点击时的位置 · 精度 ±" + location.accuracy.toInt() + " m")
                    OutlinedTextField(name, { name = it.take(48) }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("航点名称") })
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("岔路", "水源", "营地", "休息点").forEach {
                            FilterChip(name == it, { name = it }, { Text(it) })
                        }
                    }
                }
            }, confirmButton = { TextButton({ s.mark(name,location); markAt = null }) { Text("保存航点") } },
            dismissButton = { TextButton({ markAt = null }) { Text("取消") } })
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val height = maxHeight
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Title("轻迹", "图源 · " + sources.source.title) { choosing = true }
            TrailMap(Modifier.fillMaxWidth().height((height - when {
                route != null && d != null -> 390.dp
                d != null -> 302.dp
                route != null -> 275.dp
                else -> 171.dp
            }).coerceAtLeast(215.dp)).padding(horizontal = 12.dp),
                parts, route?.segment, mapPoint, region, route, locate, mapOld, route?.marks.orEmpty() + d?.marks.orEmpty(), locator.requestId)
            Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                if (route != null) {
                    val guide = s.guidance
                    Card(colors = CardDefaults.cardColors(containerColor =
                        if (guide.state in listOf(Guidance.FAR, Guidance.OFF, Guidance.AWAY))
                            MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer)) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(guide.state.title + "  ·  " + route.entry.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val remaining = guide.remaining
                                if (remaining != null) {
                                    val covered = route.engine.length - remaining
                                    LinearProgressIndicator(progress = { (covered / route.engine.length).toFloat() },
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
                                    Text("已走 " + km(covered), style = MaterialTheme.typography.bodySmall)
                                }
                                val status = if (guide.state == Guidance.ON) "剩余 " else "上次在线剩余 "
                                Text(status + (guide.remaining?.let { km(it) } ?: "—") +
                                    (guide.offset?.let { "  距路线 " + it.toInt() + " m" } ?: ""),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(s::stopRoute) { Text(if (guide.state == Guidance.ARRIVED) "完成" else "退出跟随") }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.LocationOn, null, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(6.dp))
                    val hint = when {
                        mapFailure != null -> mapFailure
                        mapPoint == null && locator.searching -> "正在定位 · 等待系统位置，请移至开阔处"
                        mapPoint == null && s.active && tick - waitingSince >= 30000 -> "尚未定位，请检查定位设置并移至开阔处"
                        mapPoint == null && s.active -> "等待 GPS · 请在开阔处定位"
                        mapPoint == null -> "点右侧定位，或在「轨迹」中导入路线"
                        mapOld -> (if (position.cached) "上次位置" else "位置已过期") +
                            " · " + date(mapPoint.point.utc ?: System.currentTimeMillis(), "HH:mm:ss") +
                            (if (locator.searching) " · 正在更新" else "")
                        else -> position.label + " · ±%.0f m".format(mapPoint.accuracy) +
                            when {
                                locator.searching -> " · 正在提升精度"
                                mapPoint.accuracy > 100 -> " · 仅供参考"
                                else -> " · %.5f, %.5f".format(mapPoint.point.lat, mapPoint.point.lon)
                            }
                    }
                    Text(hint, Modifier.weight(1f).padding(vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
                    if (mapFailure != null) TextButton({ locate() }) { Text("重试定位") }
                }
                if (d != null) {
                    val duration = s.totalMillis(tick)
                    Text(when {
                        !s.recording -> "待处理草稿 · " + date(d.last)
                        s.paused -> "已暂停 · 总时长继续计时"
                        else -> "记录中 · " + count + " 个点"
                    }, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    Metrics(listOf("实走距离" to km(distance), "总时长" to elapsed(duration),
                        "海拔" to (pt?.point?.elevation?.takeUnless { old }?.let { "%.0f m".format(it) } ?: "—")))
                    if (s.recording) {
                        Text("有效时长  " + elapsed(s.activeMillis(tick)) + "    速度  " + (pt?.speed?.takeUnless { old }?.let { "%.1f km/h".format(it * 3.6) } ?: "—"))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedButton({ markAt = pt }, enabled = pt != null && !old && !s.paused && pt.accuracy <= 30,
                                contentPadding = PaddingValues(horizontal = 12.dp)) {
                                Text("打点 · " + d.marks.size)
                            }
                            Button({ s.pause(d.id, !s.paused) }, Modifier.weight(1f)) { Text(if (s.paused) "继续" else "暂停") }
                            OutlinedButton(end, Modifier.weight(1f)) { Text("结束") }
                        }
                    } else {
                        if (count < 10) Text(if (count == 0) "尚无轨迹点，请继续或丢弃" else "低质量 · 少于 10 个轨迹点")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(save, Modifier.weight(1f), enabled = count > 0) { Text("保存") }
                            OutlinedButton(record, Modifier.weight(1f)) { Text("继续") }
                            TextButton(discard) { Text("丢弃") }
                        }
                    }
                } else {
                    Button(record, Modifier.fillMaxWidth().heightIn(min = 54.dp), enabled = s.ready) {
                        Box(Modifier.size(20.dp).border(2.dp, MaterialTheme.colorScheme.onPrimary, CircleShape).padding(5.dp)
                            .background(MaterialTheme.colorScheme.onPrimary, CircleShape))
                        Spacer(Modifier.width(10.dp))
                        Text("开始记录", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun History(entries: List<Entry>, import: () -> Unit, goMap: () -> Unit, open: (Entry) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val shown = remember(query, filter, entries) {
        entries.filter {
            (filter == 0 || it.imported == (filter == 2)) &&
                listOf(it.name, it.activity, it.note).any { field -> field.contains(query.trim(), true) }
        }
    }
    Title("我的轨迹", "导入 GPX", import)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Surface(shape = RoundedCornerShape(24.dp), color = Color(0xFF104E40), contentColor = Color.White) {
                Box(Modifier.fillMaxWidth()) {
                    Canvas(Modifier.matchParentSize()) {
                        for (i in 0..15) {
                            val y = size.height * (i / 14f + .1f)
                            val path = Path().apply {
                                moveTo(size.width*.38f, size.height + y)
                                cubicTo(size.width*.5f, y*.35f, size.width*.84f, y*1.6f, size.width*1.05f, y-size.height*.6f)
                            }
                            drawPath(path, Color(0x406EE9BA), style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
                        }
                    }
                    Column(Modifier.padding(22.dp)) {
                        Text("累计实走距离", color = Color(0xFFBAE7D0), fontSize = 13.sp)
                        Text(km(entries.filterNot { it.imported }.sumOf { it.metres }),
                            fontSize = 32.sp, fontWeight = FontWeight.Bold)
                        Text("实录 ${entries.count { !it.imported }} 条    /    导入 ${entries.count { it.imported }} 条",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (entries.isEmpty()) item {
            Column(Modifier.fillMaxWidth().padding(vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Default.Place, null, Modifier.size(42.dp), tint = MaterialTheme.colorScheme.primary)
                Text("还没有轨迹", style = MaterialTheme.typography.titleLarge)
                Text("记录这次出行，或导入已有的 GPX 路线。", fontSize = 14.sp)
                Button(goMap) { Text("去地图记录") }
            }
        } else item {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                shape = RoundedCornerShape(18.dp), placeholder = { Text("搜索名称、类型或备注") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Default.Clear, "清除搜索") } })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("全部", "实录", "导入").forEachIndexed { i, label ->
                    FilterChip(filter == i, { filter = i }, { Text(label) })
                }
            }
            if (shown.isEmpty()) Text("没有匹配的轨迹，试试其他关键词。")
        }
        items(shown, key = { it.id }) { entry ->
            Surface({ open(entry) }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
                tonalElevation = 2.dp, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Column(Modifier.padding(16.dp)) {
                    Text(entry.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(date(entry.created) + "  ·  " + entry.activity + if (entry.imported) "  /  导入" else "  /  实录",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                    Metrics(listOf("距离" to km(entry.metres), "总时长" to elapsed(entry.duration),
                        "轨迹点" to entry.count.toString()))
                }
            }
        }
    }
}

@Composable
fun Detail(entry: Entry, trail: Trail, region: Region?, back: () -> Unit, follow: (Segment) -> Unit,
           edit: () -> Unit, delete: () -> Unit, export: (Boolean) -> Unit) {
    var reverse by rememberSaveable(entry.id) { mutableStateOf(false) }
    fun launch(segment: Segment) = follow(if (reverse) segment.asReversed() else segment)
    var segmentChoice by remember(entry.id) { mutableStateOf(false) }
    Title("轨迹详情", "返回列表", back)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Text(entry.name, style = MaterialTheme.typography.titleLarge)
        Text(entry.activity + "  ·  " + (trail.segments.first().first().utc?.let { date(it) } ?: "无开始时间") +
            if (entry.count < 10) "  ·  低质量" else "")
        if (entry.note.isNotBlank()) Text(entry.note)
        Spacer(Modifier.height(12.dp))
        TrailMap(Modifier.fillMaxWidth().height(242.dp), if (reverse) trail.segments.map { it.asReversed() } else trail.segments, region = region, focus = entry.id, marks = trail.marks)
        Metrics(listOf("距离" to km(entry.metres), "总时长" to elapsed(entry.duration),
            (if (entry.active == null) "全程均速" else "记录均速") to ((entry.active ?: entry.duration)?.takeIf { it > 0 }?.let { "%.1f km/h".format(entry.metres * 3600 / it) } ?: "—")))
        entry.active?.let { Text("有效记录时长  " + elapsed(it)) }
        val usable = remember(trail) { trail.segments.withIndex().filter { it.value.metres() > 0 } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (reverse) "反向跟随 · 从终点返回" else "按原方向跟随", Modifier.weight(1f))
            Switch(reverse, { reverse = it })
        }
        Button({ if (trail.segments.size == 1) launch(trail.segments.first()) else segmentChoice = true },
            Modifier.fillMaxWidth(), enabled = usable.isNotEmpty()) { Text("开始跟随") }
        if (segmentChoice) AlertDialog(onDismissRequest = { segmentChoice = false },
            title = { Text("本次只跟随所选段") }, text = {
                LazyColumn { items(usable) { part ->
                    TextButton({ segmentChoice = false; launch(part.value) }) {
                        Text("第 " + (part.index+1) + " 段  ·  " + km(part.value.metres()))
                    }
                } }
            }, confirmButton = { TextButton({ segmentChoice = false }) { Text("取消") } })
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton({ export(false) }, Modifier.weight(1f)) { Text("导出 GPX") }
            OutlinedButton({ export(true) }, Modifier.weight(1f)) { Text("系统分享") }
        }
        if (trail.marks.isNotEmpty()) {
            var expanded by remember { mutableStateOf(false) }
            TextButton({ expanded = !expanded }) { Text(if (expanded) "收起航点" else "查看航点 · " + trail.marks.size) }
            if (expanded) LazyColumn(Modifier.heightIn(max = 180.dp)) {
                items(trail.marks) { mark ->
                    Text(mark.name + "   %.5f, %.5f".format(mark.point.lat, mark.point.lon),
                        Modifier.padding(4.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Elevation(trail)
        if (trail.segments.any { part -> part.any { it.elevation != null } }) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceBetween) {
                Text("0 km", style = MaterialTheme.typography.labelSmall)
                Text(km(trail.metres), style = MaterialTheme.typography.labelSmall)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(edit) { Text("编辑资料") }
            TextButton(delete) { Text("删除轨迹", color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun Elevation(trail: Trail) {
    val heights = remember(trail) { trail.segments.flatMap { seg -> seg.mapNotNull { it.elevation } } }
    if (heights.isEmpty()) {
        Text("没有可用的海拔数据")
        return
    }
    val min = remember(heights) { heights.min() }
    val max = remember(heights) { heights.max() }
    Text("海拔剖面  ·  %.0f – %.0f m".format(min, max))
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(104.dp).padding(vertical = 6.dp)) {
        for (i in 0..3) {
            val y = size.height * i / 3
            drawLine(color.copy(alpha = .15f),Offset(0f,y),Offset(size.width,y),1.dp.toPx())
        }
        val shade = Brush.verticalGradient(listOf(color.copy(alpha = .30f), color.copy(alpha = .03f)))
        var distance = 0.0
        for (segment in trail.segments) {
            var last: Offset? = null
            segment.forEachIndexed { i, point ->
                if (i > 0) distance += segment[i-1].distance(point)
                val pos = point.elevation?.let { Offset(
                    (size.width * distance / trail.metres.coerceAtLeast(1.0)).toFloat(),
                    (size.height * (max-it) / (max-min).coerceAtLeast(1.0)).toFloat()) }
                if (pos != null) last?.let {
                    drawPath(Path().apply {
                        moveTo(it.x, size.height)
                        lineTo(it.x, it.y)
                        lineTo(pos.x, pos.y)
                        lineTo(pos.x, size.height)
                        close()
                    }, shade)
                    drawLine(color, it, pos, 2.dp.toPx())
                }
                last = pos
            }
        }
    }
}

@Composable
fun ImportPreview(trails: List<Trail>, region: Region?, cancel: () -> Unit, accept: (Trail) -> Unit) {
    var index by remember(trails) { mutableIntStateOf(0) }
    val trail = trails[index]
    val isMulti = trails.size > 1
    AlertDialog(onDismissRequest = cancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.padding(20.dp).widthIn(max = 380.dp).fillMaxWidth(), title = { Text("导入预览") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (isMulti) Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ index-- }, enabled = index > 0) { Text("上一条") }
                Text("" + (index+1) + " / " + trails.size)
                TextButton({ index++ }, enabled = index < trails.lastIndex) { Text("下一条") }
            }
            Text(trail.name, fontWeight = FontWeight.Bold)
            TrailMap(Modifier.fillMaxWidth().height(175.dp), trail.segments, region = region, focus = index, marks = trail.marks)
            Text(km(trail.metres) + "  ·  " + trail.count + " 点  ·  " + trail.segments.size + " 段")
            if (trail.duration == null) Text("时间缺失或倒序，无法计算时长")
            Text("保存当前轨迹和文件中全部 ${trail.marks.size} 个航点。忽略扩展字段与路线点。")
        }
    }, confirmButton = { TextButton({ accept(trail) }) { Text("保存到轨迹库") } },
        dismissButton = { TextButton(cancel) { Text("取消") } })
}

@Composable
fun Metadata(entry: Entry?, start: Long?, cancel: () -> Unit, save: (String, String, String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(entry?.name ?: date(start ?: System.currentTimeMillis())) }
    var type by rememberSaveable { mutableStateOf(entry?.activity ?: "徒步") }
    var note by rememberSaveable { mutableStateOf(entry?.note.orEmpty()) }
    AlertDialog(onDismissRequest = cancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.padding(20.dp).widthIn(max = 380.dp).fillMaxWidth(), title = { Text(if (entry == null) "保存轨迹" else "编辑轨迹") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it.take(120) }, label = { Text("轨迹名称") }, singleLine = true)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("徒步","骑行","跑步","自驾","其他").forEach {
                    FilterChip(type == it, { type = it }, { Text(it) })
                }
            }
            OutlinedTextField(note, { note = it.take(2000) }, label = { Text("备注 · 仅本机") })
        }
    }, confirmButton = { TextButton({ save(name.trim(), type, note) }, enabled = name.isNotBlank()) { Text("保存") } },
        dismissButton = { TextButton(cancel) { Text("取消") } })
}
