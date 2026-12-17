package he.traillite

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.core.content.edit
import androidx.work.*
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

@Composable
fun MapOptions(theme: Int, change: (Int) -> Unit, pick: () -> Unit, show: (Region) -> Unit, delete: (String) -> Unit) {
    val app = LocalContext.current.applicationContext as TrailApp
    val atlas = app.atlas
    val prefs = app.prefs
    val scope = rememberCoroutineScope()
    var ask by remember { mutableStateOf(false) }
    var cacheMessage by remember { mutableStateOf("") }
    var eco by remember { mutableStateOf(prefs.getBoolean("eco", false)) }
    var keep by remember { mutableStateOf(prefs.getBoolean("awake", false)) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("地图与设置", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Section("离线地图") {
            Text("已保存 ${atlas.packages.size} 个区域   ·   %.1f MB".format(atlas.packages.sumOf { it.bytes } / 1e6))
            Text("选择可信的栅格 MBTiles 文件，导入后无需网络。", style = MaterialTheme.typography.bodySmall)
            FilledTonalButton(pick, Modifier.fillMaxWidth()) { Text("选择离线包") }
            atlas.packages.forEach { pack ->
                HorizontalDivider()
                Text(pack.label, fontWeight = FontWeight.Bold)
                Text("${pack.zoom}–${pack.maxZoom} 级  ·  %.1f MB  ·  ".format(pack.bytes / 1e6) +
                    date(pack.created, "MM-dd HH:mm"), style = MaterialTheme.typography.bodySmall)
                if (pack.attribution.isNotEmpty()) Text(pack.attribution, style = MaterialTheme.typography.labelSmall)
                Row {
                    TextButton({ show(pack) }) { Text("在地图上查看") }
                    TextButton({ delete(pack.key) }) { Text("移除", color = MaterialTheme.colorScheme.error) }
                }
            }
            atlas.damaged.forEach { key ->
                TextButton({ delete(key) }) { Text("移除损坏的离线包 · " + key.take(8)) }
            }
            if (BuildConfig.TILE_HOST.isNotBlank()) AreaControls(app)
        }
        Section("地图来源") {
            Toggle("在线街道与步道", atlas.online) { if (it) ask = true else atlas.allowOnline(false) }
            Text("OpenStreetMap 仅供交互浏览。关闭后仅使用本地离线包与地理概览，缓存不保证离线覆盖。",
                style = MaterialTheme.typography.bodySmall)
            TextButton({
                scope.launch {
                    cacheMessage = withContext(Dispatchers.IO) {
                        runCatching { atlas.network.clear(); "已清理在线缓存" }.getOrDefault("清理失败，请重试")
                    }
                }
            }) { Text(cacheMessage.ifBlank { "清理在线地图缓存" }) }
        }
        Section("户外记录") {
            Toggle("省电模式", eco) { eco = it; prefs.edit { putBoolean("eco", it) } }
            Text("每 5 秒请求位置，省电时每 10 秒，下次记录生效。跟随时每 2 秒请求。", style = MaterialTheme.typography.bodySmall)
            Toggle("跟随路线时屏幕常亮", keep) {
                keep = it
                prefs.edit { putBoolean("awake", it) }
            }
        }
        Section("外观") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("随系统", "浅色", "深色").forEachIndexed { i, name ->
                    FilterChip(theme == i, { change(i) }, { Text(name) })
                }
            }
        }
        Section("隐私与安全") {
            Text(PRIVACY, style = MaterialTheme.typography.bodyMedium)
            Text("地理概览使用 Natural Earth 公有领域数据。概览不显示实际步道，不能用于判断通行条件。")
            Text("TrailLite  /  " + BuildConfig.VERSION_NAME, color = MaterialTheme.colorScheme.primary)
        }
    }
    if (ask) Confirm("开启后，浏览地图时会向 OpenStreetMap 请求当前视野的瓦片。对方可获知 IP、视野和缩放级别，可能推断大致位置。不会发送 GPX 文件。是否开启？",
        { ask = false }) { ask = false; atlas.allowOnline(true) }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun Toggle(label: String, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(enabled, change)
    }
}

@Composable
private fun AreaControls(app: TrailApp) {
    val snapshot = app.atlas.view ?: return
    val wm = remember { WorkManager.getInstance(app) }
    val prefs = app.prefs
    var handle by remember { mutableStateOf(prefs.getString("areaId", null)) }
    var maxZoom by remember { mutableIntStateOf((snapshot.second+2).coerceIn(1, 16)) }
    val area = AreaRequest(snapshot.first, minOf(snapshot.second, maxZoom)..maxZoom,
        "离线区域 " + date(System.currentTimeMillis(), "MMdd HHmm"))
    var confirm by remember { mutableStateOf(false) }
    val id = handle
    if (id == null) {
        Text("当前视野 · ${area.levels.first}–$maxZoom 级 · ${area.count} 张")
        Slider(maxZoom.toFloat(), { maxZoom = it.toInt() }, valueRange = 1f..16f, steps = 14)
        val bytes = android.os.StatFs(app.filesDir.path).availableBytes
        val valid = area.count in 1..4000 && area.estimate + 100_000_000 < bytes
        Text(if (valid) "预计 %.1f MB（按每张 40 KB 估算）".format(area.estimate / 1e6) else "请缩小范围、降低级别或清理空间")
        Button({ confirm = true }, enabled = valid) { Text("下载当前视野") }
        if (confirm) Confirm("仅使用非计费网络。将向 " + BuildConfig.TILE_HOST + " 请求所选区域，确认下载？",
            { confirm = false }) {
            val task = OneTimeWorkRequestBuilder<AreaWorker>().setInputData(area.encode())
                .setConstraints(androidx.work.Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()).build()
            wm.enqueueUniqueWork("area", ExistingWorkPolicy.KEEP, task)
            handle = task.id.toString()
            prefs.edit { putString("areaId", handle) }
            confirm = false
        }
    } else {
        val uuid = remember(id) { UUID.fromString(id) }
        val info by remember(uuid) { wm.getWorkInfoByIdFlow(uuid) }.collectAsState(initial = null)
        val job = info ?: return
        Text(when (job.state) {
            WorkInfo.State.RUNNING -> "下载中  " + job.progress.getInt("done",0) + " / " + job.progress.getLong("count",0)
            WorkInfo.State.SUCCEEDED -> "校验通过，已加入离线地图"
            WorkInfo.State.FAILED -> job.outputData.getString("reason").orEmpty()
            WorkInfo.State.CANCELLED -> "下载已取消"
            else -> "等待非计费网络或重试"
        })
        if (!job.state.isFinished) TextButton({ wm.cancelWorkById(uuid) }) { Text("取消下载") }
        else TextButton({
            File(app.filesDir, "area-$id.partdb").delete()
            handle = null
            prefs.edit { remove("areaId") }
        }) { Text("关闭任务") }
    }
}
