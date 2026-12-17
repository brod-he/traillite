package he.traillite

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import kotlin.math.*

data class Tile(val z: Int, val x: Int, val y: Int)
data class Region(val label: String, val center: Point, val zoom: Int, val attribution: String)
data class World(val x: Double, val y: Double) {
    fun point() = Point(Math.toDegrees(atan(sinh(PI * (1 - 2 * y.coerceIn(0.0, 1.0))))),
        (x - floor(x)) * 360 - 180)
}

fun Point.world() = World((lon + 180) / 360,
    (1 - asinh(tan(Math.toRadians(lat.coerceIn(-85.05112878, 85.05112878)))) / PI) / 2)

class Atlas(private val context: Context) {
    private val path = File(context.filesDir, "region.mbtiles")
    private var db: SQLiteDatabase? = null
    private fun open(f: File) = SQLiteDatabase.openDatabase(f.path, null,
        SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)

    private fun describe(database: SQLiteDatabase): Region {
        val metadata = mutableMapOf<String, String>()
        database.rawQuery("SELECT substr(name,1,50),substr(value,1,256) FROM metadata LIMIT 100", null).use {
            while (it.moveToNext()) metadata[it.getString(0)] = it.getString(1).orEmpty()
        }
        require(metadata["format"] in listOf("png","jpg","jpeg","webp")) { "仅支持栅格 MBTiles" }
        require(metadata["scheme"] != "xyz") { "仅支持 TMS 行号" }
        return database.rawQuery("SELECT zoom_level,tile_column,tile_row FROM tiles ORDER BY zoom_level LIMIT 1", null).use {
            require(it.moveToFirst()) { "离线包没有瓦片" }
            val z = it.getInt(0)
            require(z in 0..22)
            val n = 1 shl z
            val center = World((it.getInt(1) + 0.5) / n, 1 - (it.getInt(2) + 0.5) / n)
            Region(metadata["name"] ?: "本地地图", center.point(), z, metadata["attribution"].orEmpty())
        }
    }

    @Synchronized fun load(): Region? {
        if (!path.exists()) return null
        val next = open(path)
        try {
            val region = describe(next)
            db?.close()
            db = next
            return region
        } catch (e: Exception) {
            next.close()
            throw e
        }
    }

    fun importFile(uri: Uri): Region {
        val temp = File(context.filesDir, "region.tmp")
        try {
            requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                temp.outputStream().use { out ->
                    val buffer = ByteArray(65536)
                    val space = android.os.StatFs(context.filesDir.path)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        space.restat(context.filesDir.path)
                        require(space.availableBytes > 100_000_000 + n) { "请预留 100 MB 空间" }
                        out.write(buffer, 0, n)
                    }
                    out.fd.sync()
                }
            }
            open(temp).use { describe(it) }
            return synchronized(this) {
                check(temp.renameTo(path))
                requireNotNull(load())
            }
        } finally { temp.delete() }
    }

    @Synchronized fun delete() {
        db?.close()
        db = null
        check(!path.exists() || path.delete())
    }

    @Synchronized fun read(tile: Tile): ImageBitmap? {
        val n = 1 shl tile.z
        if (tile.y !in 0 until n) return null
        val args = arrayOf(tile.z.toString(), Math.floorMod(tile.x, n).toString(), (n-1-tile.y).toString())
        val sql = """SELECT tile_data FROM tiles WHERE zoom_level=? AND tile_column=?
            AND tile_row=? AND length(tile_data) BETWEEN 1 AND 1500000 LIMIT 1"""
        return db?.rawQuery(sql, args)?.use { c ->
            if (!c.moveToFirst()) return null
            val bytes = c.getBlob(0)
            val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
            if (info.outWidth !in 1..512 || info.outHeight !in 1..512) return null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }
    }
}
