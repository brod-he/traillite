package he.traillite

import android.util.LruCache
import okhttp3.*
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

// Interactive pilot layers only, based on the URL patterns in Leaflet.ChineseTmsProviders.
// The community examples carry no guarantee of service availability or redistribution rights.
internal fun communityUrl(source: MapSource, tile: Tile, labels: Boolean = false): HttpUrl {
    require(source.community && tile.z in source.levels && tile.y in 0 until (1 shl tile.z))
    require(!labels || source == MapSource.HYBRID)
    val t = tile.normalized()
    val url = HttpUrl.Builder().scheme("https")
    if (source == MapSource.GEOQ) {
        return url.host("map.geoq.cn").addPathSegments("ArcGIS/rest/services/ChinaOnlineCommunity/MapServer/tile")
            .addPathSegment(t.z.toString()).addPathSegment(t.y.toString()).addPathSegment(t.x.toString()).build()
    }
    val street = source == MapSource.ROADS
    val host = if (street) "webrd01.is.autonavi.com" else "webst01.is.autonavi.com"
    url.host(host).addPathSegment("appmaptile")
    if (street) url.addQueryParameter("lang", "zh_cn").addQueryParameter("size","1").addQueryParameter("scale","1")
    return url.addQueryParameter("style", if (street || labels) "8" else "6")
        .addQueryParameter("x", t.x.toString()).addQueryParameter("y", t.y.toString())
        .addQueryParameter("z", t.z.toString()).build()
}

class CommunityTiles(client: OkHttpClient = OkHttpClient()) {
    private val http = client.newBuilder().dispatcher(Dispatcher()).cache(null).followRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(8, TimeUnit.SECONDS).build()
    private val recent = LruCache<Pair<MapSource, Tile>, Rendered>(16)
    private val blockedUntil = ConcurrentHashMap<Provider, Long>()

    fun stop() {
        http.dispatcher.cancelAll()
        recent.evictAll()
    }

    fun get(source: MapSource, tile: Tile, active: () -> Boolean): Rendered {
        val provider = source.provider
        val key = source to tile.normalized()
        if (!active()) throw IOException()
        recent.get(key)?.let { return it }
        fun fetch(labels: Boolean): androidx.compose.ui.graphics.ImageBitmap {
            if (!active()) throw IOException()
            if ((blockedUntil[provider] ?: 0) > System.currentTimeMillis())
                throw TileFailure("服务暂停，请切换图源")
            val request = Request.Builder().url(communityUrl(source, tile, labels))
                .header("User-Agent", AGENT).build()
            return http.newCall(request).execute().use { response ->
                when (response.code) {
                    401, 403, 429, 503 -> {
                        val wait = response.header("Retry-After")?.toLongOrNull()?.coerceIn(60,86400) ?: 3600L
                        blockedUntil[provider] = System.currentTimeMillis() + wait * 1000
                        throw TileFailure("服务拒绝或限流，请切换图源")
                    }
                }
                val bytes = response.imageBytes() ?: throw TileFailure("图源不可用，请切换图源")
                raster(bytes) ?: throw TileFailure("图源返回无效图片")
            }
        }
        val base = fetch(false)
        val overlay = if (source == MapSource.HYBRID) fetch(true) else null
        val credit = if (provider == Provider.GEOQ) "© GeoQ 智图" else "© 高德地图"
        val result = Rendered(base, credit, overlay)
        if (active()) recent.put(key, result)
        return result
    }
}
