package he.traillite

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class TrailTest {
    private fun p(x: Int, y: Int = 0) = Point(y / 111195.08, x / 111195.08)
    private fun fix(t: Long, x: Int, y: Int = 0, accuracy: Float = 5f) =
        Fix(p(x, y), t, accuracy, 1.5f)
    private fun route() = Follower(listOf(p(0), p(1000)))

    @Test fun pauseAndSignalLossCreateGaps() {
        val r = Recorder()
        assertTrue(r.accept(fix(0, 0), 0)!!.newSegment)
        assertNull(r.accept(fix(1000, 10), 1000))
        assertNull(r.accept(fix(2000, 2), 2000))
        assertNull(r.accept(fix(3000, 20, accuracy = 51f), 3000))
        assertEquals(10.0, r.accept(fix(4000, 10, accuracy = 50f), 4000)!!.delta, 0.01)
        r.pause(true)
        assertNull(r.accept(fix(6000, 200), 6000))
        r.pause(false)
        assertEquals(0.0, r.accept(fix(8000, 500), 8000)!!.delta, 0.0)
        assertNull(r.accept(fix(7000, 600), 8000))
        assertTrue(r.accept(fix(38000, 800), 38000)!!.newSegment)
    }

    @Test fun noBridgingWhilePaused() {
        val segments = listOf(listOf(p(0), p(1000)), listOf(p(1200), p(2200)))
        assertEquals(2000.0, Trail("步行", segments).metres, 0.1)
    }

    @Test fun gpxRoundtrip() {
        val trail = Trail("a & b <山>", listOf(listOf(Point(1.0, -2.2, 0.0, 100L)), listOf(p(10), p(20))))
        val out = ByteArrayOutputStream()
        Gpx.write(trail, out)
        val read = Gpx.read(out.toByteArray().inputStream()).single()
        assertEquals(trail, read)
        assertNull(read.duration)
    }

    @Test fun untrustedFiles() {
        for (doc in listOf("", "<gpx/>", "<gpx version='1.1'><rte/></gpx>",
            "<gpx version='1.1'><trk><trkseg><trkpt lat='NaN' lon='0'/></trkseg></trk></gpx>",
            " ".repeat(8189) + "<!DOCTYPE gpx><gpx version='1.1'><trk><trkseg><trkpt lat='0' lon='0'/></trkseg></trk></gpx>")) {
            assertThrows(RuntimeException::class.java) { Gpx.read(doc.byteInputStream()) }
        }
    }

    @Test fun multipleTracksAndNamespaces() {
        val trk = "<trk><trkseg><trkpt lat='3' lon='4'><time>2024-01-01T00:00:00Z</time></trkpt></trkseg></trk>"
        val gpx = "\uFEFF<gpx xmlns='http://www.topografix.com/GPX/1/0' version='1.0'>" + trk + trk + "</gpx>"
        val trails = Gpx.read(gpx.byteInputStream())
        assertEquals(2, trails.size)
        assertEquals(1704067200000L, trails.first().segments.first().first().utc)
    }

    @Test fun alertOnceThenUpgradeThenReturn() {
        val f = route()
        assertEquals(600.0, f.update(fix(0, 400), 0).remaining!!, 0.01)
        for (t in 2L..10L step 2)
            assertFalse(f.update(fix(t*1000, 500, 50), t*1000).alert)
        assertTrue(f.update(fix(12000, 500, 50), 12000).alert)
        assertFalse(f.update(fix(14000, 500, 50), 14000).alert)
        assertTrue(f.update(fix(16000, 500, 81), 16000).alert)
        assertEquals(600.0, f.progress.remaining!!, 0.01)
        assertFalse(f.update(fix(18000, 500, 90), 18000).alert)
        assertEquals(Guidance.OFF, f.update(fix(20000, 500), 20000).state)
        assertEquals(Guidance.ON, f.update(fix(22000, 500), 22000).state)
    }

    @Test fun weakOrStalePositionCannotAlert() {
        val f = route()
        f.update(fix(0, 0, 40), 0)
        assertEquals(Guidance.WEAK, f.update(fix(5000, 0, 100, 31f), 5000).state)
        assertFalse(f.update(fix(10000, 0, 40), 10000).alert)
        assertEquals(Guidance.WEAK, f.update(fix(11000, 0, 120), 22000).state)
    }

    @Test fun loopRequiresProgressAndArrivalIsOneShot() {
        val f = Follower(listOf(p(0), p(0, 100), p(100, 100), p(100), p(0)))
        listOf(p(0), p(0), p(0, 100), p(100, 100), p(100), p(10)).forEachIndexed { i, point ->
            val t = i * 2000L
            assertFalse(f.update(Fix(point, t, 5f), t).alert)
        }
        assertTrue(f.update(fix(12000, 0), 12000).alert)
        assertEquals(Guidance.ARRIVED, f.progress.state)
        assertFalse(f.update(fix(14000, 0), 14000).alert)
    }

    @Test fun sampleFileAndCoordinatePrecision() {
        val trail = java.io.File("../samples/walk.gpx").inputStream().use { Gpx.read(it).single() }
        assertEquals(11, trail.count)
        assertEquals(600000L, trail.duration)
        assertEquals(trail.segments.first().first().lat, trail.segments.first().last().lat, 0.0)
        val bytes = ByteArrayOutputStream()
        Gpx.write(Trail("point", listOf(listOf(Point(1e-8, 1e-8)))), bytes)
        assertTrue(bytes.toString("UTF-8").contains("0.00000001"))
    }

    @Test fun pointLimitIsInclusive() {
        val header = "<gpx version='1.1'><trk><trkseg>"
        val point = "<trkpt lat='1' lon='2'/>"
        val tail = "</trkseg></trk></gpx>"
        val full = header + point.repeat(Gpx.POINT_LIMIT)
        assertEquals(Gpx.POINT_LIMIT, Gpx.read((full+tail).byteInputStream()).single().count)
        assertThrows(IllegalArgumentException::class.java) {
            Gpx.read((full+point+tail).byteInputStream())
        }
    }

    @Test fun reverseRequiresReliableHeadingAndTenSeconds() {
        val f = route()
        for (i in 0..10) {
            val t = i * 2000L
            val bearing = if (i < 5) null else 270f
            val state = f.update(fix(t, 800 - i*10).copy(bearing = bearing), t).state
            assertEquals(if (i == 10) Guidance.BACK else Guidance.ON, state)
        }
        assertEquals(Guidance.ON, f.update(fix(22000, 800).copy(bearing = 90f), 22000).state)
    }

    @Test fun crossingDoesNotJumpBetweenBranches() {
        val crossed = listOf(p(-100,-100), p(100,100), p(-100,100), p(100,-100))
        val first = Follower(crossed)
        assertEquals(Guidance.AMBIGUOUS, first.update(fix(0,0),0).state)
        assertNull(first.progress.remaining)
        val second = Follower(crossed)
        val before = second.update(fix(0,-20,-20),0).remaining!!
        val after = second.update(fix(2000,1,-1),2000).remaining!!
        assertEquals(28.3, before - after, 2.0)
    }

    @Test fun waypointRoundTripPreservesNameAndTime() {
        val mark = Waypoint("垭口 <A> & 水源", Point(30.2,111.4,300.0,10000000))
        val trail = Trail("点位", listOf(listOf(p(1),p(2))), listOf(mark))
        val bytes = ByteArrayOutputStream()
        Gpx.write(trail, bytes)
        assertEquals(trail, Gpx.read(bytes.toByteArray().inputStream()).single())
    }

    @Test fun twoKilometreRecordingAndExport() {
        val rec = Recorder()
        val parts = mutableListOf<MutableList<Point>>()
        fun supply(at: Long, x: Int) {
            val added = rec.accept(fix(at,x), at) ?: return
            if (added.newSegment) parts.add(mutableListOf())
            parts.last().add(added.point)
        }
        for (i in 0..100) supply(i * 5000L, i * 10)
        rec.pause(true)
        supply(505000, 1100)
        rec.pause(false)
        for (i in 0..100) supply(510000 + i * 5000L, 1200 + i * 10)
        val bytes = ByteArrayOutputStream()
        Gpx.write(Trail("两公里", parts), bytes)
        val roundTrip = Gpx.read(bytes.toByteArray().inputStream()).single()
        assertEquals(202, roundTrip.count)
        assertEquals(2, roundTrip.segments.size)
        assertEquals(2000.0, roundTrip.metres, 0.1)
    }
}
