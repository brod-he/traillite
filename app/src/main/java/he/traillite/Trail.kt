package he.traillite

import kotlin.math.*

data class Point(val lat: Double, val lon: Double, val elevation: Double? = null, val utc: Long? = null) {
    init {
        require(lat in -90.0..90.0 && lon >= -180 && lon < 180) { "坐标超出范围" }
        require(elevation?.isFinite() != false) { "无效海拔" }
    }

    fun distance(other: Point): Double {
        val a = sin(Math.toRadians(other.lat - lat) / 2).pow(2) +
            cos(Math.toRadians(lat)) * cos(Math.toRadians(other.lat)) *
            sin(Math.toRadians(other.lon - lon) / 2).pow(2)
        return 12_742_008.8 * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }
}

typealias Segment = List<Point>

fun Segment.metres(): Double = (1 until size).sumOf { this[it - 1].distance(this[it]) }

data class Waypoint(val name: String, val point: Point)

data class Trail(val name: String, val segments: List<Segment>, val marks: List<Waypoint> = emptyList()) {
    init { require(segments.isNotEmpty() && segments.all { it.isNotEmpty() }) { "没有轨迹点" } }
    val count get() = segments.sumOf { it.size }
    val metres by lazy { segments.sumOf { it.metres() } }
    val duration: Long? get() {
        var end = segments.first().first().utc ?: return null
        val start = end
        for (segment in segments) for (point in segment) {
            val t = point.utc ?: return null
            if (t < end) return null
            end = t
        }
        return end - start
    }
}

data class Fix(val point: Point, val at: Long, val accuracy: Float, val speed: Float? = null, val bearing: Float? = null) {
    fun valid(now: Long, limit: Float) = accuracy in 0f..limit && now - at in 0L..10_000L
}

data class Sample(val point: Point, val newSegment: Boolean, val delta: Double)

// Elapsed realtime controls sampling. Wall time is only used for GPX metadata.
class Recorder {
    private var seen = -1L
    private var validAt = -1L
    private var last: Fix? = null
    var paused = false
        private set

    fun pause(value: Boolean) {
        paused = value
        cut()
    }

    fun cut() { last = null }

    fun accept(fix: Fix, now: Long): Sample? {
        if (paused || fix.at <= seen || fix.at > now) return null
        seen = fix.at
        if (!fix.valid(now, 50f)) return null
        if (fix.at - validAt >= 30_000) cut()
        validAt = fix.at
        val prev = last
        val delta = prev?.point?.distance(fix.point) ?: 0.0
        if (prev != null && (delta < 3 || fix.at - prev.at < 2000)) return null
        last = fix
        return Sample(fix.point, prev == null, delta)
    }
}
