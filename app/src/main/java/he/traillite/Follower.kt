package he.traillite

import kotlin.math.*

enum class Guidance(val title: String) {
    WAIT("等待定位"), AMBIGUOUS("交叉路段，等待确认"), WEAK("定位不准，暂无法判断"), ON("沿线跟随"), AWAY("偏离路线"),
    OFF("已偏航"), FAR("严重偏航"), BACK("可能正在反向跟随"), ARRIVED("已到达终点")
}

data class Progress(
    val state: Guidance = Guidance.WAIT,
    val remaining: Double? = null,
    val offset: Double? = null,
    val alert: Boolean = false
)

class Follower(private val line: Segment) {
    private val prefix = DoubleArray(line.size)
    init {
        for (i in 1 until line.size) prefix[i] = prefix[i-1] + line[i-1].distance(line[i])
        require(prefix.isNotEmpty() && prefix.last() > 0) { "路线过短" }
    }
    val length = prefix.last()
    private var first: Double? = null
    private var previous: Double? = null
    private var lastAt = -1L
    private var outside: Long? = null
    private var reverse: Long? = null
    private var severity = 0
    private var returning = 0
    private var finish = 0
    private var advanced = false
    var progress = Progress()
        private set

    // Local tangent plane projection. Use the original geodesic segment lengths for progress.
    private data class Projection(val offset: Double, val along: Double, val bearing: Double)

    private fun project(fix: Fix): Projection? {
        val p = fix.point
        // At crossings, split near-equal candidates by along-route distance.
        // Prefer continuity, then reliable heading. Never join remote parts of a loop.
        val tolerance = min(8.0, fix.accuracy.toDouble()).coerceAtLeast(1.0)
        var alternative: Projection? = null
        var bearing = 0.0
        var best = Double.POSITIVE_INFINITY
        var along = 0.0
        val sx = 111195.08 * cos(Math.toRadians(p.lat))
        for (i in 1 until line.size) {
            val a = line[i-1]
            val b = line[i]
            val x = Math.IEEEremainder(p.lon - a.lon, 360.0) * sx
            val y = (p.lat - a.lat) * 111195.08
            val dx = Math.IEEEremainder(b.lon - a.lon, 360.0) * sx
            val dy = (b.lat - a.lat) * 111195.08
            val norm = dx * dx + dy * dy
            if (norm == 0.0) continue
            val fraction = ((x * dx + y * dy) / norm).coerceIn(0.0, 1.0)
            val offset = hypot(x - dx * fraction, y - dy * fraction)
            val s = prefix[i-1] + fraction * (prefix[i] - prefix[i-1])
            if (offset < best - tolerance) alternative = null
            else if (abs(offset-best) <= tolerance && abs(s-along) > 60) {
                val candidate = if (offset < best) Projection(best,along,bearing)
                    else Projection(offset,s,Math.toDegrees(atan2(dx,dy)))
                if (alternative == null || candidate.offset < alternative.offset) alternative = candidate
            }
            if (offset < best) {
                best = offset
                along = s
                bearing = Math.toDegrees(atan2(dx, dy))
            }
        }
        val nearest = Projection(best, along, bearing)
        val other = alternative ?: return nearest
        if (best > 30 || other.offset > min(30.0, best + tolerance) || abs(along-other.along) < 60) return nearest
        val prior = previous
        if (prior != null) {
            val gap = abs(along-prior) - abs(other.along-prior)
            if (abs(gap) > 25) return if (gap > 0) other else nearest
        }
        if (min(along,other.along) <= 20 && max(along,other.along) >= length - 20 && prior == null)
            return if (other.along < along) other else nearest
        val heading = fix.bearing
        if (heading != null && (fix.speed ?: 0f) >= 1f) {
            val diff = abs(Math.IEEEremainder(heading - bearing, 360.0)) -
                abs(Math.IEEEremainder(heading - other.bearing, 360.0))
            if (abs(diff) > 45.0) return if (diff > 0) other else nearest
        }
        return null
    }

    fun weak(): Progress {
        outside = null
        reverse = null
        returning = 0
        finish = 0
        if (progress.state != Guidance.ARRIVED) progress = Progress(Guidance.WEAK, progress.remaining)
        return progress.copy(alert = false)
    }

    fun update(fix: Fix, now: Long): Progress {
        if (progress.state == Guidance.ARRIVED || fix.at <= lastAt) return progress.copy(alert = false)
        if (fix.at - lastAt > 10_000) weak()
        lastAt = fix.at
        if (!fix.valid(now, 30f)) return weak()
        val projection = project(fix)
        if (projection == null) {
            weak()
            progress = Progress(Guidance.AMBIGUOUS, progress.remaining)
            return progress
        }
        val (d, s, direction) = projection
        progress = evaluate(fix, d, s, direction)
        return progress
    }

    private fun evaluate(fix: Fix, d: Double, s: Double, direction: Double): Progress {
        if (d > 30) {
            returning = 0
            reverse = null
            finish = 0
            val since = outside ?: fix.at.also { outside = it }
            val level = when {
                d > 80 -> 2
                fix.at - since >= 10_000 -> 1
                else -> 0
            }
            val notify = level > severity
            severity = max(severity, level)
            val status = when (severity) {
                2 -> Guidance.FAR
                1 -> Guidance.OFF
                else -> Guidance.AWAY
            }
            return Progress(status, progress.remaining, d, notify)
        }
        outside = null
        if (severity > 0) {
            returning = if (d <= 20) returning + 1 else 0
            if (returning < 2) return Progress(Guidance.OFF, progress.remaining, d)
            severity = 0
        }
        val prior = previous
        if (first == null) first = s
        previous = s
        if (s - first!! >= min(5.0, length / 2)) advanced = true
        val remaining = length - s
        finish = if (advanced && remaining < 30 && fix.point.distance(line.last()) < 30) finish + 1 else 0
        if (finish >= 2) return Progress(Guidance.ARRIVED, remaining, d, true)
        val angle = fix.bearing?.let { abs(Math.IEEEremainder(it - direction, 360.0)) }
        if (prior != null && s < prior && (fix.speed ?: 0f) >= 1f && angle != null && angle > 120) {
            val start = reverse ?: fix.at.also { reverse = it }
            if (fix.at - start >= 10_000) return Progress(Guidance.BACK, remaining, d)
        } else reverse = null
        return Progress(Guidance.ON, remaining, d)
    }
}
