package he.traillite

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.location.*
import android.os.*
import androidx.compose.runtime.*
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.util.UUID

class TrailApp : Application() {
    val library by lazy { Library(this) }
    val atlas by lazy { Atlas(this) }
    val prefs by lazy { getSharedPreferences("options", MODE_PRIVATE) }
    val sessions by lazy { Sessions(this) }
}

data class Route(val entry: Entry, val segment: Segment, val marks: List<Waypoint> = emptyList(), val engine: Follower = Follower(segment))

class Sessions(private val app: TrailApp) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queue = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val recorder = Recorder()
    private var device: GpsService? = null
    private val library get() = app.library
    private var savingPower = false
    private var activeAnchor = 0L
    fun totalMillis(tick: Long = SystemClock.elapsedRealtime()): Long = (draft?.total ?: 0L) +
        if (recording) (tick - activeAnchor).coerceAtLeast(0) else 0L

    fun activeMillis(tick: Long = SystemClock.elapsedRealtime()): Long = (draft?.active ?: 0L) + if (recording && !paused)
        (tick - activeAnchor).coerceAtLeast(0) else 0L
    var draft by mutableStateOf<Draft?>(null)
        private set
    var recording by mutableStateOf(false)
        private set
    var paused by mutableStateOf(false)
        private set
    var route by mutableStateOf<Route?>(null)
        private set
    var guidance by mutableStateOf(Progress())
        private set
    var fix by mutableStateOf<Fix?>(null)
        private set
    var error by mutableStateOf<String?>(null)
    var ready by mutableStateOf(false)
        private set
    val active get() = recording || route != null
    val interval get() = when {
        route != null -> 2000L
        paused || !recording -> 0L
        savingPower -> 10000L
        else -> 5000L
    }

    init {
        scope.launch {
            for (command in queue) try {
                command()
            } catch (e: Exception) {
                error = e.message ?: "定位或写入失败，请检查权限和空间"
                recording = false
                route = null
                device?.refresh()
                runCatching { draft = withContext(Dispatchers.IO) { library.draft() } }
            }
        }
        queue.trySend {
            draft = withContext(Dispatchers.IO) { library.draft() }
            ready = true
        }
    }

    private fun start() {
        app.startForegroundService(Intent(app, GpsService::class.java))
    }

    fun record() {
        queue.trySend {
            if (recording || !ready) return@trySend
            val now = System.currentTimeMillis()
            if (draft == null) {
                val id = UUID.randomUUID().toString()
                withContext(Dispatchers.IO) { library.create(id, now) }
                draft = Draft(id, now, now, emptyList())
            } else {
                // Only a gap between sessions needs the wall clock, including after reboot.
                val d = requireNotNull(draft)
                draft = d.copy(total = d.total + (now - d.last).coerceAtLeast(0))
            }
            savingPower = app.prefs.getBoolean("eco", false)
            activeAnchor = SystemClock.elapsedRealtime()
            recording = true
            paused = false
            recorder.pause(false)
            start()
        }
    }

    fun follow(selection: Route) {
        queue.trySend {
            if (route == null) {
                route = selection
                guidance = Progress()
                start()
            }
        }
    }

    fun stopRoute() {
        queue.trySend {
            route = null
            guidance = Progress()
            device?.refresh()
        }
    }

    fun pause(id: String, value: Boolean) {
        queue.trySend {
            if (recording && draft?.id == id && paused != value) {
                checkpoint(null)
                recorder.pause(value)
                paused = value
                device?.refresh()
            }
        }
    }

    fun finish(id: String) {
        queue.trySend {
            if (recording && draft?.id == id) {
                checkpoint(null)
                recording = false
                paused = false
                recorder.cut()
                device?.refresh()
            }
        }
    }

    fun mark(name: String, location: Fix) {
        val id = draft?.id ?: return
        queue.trySend {
            val d = draft ?: return@trySend
            if (d.id != id || paused || !recording) return@trySend
            if (d.marks.size >= 2000) {
                error = "航点数量已达上限"
                return@trySend
            }
            val item = Waypoint(name.trim().ifBlank { "航点 " + (d.marks.size + 1) }, location.point)
            try {
                withContext(Dispatchers.IO) { library.mark(id, item) }
                draft = d.copy(marks = d.marks + item)
            } catch (_: android.database.SQLException) {
                error = "航点保存失败，请检查空间"
            }
        }
    }

    fun clearSaved(id: String) {
        if (!recording && draft?.id == id) draft = null
    }

    private suspend fun checkpoint(sample: Sample?) {
        val d = draft ?: return
        val now = System.currentTimeMillis()
        val tick = SystemClock.elapsedRealtime()
        val active = activeMillis(tick)
        val total = totalMillis(tick)
        withContext(Dispatchers.IO) {
            var attempts = 0
            while (true) {
                try {
                    library.append(d.id, sample, now, active, total)
                    break
                } catch (e: android.database.sqlite.SQLiteException) {
                    if (++attempts > 3) throw IllegalStateException("写入失败，已暂停采集。上次保存于 " + date(d.last, "HH:mm:ss"), e)
                    delay(150L * attempts)
                }
            }
        }
        activeAnchor = tick
        val parts = when {
            sample == null -> d.segments
            sample.newSegment -> d.segments + listOf(listOf(sample.point))
            else -> d.segments.dropLast(1) + listOf(d.segments.last() + sample.point)
        }
        draft = d.copy(last = now, segments = parts, active = active, total = total, distance = d.distance + (sample?.delta ?: 0.0))
    }

    fun processLocation(location: Location) {
        val sample = runCatching { location.asFix() }.getOrNull()
        if (sample == null) lost() else locate(sample)
    }

    fun locate(new: Fix) {
        queue.trySend {
            val now = SystemClock.elapsedRealtime()
            if (new.at > now || new.at < 0) return@trySend
            if (new.at <= (fix?.at ?: -1)) return@trySend
            if (new.valid(now, 50f)) fix = new
            val target = route
            if (target != null) {
                guidance = withContext(Dispatchers.Default) { target.engine.update(new, now) }
            }
            if (recording) recorder.accept(new, now)?.let { checkpoint(it) }
            device?.status(target != null && guidance.alert)
        }
    }

    fun lost() {
        queue.trySend {
            recorder.cut()
            route?.let { guidance = it.engine.weak() }
            device?.status()
        }
    }

    fun tick() {
        queue.trySend {
            val age = SystemClock.elapsedRealtime() - (fix?.at ?: -1)
            if ((fix == null || age > 10000) && route != null && guidance.state != Guidance.WAIT) guidance = route!!.engine.weak()
            if (recording && SystemClock.elapsedRealtime() - activeAnchor >= 15000) checkpoint(null)
            device?.status()
        }
    }

    fun attach(service: GpsService) { device = service }
    fun detach(service: GpsService) {
        if (device != service) return
        device = null
        if (active) {
            recording = false
            route = null
            error = "定位服务中断，已保留本地记录"
        }
    }
}

fun Location.asFix() = Fix(Point(latitude, if (longitude == 180.0) -180.0 else longitude,
    altitude.takeIf { hasAltitude() }, time), elapsedRealtimeNanos / 1_000_000,
    if (hasAccuracy()) accuracy else Float.NaN, speed.takeIf { hasSpeed() },
    bearing.takeIf { hasBearing() && (!hasBearingAccuracy() || bearingAccuracyDegrees <= 30f) })

class GpsService : Service(), LocationListener {
    private val sessions get() = (application as TrailApp).sessions
    private val gps by lazy { getSystemService(LocationManager::class.java) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                stopSelf()
                return
            }
            sessions.tick()
            handler.postDelayed(this, 5000)
        }
    }

    override fun onBind(intent: Intent?) = null
    override fun onCreate() {
        super.onCreate()
        sessions.attach(this)
        notifications.createNotificationChannel(NotificationChannel("gps", "定位会话", NotificationManager.IMPORTANCE_LOW))
        notifications.createNotificationChannel(NotificationChannel("alerts", "路线提醒", NotificationManager.IMPORTANCE_HIGH))
    }

    private fun notification(): Notification {
        val summary = buildList {
            if (sessions.recording) sessions.draft?.let {
                add(km(it.distance))
                add(elapsed(sessions.totalMillis()))
            }
            if (sessions.route != null) sessions.guidance.remaining?.let { add("剩余 " + km(it)) }
        }.joinToString("  ")
        val content = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val msg = buildList {
            if (sessions.recording) add(if (sessions.paused) "已暂停" else "正在记录")
            if (sessions.route != null) add(sessions.guidance.state.title)
        }.joinToString(" · ")
        val builder = NotificationCompat.Builder(this, "gps")
            .setSmallIcon(R.drawable.status).setOngoing(true).setOnlyAlertOnce(true)
            .setContentTitle("轻迹  " + msg).setContentIntent(content)
            .setContentText(summary.ifBlank { "点击查看地图及会话状态" })
        if (sessions.recording) {
            val id = sessions.draft!!.id
            val intent = Intent(this, GpsService::class.java)
                .setAction(if (sessions.paused) "resume" else "pause").putExtra("id", id)
            builder.addAction(0, if (sessions.paused) "继续" else "暂停",
                PendingIntent.getService(this, id.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE))
            val end = Intent(this, MainActivity::class.java).putExtra("finishId", id)
            builder.addAction(0, "结束", PendingIntent.getActivity(this, id.hashCode(), end, PendingIntent.FLAG_IMMUTABLE))
        }
        return builder.build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(1, notification())
            val id = intent?.getStringExtra("id")
            if (id != null) sessions.pause(id, intent.action == "pause")
            refresh()
        } catch (_: SecurityException) {
            stopSelf()
        } catch (_: IllegalArgumentException) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    fun refresh() {
        handler.removeCallbacks(tick)
        gps.removeUpdates(this)
        if (sessions.route == null) notifications.cancel(2)
        if (!sessions.active) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return
        }
        if (sessions.interval > 0) {
            try {
                gps.requestLocationUpdates(LocationManager.GPS_PROVIDER, sessions.interval, 0f, this)
            } catch (_: SecurityException) {
                stopSelf()
                return
            } catch (_: IllegalArgumentException) {
                stopSelf()
                return
            }
        }
        handler.post(tick)
    }

    fun status(alert: Boolean = false) {
        if (!sessions.active || !notifications.areNotificationsEnabled()) return
        notifications.notify(1, notification())
        if (alert) notifications.notify(2, NotificationCompat.Builder(this, "alerts")
            .setSmallIcon(R.drawable.status).setContentTitle(sessions.guidance.state.title)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE))
            .setContentText("请核对路线及周围环境").setAutoCancel(true).build())
        if (sessions.guidance.state == Guidance.ON) notifications.cancel(2)
    }

    override fun onLocationChanged(location: Location) = sessions.processLocation(location)
    override fun onProviderDisabled(provider: String) = sessions.lost()
    override fun onProviderEnabled(provider: String) {}
    @Deprecated("Legacy Android")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onDestroy() {
        handler.removeCallbacks(tick)
        gps.removeUpdates(this)
        notifications.cancel(2)
        sessions.detach(this)
        super.onDestroy()
    }
}
