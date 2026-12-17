package he.traillite

import kotlin.math.*

// Approximate WGS84 -> GCJ-02 display transform adapted from gcoord 1.0.8.
// Copyright (c) 2018-present, Jiulong Hu. MIT license in docs/LICENSE-gcoord.txt.
// This bounding box is a heuristic, not a border polygon. Do not use for measurements.
internal fun gcjDisplay(point: Point): Point {
    if (point.lon !in 72.004..137.8347 || point.lat !in 0.8293..55.8271) return point
    val x = point.lon - 105
    val y = point.lat - 35
    val common = 40.0 / 3 * (sin(6*x*PI) + sin(2*x*PI))
    val lat = -100 + 2*x + 3*y + .2*y*y + .1*x*y + .2*sqrt(abs(x)) + common +
        (20*sin(y*PI) + 40*sin(y*PI/3) + 160*sin(y*PI/12) + 320*sin(y*PI/30)) * 2/3
    val lon = 300 + x + 2*y + .1*x*x + .1*x*y + .1*sqrt(abs(x)) + common +
        (20*sin(x*PI) + 40*sin(x*PI/3) + 150*sin(x*PI/12) + 300*sin(x*PI/30)) * 2/3
    val rad = Math.toRadians(point.lat)
    val e = .006693421622965823
    val a = 6378245.0
    val q = 1 - e*sin(rad)*sin(rad)
    return point.copy(lat = point.lat + Math.toDegrees(lat*q*sqrt(q)/(a*(1-e))),
        lon = point.lon + Math.toDegrees(lon*sqrt(q)/(a*cos(rad))))
}

// The camera stays in WGS84 across source changes. Only the drawing plane is offset.
internal class DisplayProjection(private val source: MapSource) {
    private val cache = HashMap<Point, World>()
    fun world(p: Point): World {
        if (!source.community) return p.world()
        if (cache.size > 110000) cache.clear()
        return cache.getOrPut(p) { gcjDisplay(p).world() }
    }
    fun camera(center: World) = if (source.community) gcjDisplay(center.point()).world() else center
    fun unproject(center: World) = if (source.community) cameraGps(center.point(), ::gcjDisplay).world() else center
}
