package he.traillite

import android.content.Context
import androidx.core.content.edit
import android.database.sqlite.SQLiteDatabase
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.StatFs
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.util.UUID
import kotlin.math.*

data class Tile(val z: Int, val x: Int, val y: Int) {
    val tms get() = (1 shl z) - 1 - y
    fun normalized() = copy(x = Math.floorMod(x, 1 shl z))
}

data class Region(
    val key: String, val label: String, val center: Point, val zoom: Int, val maxZoom: Int,
    val attribution: String, val bytes: Long, val created: Long
)

data class World(val x: Double, val y: Double) {
    fun point() = Point(Math.toDegrees(atan(sinh(PI * (1 - 2 * y.coerceIn(0.0, 1.0))))),
        (x - floor(x)) * 360 - 180)
}

fun Point.world() = World((lon + 180) / 360,
    (1 - asinh(tan(Math.toRadians(lat.coerceIn(-85.05112878, 85.05112878)))) / PI) / 2)

fun raster(bytes: ByteArray): ImageBitmap? {
    val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
    if (info.outWidth !in 1..512 || info.outHeight !in 1..512) return null
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}

data class Coverage(val west: Double, val north: Double, val east: Double, val south: Double) {
    // Count first so a world-sized selection never allocates millions of keys.
    private fun ranges(z: Int): Pair<IntRange, IntRange> {
        val n = 1 shl z
        val start = floor(west * n).toInt()
        val xs = start until min(start + n, ceil(east * n).toInt())
        val ys = floor(north * n).toInt().coerceIn(0, n) until ceil(south * n).toInt().coerceIn(0, n)
        return xs to ys
    }
    fun count(levels: IntRange): Long {
        require(!levels.isEmpty() && levels.first >= 0 && levels.last <= 22)
        return levels.sumOf { z ->
            val (xs, ys) = ranges(z)
            xs.count().toLong() * ys.count()
        }
    }
    fun tiles(levels: IntRange): Sequence<Tile> = sequence {
        require(count(levels) in 1..4000) { "请缩小区域或减少层级" }
        for (z in levels) {
            val (xs, ys) = ranges(z)
            for (x in xs) for (y in ys) yield(Tile(z, x, y).normalized())
        }
    }
}

data class Rendered(val bitmap: ImageBitmap, val credit: String)

class Atlas(private val context: Context) {
    private val dir get() = context.filesDir
    private val databases = linkedMapOf<String, SQLiteDatabase>()
    var packages by mutableStateOf<List<Region>>(emptyList())
        private set
    var damaged by mutableStateOf<List<String>>(emptyList())
        private set
    var view: Pair<Coverage, Int>? = null
    var online by mutableStateOf(context.getSharedPreferences("options", 0).getBoolean("osm", false))
        private set
    val network by lazy { OnlineTiles(context) }

    fun allowOnline(enabled: Boolean) {
        online = enabled
        context.getSharedPreferences("options", 0).edit { putBoolean("osm", enabled) }
        if (!enabled) network.stop()
    }

    private fun open(f: File) = SQLiteDatabase.openDatabase(f.path, null,
        SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)

    private fun describe(file: File, database: SQLiteDatabase): Region {
        val metadata = mutableMapOf<String, String>()
        database.rawQuery("SELECT substr(name,1,50),substr(value,1,256) FROM metadata LIMIT 100", null).use {
            while (it.moveToNext()) metadata[it.getString(0)] = it.getString(1).orEmpty()
        }
        require(metadata["format"] in listOf("png","jpg","jpeg","webp")) { "仅支持栅格 MBTiles" }
        require(metadata["scheme"] != "xyz") { "仅支持 TMS 行号" }
        val zooms = database.rawQuery("SELECT min(zoom_level),max(zoom_level) FROM tiles", null).use {
            it.moveToFirst()
            it.getInt(0)..it.getInt(1)
        }
        require(zooms.first >= 0 && zooms.last <= 22)
        return database.rawQuery("""SELECT tile_column,tile_row,tile_data FROM tiles
            WHERE zoom_level=? AND length(tile_data) BETWEEN 1 AND 1500000 LIMIT 1""", arrayOf(zooms.first.toString())).use {
            require(it.moveToFirst()) { "离线包没有可读取的瓦片" }
            require(raster(it.getBlob(2)) != null) { "瓦片格式错误或尺寸过大" }
            val n = 1 shl zooms.first
            require(it.getInt(0) in 0 until n && it.getInt(1) in 0 until n)
            val center = World((it.getInt(0) + 0.5) / n, 1 - (it.getInt(1) + 0.5) / n)
            val credit = metadata["attribution"].orEmpty().replace(Regex("<[^>]+>"), "")
            Region(file.name, metadata["name"] ?: "本地地图", center.point(), zooms.first, zooms.last,
                credit, file.length(), file.lastModified())
        }
    }

    @Synchronized fun load(): Region? {
        databases.values.forEach { it.close() }
        databases.clear()
        val bad = mutableListOf<String>()
        val files = dir.listFiles().orEmpty().filter { it.extension == "mbtiles" }.sortedByDescending { it.lastModified() }
        packages = files.mapNotNull { file ->
            try {
                val db = open(file)
                try {
                    describe(file, db).also { databases[file.name] = db }
                } catch (e: Exception) { db.close(); throw e }
            } catch (_: Exception) {
                bad += file.name
                null
            }
        }
        damaged = bad
        return packages.firstOrNull()
    }

    fun importFile(uri: Uri): Region {
        val temp = File.createTempFile("import-", ".tmp", dir)
        try {
            requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                temp.outputStream().use { out ->
                    val buffer = ByteArray(65536)
                    val space = StatFs(dir.path)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        space.restat(dir.path)
                        require(space.availableBytes > 100_000_000 + n) { "请预留 100 MB 空间" }
                        out.write(buffer, 0, n)
                    }
                    out.fd.sync()
                }
            }
            return publish(temp)
        } finally { temp.delete() }
    }

    @Synchronized fun publish(temp: File): Region {
        open(temp).use { describe(temp, it) }
        val target = File(dir, UUID.randomUUID().toString() + ".mbtiles")
        check(temp.renameTo(target))
        load()
        return packages.first { it.key == target.name }
    }

    @Synchronized fun delete(key: String) {
        require(key in databases || key in damaged)
        databases.remove(key)?.close()
        val file = File(dir, key)
        check(!file.exists() || file.delete()) { "离线包删除失败" }
        load()
    }

    @Synchronized fun read(tile: Tile, preferred: String? = null): Rendered? {
        if (tile.y !in 0 until (1 shl tile.z)) return null
        val args = arrayOf(tile.z.toString(), tile.normalized().x.toString(), tile.tms.toString())
        val sql = """SELECT tile_data FROM tiles WHERE zoom_level=? AND tile_column=?
            AND tile_row=? AND length(tile_data) BETWEEN 1 AND 1500000 LIMIT 1"""
        for (pack in packages.sortedByDescending { it.key == preferred }) {
            if (tile.z !in pack.zoom..pack.maxZoom) continue
            val bitmap = runCatching {
                databases[pack.key]?.rawQuery(sql, args)?.use { c ->
                    if (c.moveToFirst()) raster(c.getBlob(0)) else null
                }
            }.getOrNull()
            if (bitmap != null) return Rendered(bitmap, pack.attribution)
        }
        return null
    }
}
