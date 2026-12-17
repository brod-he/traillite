package he.traillite

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.StatFs
import androidx.work.*
import kotlinx.coroutines.*
import okhttp3.*
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

internal const val AGENT = "TrailLite/" + BuildConfig.VERSION_NAME + " (+https://github.com/brod-he/traillite)"
const val OSM_CREDIT = "© OpenStreetMap contributors"
private val client = OkHttpClient.Builder().followRedirects(false)
    .callTimeout(12, TimeUnit.SECONDS).build()

internal fun Response.imageBytes(): ByteArray? {
    if (!isSuccessful) return null
    val source = body?.source() ?: return null
    if (source.request(1_500_001L)) return null
    return source.readByteArray()
}

// Public tiles are only requested for visible cells, never by the offline worker.
class OnlineTiles(private val context: Context) {
    private val cache = Cache(File(context.cacheDir, "interactive"), 128L * 1024 * 1024)
    private val http = client.newBuilder().cache(cache).dispatcher(Dispatcher()).build()
    private val offline = CacheControl.Builder().onlyIfCached().maxStale(365, TimeUnit.DAYS).build()
    private var backoff = 0L
    val tianditu = Tianditu()
    val community = CommunityTiles()
    fun stop() { http.dispatcher.cancelAll(); tianditu.stop(); community.stop() }
    fun clear() = cache.evictAll()
    fun get(tile: Tile): Rendered? {
        val key = tile.normalized()
        if (key.z !in 0..19 || key.y !in 0 until (1 shl key.z)) return null
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val connected = cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val request = Request.Builder().url("https://tile.openstreetmap.org/${key.z}/${key.x}/${key.y}.png")
            .header("User-Agent", AGENT)
        if (!connected || System.currentTimeMillis() < backoff) request.cacheControl(offline)
        return http.newCall(request.build()).execute().use {
            if (it.code in listOf(403, 429, 503)) backoff = System.currentTimeMillis() +
                (it.header("Retry-After")?.toLongOrNull()?.coerceIn(60,86400) ?: 3600L) * 1000
            it.imageBytes()?.let(::raster)?.let { bitmap -> Rendered(bitmap, OSM_CREDIT) }
        }
    }
}

data class AreaRequest(val area: Coverage, val levels: IntRange, val name: String) {
    val count get() = area.count(levels)
    val estimate get() = count * 40_960L + 65_536L
    fun encode() = workDataOf("west" to area.west, "east" to area.east,
        "north" to area.north, "south" to area.south, "min" to levels.first,
        "max" to levels.last, "name" to name, "host" to BuildConfig.TILE_HOST)
    companion object {
        fun decode(d: Data) = AreaRequest(Coverage(d.getDouble("west",0.0), d.getDouble("north",0.0),
            d.getDouble("east",0.0), d.getDouble("south",0.0)),
            d.getInt("min",0)..d.getInt("max",0), d.getString("name").orEmpty())
    }
}

// A partial package is never visible to the renderer. Each completed key is its own checkpoint.
class PackageWriter(path: File, request: AreaRequest, attribution: String) : java.io.Closeable {
    private val db = SQLiteDatabase.openOrCreateDatabase(path, null)
    init {
        db.execSQL("CREATE TABLE IF NOT EXISTS metadata(name TEXT PRIMARY KEY,value TEXT)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS tiles(zoom_level INTEGER, tile_column INTEGER,
            tile_row INTEGER, tile_data BLOB, PRIMARY KEY(zoom_level,tile_column,tile_row))""")
        mapOf("name" to request.name, "format" to "png", "attribution" to attribution,
            "minzoom" to request.levels.first.toString(), "maxzoom" to request.levels.last.toString()).forEach {
            db.execSQL("INSERT OR REPLACE INTO metadata VALUES(?,?)", arrayOf(it.key, it.value))
        }
    }
    fun has(t: Tile): Boolean = db.rawQuery(
        "SELECT 1 FROM tiles WHERE zoom_level=? AND tile_column=? AND tile_row=?",
        arrayOf(t.z.toString(), t.x.toString(), t.tms.toString())).use { it.moveToFirst() }
    fun add(t: Tile, bytes: ByteArray) {
        require(bytes.size in 1..1_500_000 && raster(bytes) != null) { "瓦片校验未通过" }
        db.execSQL("INSERT OR REPLACE INTO tiles VALUES(?,?,?,?)", arrayOf<Any>(t.z,t.x,t.tms,bytes))
    }
    fun verify(count: Long) {
        db.rawQuery("SELECT count(*) FROM tiles", null).use {
            check(it.moveToFirst() && it.getLong(0) == count)
        }
        db.rawQuery("PRAGMA quick_check", null).use { check(it.moveToFirst() && it.getString(0) == "ok") }
    }
    override fun close() = db.close()
}

class AreaWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as TrailApp
        val host = BuildConfig.TILE_HOST
        if (host.isBlank() || host != inputData.getString("host") || host.endsWith("openstreetmap.org"))
            return@withContext Result.failure(workDataOf("reason" to "未配置获准离线下载的图源"))
        val req = AreaRequest.decode(inputData)
        val part = File(app.filesDir, "area-${id}.partdb")
        try {
            val space = StatFs(app.filesDir.path)
            PackageWriter(part, req, BuildConfig.TILE_CREDIT).use { out ->
                var done = 0
                for (tile in req.area.tiles(req.levels)) {
                    ensureActive()
                    if (!out.has(tile)) {
                        space.restat(app.filesDir.path)
                        check(space.availableBytes >= 102_000_000) { "存储不足，请清理后重试" }
                        val url = "https://$host/${tile.z}/${tile.x}/${tile.y}.png"
                        val call = client.newCall(Request.Builder().url(url).header("User-Agent", AGENT).build())
                        call.execute().use { response ->
                            if (response.code >= 500) throw IOException()
                            check(response.isSuccessful) { "图源返回 ${response.code}，请核对授权或限流" }
                            out.add(tile, requireNotNull(response.imageBytes()))
                        }
                        delay(250)
                    }
                    done++
                    if (done % 8 == 0 || done.toLong() == req.count)
                        setProgress(workDataOf("done" to done, "count" to req.count))
                }
                out.verify(req.count)
            }
            ensureActive()
            app.atlas.publish(part)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            if (runAttemptCount < 3) Result.retry() else Result.failure(workDataOf("reason" to "网络中断，已保留进度"))
        } catch (_: Exception) {
            Result.failure(workDataOf("reason" to "下载失败，请检查图源、存储和图片格式"))
        }
    }
}
