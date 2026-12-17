package he.traillite

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.location.*
import android.net.Uri
import android.os.*
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlinx.coroutines.*
import java.io.File
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

fun date(t: Long, pattern: String = "yyyy-MM-dd HH:mm"): String =
    Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern(pattern))
fun km(distance: Double) = "%.2f km".format(Locale.ROOT, distance / 1000)
fun elapsed(ms: Long?): String {
    val s = (ms ?: return "—").coerceAtLeast(0) / 1000
    return "%02d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
}

class MainActivity : ComponentActivity() {
    private var external by mutableStateOf<Uri?>(null)
    private var finishId by mutableStateOf<String?>(null)
    private val app get() = application as TrailApp
    private val gps by lazy { getSystemService(LocationManager::class.java) }
    private val locator by lazy { MapLocator(gps) }
    private var needNotice = true
    private var pending by mutableStateOf<(() -> Unit)?>(null)
    private var requestGps by mutableStateOf(false)
    private var requestSettings by mutableStateOf(false)
    private var message by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) receive(intent)
        setContent {
            var theme by remember { mutableIntStateOf(app.prefs.getInt("theme", 0)) }
            val dark = theme == 2 || (theme == 0 && isSystemInDarkTheme())
            LaunchedEffect(dark) {
                val bars = if (dark) SystemBarStyle.dark(0) else SystemBarStyle.light(0, 0)
                enableEdgeToEdge(bars, bars)
            }
            MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = Color(0xFF80DBB8), onPrimary = Color(0xFF072D24),
                secondaryContainer = Color(0xFF224F45), onSecondaryContainer = Color(0xFFC4F7E4),
                surfaceContainer = Color(0xFF152F29), onSurface = Color(0xFFF6FAF6),
                surface = Color(0xFF10221E), background = Color(0xFF10221E),
                surfaceVariant = Color(0xFF233D36)) else lightColorScheme(
                primary = Color(0xFF005F49), onPrimary = Color.White,
                onSurface = Color(0xFF172E26), onBackground = Color(0xFF172E26),
                surfaceContainer = Color(0xFFFAFCF9), secondaryContainer = Color(0xFFCDEEE2),
                onSecondaryContainer = Color(0xFF004832), surface = Color(0xFFF7FBF8),
                background = Color(0xFFF7FBF8), surfaceVariant = Color(0xFFE0EEE6))) {
                var accepted by remember { mutableStateOf(app.prefs.getBoolean("privacy3", false)) }
                if (!accepted) {
                    AlertDialog(onDismissRequest = { finish() }, title = { Text("欢迎使用轻迹") },
                        text = { Text(PRIVACY) },
                        confirmButton = { TextButton({
                            app.prefs.edit { putBoolean("privacy3", true) }
                            accepted = true
                        }) { Text("同意并进入") } },
                        dismissButton = { TextButton({ finish() }) { Text("退出") } })
                } else Home(theme) {
                    theme = it
                    app.prefs.edit { putInt("theme", it) }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); receive(intent) }

    @Suppress("DEPRECATION")
    private fun receive(i: Intent) {
        val uri = when (i.action) {
            Intent.ACTION_SEND -> i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            Intent.ACTION_VIEW -> i.data
            else -> null
        }
        external = uri?.takeIf { it.scheme == "content" }
        finishId = i.getStringExtra("finishId")
    }

    private fun precise() = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun permissionGranted() = precise() || (!needNotice &&
        checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED)

    private fun authorized() {
        val next = pending ?: return
        if (!permissionGranted()) {
            requestSettings = true
            return
        }
        if (needNotice && LocationManager.GPS_PROVIDER !in gps.allProviders) {
            pending = null
            message = "该设备不支持 GPS，仍可浏览或导入路线"
            return
        }
        if (!androidx.core.location.LocationManagerCompat.isLocationEnabled(gps) ||
            needNotice && !gps.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            requestGps = true
            return
        }
        pending = null
        if (needNotice && !getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled())
            message = "通知未开启，锁屏提醒可能不可见。仍可在应用内操作。"
        next()
    }

    override fun onStop() {
        locator.stop()
        super.onStop()
    }

    @Composable private fun Home(theme: Int, changeTheme: (Int) -> Unit) {
        val sessions = app.sessions
        val library = app.library
        val scope = rememberCoroutineScope()
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var busy by remember { mutableStateOf(false) }
        var entries by remember { mutableStateOf(emptyList<Entry>()) }
        var selected by remember { mutableStateOf<Pair<Entry, Trail>?>(null) }
        var candidates by remember { mutableStateOf(emptyList<Trail>()) }
        var dialog by remember { mutableStateOf("") }
        var region by remember { mutableStateOf<Region?>(null) }
        var export by remember { mutableStateOf<Trail?>(null) }
        var confirmation by remember { mutableStateOf<(() -> Unit)?>(null) }
        var question by remember { mutableStateOf("") }
        var authPrompt by remember { mutableStateOf(false) }
        fun confirm(text: String, action: () -> Unit) {
            question = text
            confirmation = action
        }
        fun work(action: suspend () -> Unit) {
            if (busy) return
            busy = true
            scope.launch {
                try { action() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    message = if (e is IllegalArgumentException || e is IllegalStateException)
                        e.message ?: "内容无效" else "无法完成操作，请检查文件、授权和可用空间"
                } finally { busy = false }
            }
        }
        suspend fun refresh() { entries = withContext(Dispatchers.IO) { library.list() } }
        LaunchedEffect(Unit) {
            runCatching {
                withContext(Dispatchers.IO) {
                    File(cacheDir, "exports").listFiles()?.filter {
                        it.lastModified() < System.currentTimeMillis() - 86_400_000
                    }?.forEach { it.deleteRecursively() }
                }
                if (!app.atlas.sources.restore()) message = "无法解密图源 Key，请重新配置"
                refresh()
                region = withContext(Dispatchers.IO) { app.atlas.load() }
            }.onFailure { message = "读取本地数据失败，请检查离线包和可用空间" }
        }
        val notify = rememberLauncherForActivityResult(RequestPermission()) { authorized() }
        fun notifications() {
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                !app.prefs.getBoolean("askedNotify", false)) {
                app.prefs.edit { putBoolean("askedNotify", true) }
                notify.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else authorized()
        }
        val permissions = rememberLauncherForActivityResult(RequestMultiplePermissions()) {
            if (precise() && needNotice) notifications() else authorized()
        }
        fun authorize(notifyNeeded: Boolean = true, action: () -> Unit) {
            needNotice = notifyNeeded
            pending = action
            if (!permissionGranted()) authPrompt = true else if (notifyNeeded) notifications() else authorized()
        }
        val settings = rememberLauncherForActivityResult(StartActivityForResult()) {
            if (pending != null) {
                if (!permissionGranted() || !androidx.core.location.LocationManagerCompat.isLocationEnabled(gps) ||
                    needNotice && !gps.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    pending = null
                    message = "定位或权限仍未开启，可以继续浏览地图"
                } else if (needNotice) notifications() else authorized()
            }
        }
        if (authPrompt) Confirm(if (needNotice)
            "记录和跟随需要精确位置。锁屏期间通过前台服务持续定位，通知用于控制记录及路线提醒。"
            else "定位用于在地图上找到你。允许大致位置即可查看附近区域，精确位置可提高准确度。",
            { authPrompt = false; pending = null }) {
            authPrompt = false
            permissions.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
        }
        if (requestGps) Confirm("系统定位未开启。是否前往设置？开启后返回将自动重试。",
            { requestGps = false; pending = null }) {
            requestGps = false
            settings.launch(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        }
        if (requestSettings) Confirm(if (needNotice) "记录和跟随需要精确位置，是否打开应用设置？"
            else "地图定位需要位置权限，是否打开应用设置？",
            { requestSettings = false; pending = null }) {
            requestSettings = false
            settings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, ("package:" + packageName).toUri()))
        }

        val importer = rememberLauncherForActivityResult(OpenDocument()) { external = it }
        LaunchedEffect(external, busy) {
            val uri = external ?: return@LaunchedEffect
            if (busy) return@LaunchedEffect
            external = null
            work {
                candidates = withContext(Dispatchers.IO) {
                    val column = android.provider.OpenableColumns.DISPLAY_NAME
                    val filename = runCatching {
                        contentResolver.query(uri, arrayOf(column), null, null, null)?.use { c ->
                            if (c.moveToFirst()) c.getString(0)?.substringBeforeLast('.') else null
                        }
                    }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.take(120) ?: "导入轨迹"
                    requireNotNull(contentResolver.openInputStream(uri)).use { Gpx.read(it, filename) }
                }
            }
        }
        val mapPicker = rememberLauncherForActivityResult(OpenDocument()) { uri ->
            if (uri != null) work {
                region = withContext(Dispatchers.IO) { app.atlas.importFile(uri) }
                app.atlas.sources.select(MapSource.LOCAL)
                tab = 0
                message = "已载入本地地图"
            }
        }
        val writer = rememberLauncherForActivityResult(CreateDocument("application/gpx+xml")) { uri ->
            val trail = export
            export = null
            if (uri != null && trail != null) work {
                withContext(Dispatchers.IO) {
                    requireNotNull(contentResolver.openOutputStream(uri, "wt")).use { Gpx.write(trail, it) }
                }
                message = "已导出 GPX"
            }
        }
        val d = sessions.draft
        val keepScreen = tab == 0 && sessions.route != null && app.prefs.getBoolean("awake", false)
        DisposableEffect(keepScreen) {
            val flag = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            if (keepScreen) window.addFlags(flag)
            onDispose { window.clearFlags(flag) }
        }
        LaunchedEffect(finishId, d?.id) {
            if (finishId != null && finishId == d?.id && sessions.recording) {
                val id = finishId!!
                confirm("结束记录并保留草稿？") { sessions.finish(id); tab = 0; selected = null }
            }
            finishId = null
        }
        BackHandler(selected != null || tab != 0) { if (selected != null) selected = null else tab = 0 }
        val detail = selected
        Scaffold(bottomBar = {
            Column {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if ((tab != 0 || detail != null) && sessions.active) {
                    TextButton({ tab = 0; selected = null }, Modifier.fillMaxWidth()) {
                        Text("返回地图  ·  " + if (sessions.recording) "记录会话" else "跟随路线")
                    }
                }
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
                    listOf("地图","轨迹","设置").forEachIndexed { i, label ->
                        NavigationBarItem(tab == i, { tab = i; selected = null },
                            icon = { Icon(listOf(Icons.Default.Place, Icons.AutoMirrored.Filled.List, Icons.Default.Settings)[i], null) }, label = { Text(label) })
                    }
                }
            }
        }) { padding ->
            Column(Modifier.padding(padding).fillMaxSize()) {
                when {
                    detail != null -> {
                        val (entry, trail) = detail
                        Detail(entry, trail, region, { selected = null }, { segment ->
                            if (sessions.route != null) message = "请先退出当前跟随"
                            else authorize {
                                sessions.follow(Route(entry, segment, trail.marks))
                                selected = null
                                tab = 0
                            }
                        }, { dialog = "编辑" }, {
                            if (sessions.route?.entry?.id == entry.id) message = "请先退出跟随"
                            else confirm("删除「" + entry.name + "」和私有 GPX？无法撤销，外部副本会保留。") {
                                work {
                                    withContext(Dispatchers.IO) { library.delete(entry) }
                                    selected = null
                                    refresh()
                                }
                            }
                        }, { share ->
                            confirm("GPX 包含精确位置、已添加的航点及名称，可能包含时间和住所附近的路线。确认继续？") {
                                val filename = entry.name.replace(Regex("[^一-龥a-zA-Z0-9._-]"), "_").take(50) +
                                    "_" + date(entry.created, "yyyyMMdd_HHmm") + ".gpx"
                                if (!share) {
                                    export = trail
                                    writer.launch(filename)
                                } else work {
                                    val file = withContext(Dispatchers.IO) {
                                        val dir = File(cacheDir, "exports/" + java.util.UUID.randomUUID()).apply { mkdirs() }
                                        File(dir, filename).also { f -> f.outputStream().use { Gpx.write(trail, it) } }
                                    }
                                    val uri = FileProvider.getUriForFile(this@MainActivity, packageName + ".files", file)
                                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                        type = "application/gpx+xml"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }, "分享轨迹"))
                                }
                            }
                        })
                    }
                    tab == 0 -> Dashboard(sessions, region, locator, {
                        authorize(false) {
                            locator.start(precise(), sessions.interval > 0)
                            locator.serviceFix(sessions.fix)
                        }
                    }, { tab = 2 },
                        { authorize { sessions.record() } }, {
                            if (d != null) confirm("结束记录？轨迹将保留在本机，待你保存。") { sessions.finish(d.id) }
                        }, { dialog = "保存" }, {
                            if (d != null) confirm("永久丢弃这次未保存的记录？") {
                                work {
                                    withContext(Dispatchers.IO) { library.discard(d.id) }
                                    sessions.clearSaved(d.id)
                                }
                            }
                        })
                    tab == 1 -> History(entries, { importer.launch(arrayOf("*/*")) }, { tab = 0 }, { entry ->
                        work { selected = entry to withContext(Dispatchers.IO) { library.open(entry) } }
                    })
                    else -> MapOptions(theme, changeTheme, {
                        mapPicker.launch(arrayOf("*/*"))
                    }, { pack -> app.atlas.sources.select(MapSource.LOCAL); region = pack; tab = 0 }, { key ->
                        confirm("移除此离线包？已保存的轨迹会保留。") {
                            work {
                                withContext(Dispatchers.IO) { app.atlas.delete(key) }
                                if (region?.key == key) region = app.atlas.packages.firstOrNull()
                            }
                        }
                    })
                }
            }
        }
        if (candidates.isNotEmpty()) ImportPreview(candidates, region, { if (!busy) candidates = emptyList() }) { trail ->
            work {
                val entry = withContext(Dispatchers.IO) { library.save(trail, "其他", "") }
                candidates = emptyList()
                selected = entry to trail
                tab = 1
                refresh()
            }
        }
        if (dialog.isNotEmpty()) {
            val editing = if (dialog == "编辑") detail?.first else null
            Metadata(editing, d?.start, { if (!busy) dialog = "" }) { name, type, note ->
                work {
                    if (editing != null) {
                        val updated = editing.copy(name = name, activity = type, note = note)
                        withContext(Dispatchers.IO) { library.edit(updated) }
                        selected = updated to requireNotNull(detail).second.copy(name = name)
                    } else if (d != null && !sessions.recording) {
                        val trail = Trail(name, d.segments, d.marks)
                        val entry = withContext(Dispatchers.IO) { library.save(trail, type, note, d) }
                        sessions.clearSaved(d.id)
                        selected = entry to trail
                        tab = 1
                    }
                    dialog = ""
                    refresh()
                }
            }
        }
        confirmation?.let { action ->
            Confirm(question, { confirmation = null }) { confirmation = null; action() }
        }
        (message ?: sessions.error)?.let { msg ->
            val close = { message = null; sessions.error = null }
            AlertDialog(onDismissRequest = close, text = { Text(msg) },
                confirmButton = { TextButton(close) { Text("知道了") } })
        }
    }
}

const val PRIVACY = "点击定位时，轻迹会读取近期位置并请求系统定位。系统可能使用网络辅助定位。记录和跟随期间使用 GPS，锁屏后继续定位。轨迹保存在本机。底图默认离线。选择在线图源并授权后，首页会向所选服务请求地图，可能暴露大致位置。高德 SDK 会处理设备信息和地图坐标。可切回离线地图并删除图源授权。卸载会清除私有数据，请提前导出 GPX。导出或分享的文件含位置和时间，请谨慎选择接收方。户外请结合实地环境判断，勿将轨迹作为唯一安全依据。"
