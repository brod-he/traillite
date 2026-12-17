package he.traillite

import android.util.LruCache
import okhttp3.*
import java.io.IOException
import java.util.concurrent.TimeUnit

// National Map Web Mercator matrix uses north-origin XYZ. Do not invert Y as in MBTiles.
fun tdtUrl(selection: Selection, tile: Tile, annotation: Boolean): HttpUrl {
    val source = selection.source
    require(source.provider == Provider.TDT && selection.token.isNotEmpty())
    require(tile.z in source.levels && tile.y in 0 until (1 shl tile.z))
    val t = tile.normalized()
    val layer = if (annotation) source.labels else source.baseLayer
    return HttpUrl.Builder().scheme("https").host("t" + ((t.x + t.y) % 8) + ".tianditu.gov.cn")
        .addPathSegment(layer + "_w").addPathSegment("wmts")
        .addQueryParameter("SERVICE", "WMTS").addQueryParameter("VERSION", "1.0.0")
        .addQueryParameter("REQUEST", "GetTile").addQueryParameter("LAYER", layer)
        .addQueryParameter("STYLE", "default").addQueryParameter("TILEMATRIXSET", "w")
        .addQueryParameter("FORMAT", "tiles").addQueryParameter("TILEMATRIX", t.z.toString())
        .addQueryParameter("TILECOL", t.x.toString()).addQueryParameter("TILEROW", t.y.toString())
        .addQueryParameter("tk", selection.token).build()
}

class TileFailure(val hint: String) : IOException(hint)

// No disk cache or redirects. The service token is a query parameter.
class Tianditu(client: OkHttpClient = OkHttpClient()) {
    private val http = client.newBuilder().dispatcher(Dispatcher()).cache(null)
        .followRedirects(false).callTimeout(10, TimeUnit.SECONDS).build()
    private val recent = LruCache<Pair<MapSource, Tile>, Rendered>(24)
    @Volatile private var retryAt = 0L
    fun stop() {
        http.dispatcher.cancelAll()
        recent.evictAll()
    }

    fun get(selection: Selection, tile: Tile, active: () -> Boolean): Rendered {
        val key = selection.source to tile.normalized()
        recent.get(key)?.let { return it }
        fun layer(annotation: Boolean): androidx.compose.ui.graphics.ImageBitmap {
            if (!active()) throw IOException()
            if (System.currentTimeMillis() < retryAt) throw TileFailure("天地图限流，请稍后重试")
            val request = Request.Builder().url(tdtUrl(selection, tile, annotation)).header("User-Agent", AGENT).build()
            return http.newCall(request).execute().use { response ->
                when (response.code) {
                    401, 403 -> throw TileFailure("请检查天地图 Key 和授权")
                    429, 503 -> {
                        retryAt = System.currentTimeMillis() +
                            (response.header("Retry-After")?.toLongOrNull()?.coerceIn(30,3600) ?: 60L) * 1000
                        throw TileFailure("天地图限流，请稍后重试")
                    }
                }
                response.imageBytes()?.let(::raster) ?: throw TileFailure("请检查天地图 Key 或覆盖范围")
            }
        }
        val result = Rendered(layer(false), "天地图 · 国家地理信息公共服务平台", layer(true))
        if (active()) recent.put(key, result)
        return result
    }
}
