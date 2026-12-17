package he.traillite

import android.annotation.SuppressLint
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.*
import androidx.compose.runtime.*

// Display-only result. Neither the last-known cache nor network fixes enter Sessions.
data class MapReading(val fix: Fix, val label: String, val cached: Boolean = false)

class MapLocator(private val manager: LocationManager) {
    private val handler = Handler(Looper.getMainLooper())
    private var listener: LocationListener? = null
    private var waitingForService = false
    private val subscribed = mutableSetOf<String>()
    var reading by mutableStateOf<MapReading?>(null)
        private set
    var requestId by mutableIntStateOf(0)
        private set
    var searching by mutableStateOf(false)
        private set
    var failure by mutableStateOf<String?>(null)
        private set
    private val timeout = Runnable {
        val last = reading
        if (last == null || last.cached || SystemClock.elapsedRealtime() - last.fix.at > 10_000)
            failure = "未获得实时位置，请到开阔处重试"
        stop()
    }

    fun stop() {
        handler.removeCallbacks(timeout)
        val previous = listener
        listener = null
        if (previous != null) runCatching { manager.removeUpdates(previous) }
        subscribed.clear()
        searching = false
        waitingForService = false
    }

    fun serviceFix(fix: Fix?) {
        if (fix == null || !fix.valid(SystemClock.elapsedRealtime(), 50f)) return
        if (reading == null || fix.at >= (reading?.fix?.at ?: 0)) reading = null
        failure = null
        if (searching && waitingForService) stop()
    }

    fun display(service: Fix?, now: Long): MapReading? {
        val recent = reading
        if (service == null) return recent
        if (recent == null || service.at >= recent.fix.at ||
            (service.valid(now, 50f) && service.accuracy <= recent.fix.accuracy))
            return MapReading(service, "GPS")
        return recent
    }

    @SuppressLint("MissingPermission")
    fun start(precise: Boolean, reuseGps: Boolean) {
        requestId++
        if (searching) return
        failure = null
        reading = null
        searching = true
        val providers = buildList {
            if (precise) add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
        }.filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        waitingForService = reuseGps && LocationManager.GPS_PROVIDER in providers

        fun accept(location: Location, cached: Boolean) {
            val now = SystemClock.elapsedRealtime()
            val fix = runCatching { location.asFix() }.getOrNull() ?: return
            val age = now - fix.at
            if (fix.at <= 0L || age !in 0L..(if (cached) 120_000L else 10_000L) ||
                !fix.accuracy.isFinite() || fix.accuracy <= 0f || fix.accuracy > 20000f) return
            val last = reading
            if (last != null && last.cached == cached) {
                if (fix.at < last.fix.at) return
                if (now - last.fix.at <= 10_000 && fix.accuracy > last.fix.accuracy) return
            }
            val label = when {
                !precise -> "大致位置"
                location.provider == LocationManager.GPS_PROVIDER -> "GPS"
                location.provider == LocationManager.NETWORK_PROVIDER -> "网络定位"
                else -> "系统融合定位"
            }
            reading = MapReading(fix, label, cached)
            val awaitGps = location.provider == LocationManager.NETWORK_PROVIDER &&
                (waitingForService || LocationManager.GPS_PROVIDER in subscribed)
            if (!cached && (!precise || (!awaitGps && fix.accuracy <= 30f))) stop()
        }

        val request = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (listener === this) accept(location, false)
            }
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) {
                if (listener !== this) return
                subscribed.remove(provider)
                if (subscribed.isEmpty() && !waitingForService) {
                    failure = "系统定位已关闭，请开启后重试"
                    stop()
                }
            }
            @Deprecated("Legacy Android")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        listener = request
        for (provider in providers) {
            runCatching { manager.getLastKnownLocation(provider) }.getOrNull()?.let { accept(it, true) }
            if (provider == LocationManager.GPS_PROVIDER && waitingForService) continue
            try {
                manager.requestLocationUpdates(provider, 1000L, 0f, request, handler.looper)
                subscribed += provider
            } catch (_: SecurityException) {
                // Some devices restrict individual providers even with permission granted.
            } catch (_: IllegalArgumentException) {
                // Provider disappeared between the capability check and registration.
            }
        }
        if (subscribed.isEmpty() && !waitingForService) {
            failure = if (precise) "无法获取位置，请检查系统定位和权限"
                else "无法获取大致位置，请开启精确定位"
            stop()
        } else handler.postDelayed(timeout, 30_000L)
    }
}

internal fun Fix.mapZoom() = when {
    accuracy > 3000 -> 10
    accuracy > 600 -> 12
    accuracy > 120 -> 14
    else -> 15
}
