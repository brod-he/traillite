package he.traillite

import android.os.SystemClock
import androidx.core.content.edit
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
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        TextButton(click) { Text(action) }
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
fun Dashboard(s: Sessions, region: Region?, locate: () -> Unit, maps: () -> Unit,
              record: () -> Unit, end: () -> Unit, save: () -> Unit, discard: () -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    val d = s.draft
    val pt = s.fix
    val old = pt != null && SystemClock.elapsedRealtime() - pt.at > 10000
    val parts = d?.segments.orEmpty()
    val distance = remember(parts) { parts.sumOf { it.metres() } }
    val count = parts.sumOf { it.size }
    val route = s.route
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val height = maxHeight
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Title("轻迹", "离线地图", maps)
            TrailMap(Modifier.fillMaxWidth().height((height - when {
                route != null && d != null -> 390.dp
                d != null -> 302.dp
                route != null -> 275.dp
                else -> 216.dp
            }).coerceAtLeast(215.dp)).padding(horizontal = 12.dp),
                parts, route?.segment, pt, region, route, locate, old)
            Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                if (route != null) {
                    val guide = s.guidance
                    Card(colors = CardDefaults.cardColors(containerColor =
                        if (guide.state in listOf(Guidance.FAR, Guidance.OFF, Guidance.AWAY))
                            MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer)) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(guide.state.title + "  ·  " + route.entry.name, fontWeight = FontWeight.Bold)
                                val status = if (guide.state == Guidance.ON) "剩余 " else "上次在线剩余 "
                                Text(status + (guide.remaining?.let { km(it) } ?: "—") +
                                    (guide.offset?.let { "  距路线 " + it.toInt() + " m" } ?: ""),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(s::stopRoute) { Text("退出跟随") }
                        }
                    }
                }
                Text(when {
                    pt == null && s.active -> "等待 GPS · 请在开阔处定位"
                    pt == null -> "点击 ◎ 定位，或从轨迹库导入路线"
                    old -> "位置已过期 · " + date(pt.point.utc ?: now, "HH:mm:ss")
                    else -> "%.5f, %.5f  ·  ±%.0f m".format(pt.point.lat, pt.point.lon, pt.accuracy)
                }, Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
                if (d != null) {
                    val duration = (if (s.recording) now else d.last) - d.start
                    Text(when {
                        !s.recording -> "待处理草稿 · " + date(d.last)
                        s.paused -> "已暂停 · 总时长继续计时"
                        else -> "记录中 · " + count + " 个点"
                    }, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    Metrics(listOf("实走距离" to km(distance), "总时长" to elapsed(duration),
                        "海拔" to (pt?.point?.elevation?.takeUnless { old }?.let { "%.0f m".format(it) } ?: "—")))
                    if (s.recording) {
                        Text("有效时长  " + elapsed(s.activeMillis()) + "    速度  " + (pt?.speed?.takeUnless { old }?.let { "%.1f km/h".format(it * 3.6) } ?: "—"))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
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
                        Text("开始记录", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun History(entries: List<Entry>, import: () -> Unit, open: (Entry) -> Unit) {
    Title("我的轨迹", "导入 GPX", import)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (entries.isEmpty()) item {
            Text("还没有轨迹", style = MaterialTheme.typography.titleLarge)
            Text("在地图页开始记录，或选择本地 GPX 预览后导入。")
        }
        items(entries, key = { it.id }) { entry ->
            Card({ open(entry) }, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(entry.name, style = MaterialTheme.typography.titleLarge)
                    Text(date(entry.created) + "  ·  " + entry.activity + if (entry.imported) "  /  导入" else "  /  实录")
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
    var segmentChoice by remember(entry.id) { mutableStateOf(false) }
    Title("轨迹详情", "返回列表", back)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Text(entry.name, style = MaterialTheme.typography.titleLarge)
        Text(entry.activity + "  ·  " + (trail.segments.first().first().utc?.let { date(it) } ?: "无开始时间") +
            if (entry.count < 10) "  ·  低质量" else "")
        if (entry.note.isNotBlank()) Text(entry.note)
        Spacer(Modifier.height(12.dp))
        TrailMap(Modifier.fillMaxWidth().height(242.dp), trail.segments, region = region, focus = entry.id)
        Metrics(listOf("距离" to km(entry.metres), "总时长" to elapsed(entry.duration),
            (if (entry.active == null) "全程均速" else "记录均速") to ((entry.active ?: entry.duration)?.takeIf { it > 0 }?.let { "%.1f km/h".format(entry.metres * 3600 / it) } ?: "—")))
        entry.active?.let { Text("有效记录时长  " + elapsed(it)) }
        val usable = remember(trail) { trail.segments.withIndex().filter { it.value.metres() > 0 } }
        Button({ if (trail.segments.size == 1) follow(trail.segments.first()) else segmentChoice = true },
            Modifier.fillMaxWidth(), enabled = usable.isNotEmpty()) { Text("开始跟随") }
        if (segmentChoice) AlertDialog(onDismissRequest = { segmentChoice = false },
            title = { Text("本次只跟随所选段") }, text = {
                LazyColumn { items(usable) { part ->
                    TextButton({ segmentChoice = false; follow(part.value) }) {
                        Text("第 " + (part.index+1) + " 段  ·  " + km(part.value.metres()))
                    }
                } }
            }, confirmButton = { TextButton({ segmentChoice = false }) { Text("取消") } })
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton({ export(false) }, Modifier.weight(1f)) { Text("导出 GPX") }
            OutlinedButton({ export(true) }, Modifier.weight(1f)) { Text("系统分享") }
        }
        Elevation(trail)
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
    val min = heights.min()
    val max = heights.max()
    Text("海拔剖面  ·  %.0f – %.0f m".format(min, max))
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(96.dp).padding(vertical = 6.dp)) {
        var distance = 0.0
        for (segment in trail.segments) {
            var last: Offset? = null
            segment.forEachIndexed { i, point ->
                if (i > 0) distance += segment[i-1].distance(point)
                val pos = point.elevation?.let { Offset(
                    (size.width * distance / trail.metres.coerceAtLeast(1.0)).toFloat(),
                    (size.height * (max-it) / (max-min).coerceAtLeast(1.0)).toFloat()) }
                if (pos != null) last?.let { drawLine(color, it, pos, 2.dp.toPx()) }
                last = pos
            }
        }
    }
}

@Composable
fun Options(theme: Int, change: (Int) -> Unit, region: Region?, pick: () -> Unit, delete: () -> Unit) {
    val prefs = (LocalContext.current.applicationContext as TrailApp).prefs
    var eco by remember { mutableStateOf(prefs.getBoolean("eco", false)) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("离线地图", style = MaterialTheme.typography.headlineSmall)
        Text(region?.label ?: "未导入底图。当前支持单个栅格 MBTiles 包。")
        if (region != null) Text(region.attribution)
        Row {
            OutlinedButton(pick) { Text("选择离线包") }
            if (region != null) TextButton(delete) { Text("移除") }
        }
        HorizontalDivider()
        Text("记录模式", style = MaterialTheme.typography.titleLarge)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("省电模式  ·  下次记录生效", Modifier.weight(1f))
            Switch(eco, { eco = it; prefs.edit { putBoolean("eco", it) } })
        }
        Text("徒步每 5 秒、省电每 10 秒请求定位。跟随路线时每 2 秒请求。")
        Text("外观", style = MaterialTheme.typography.titleLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("随系统", "浅色", "深色").forEachIndexed { i, name ->
                FilterChip(theme == i, { change(i) }, { Text(name) })
            }
        }
        Text("隐私与安全", style = MaterialTheme.typography.titleLarge)
        Text(PRIVACY)
        Text("TrailLite  /  0.1.0-dev", color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
fun ImportPreview(trails: List<Trail>, region: Region?, cancel: () -> Unit, accept: (Trail) -> Unit) {
    var index by remember(trails) { mutableIntStateOf(0) }
    val trail = trails[index]
    AlertDialog(onDismissRequest = cancel, title = { Text("导入预览") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (trails.size > 1) Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ index-- }, enabled = index > 0) { Text("上一条") }
                Text("" + (index+1) + " / " + trails.size)
                TextButton({ index++ }, enabled = index < trails.lastIndex) { Text("下一条") }
            }
            Text(trail.name, fontWeight = FontWeight.Bold)
            TrailMap(Modifier.fillMaxWidth().height(175.dp), trail.segments, region = region, focus = index)
            Text(km(trail.metres) + "  ·  " + trail.count + " 点  ·  " + trail.segments.size + " 段")
            if (trail.duration == null) Text("时间缺失或倒序，无法计算时长")
            Text("仅保存当前轨迹，忽略扩展字段、航点和路线点。")
        }
    }, confirmButton = { TextButton({ accept(trail) }) { Text("保存到轨迹库") } },
        dismissButton = { TextButton(cancel) { Text("取消") } })
}

@Composable
fun Metadata(entry: Entry?, start: Long?, cancel: () -> Unit, save: (String, String, String) -> Unit) {
    var name by remember { mutableStateOf(entry?.name ?: date(start ?: System.currentTimeMillis())) }
    var type by remember { mutableStateOf(entry?.activity ?: "徒步") }
    var note by remember { mutableStateOf(entry?.note.orEmpty()) }
    AlertDialog(onDismissRequest = cancel, title = { Text(if (entry == null) "保存轨迹" else "编辑轨迹") }, text = {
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
