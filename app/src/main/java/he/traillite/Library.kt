package he.traillite

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import java.io.File
import java.util.UUID

data class Entry(
    val id: String,
    val name: String,
    val activity: String,
    val note: String,
    val created: Long,
    val duration: Long?,
    val metres: Double,
    val imported: Boolean,
    val count: Int,
    val active: Long?
)

data class Draft(val id: String, val start: Long, val last: Long, val segments: List<Segment>, val active: Long = 0,
    val marks: List<Waypoint> = emptyList(), val distance: Double = segments.sumOf { it.metres() },
    val total: Long = (last - start).coerceAtLeast(active))

class Library(private val context: Context) : SQLiteOpenHelper(context, "trails.db", null, 3) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE trails(id TEXT PRIMARY KEY,name TEXT,activity TEXT,note TEXT,
            created INTEGER,duration INTEGER,metres REAL,imported INTEGER,count INTEGER,active INTEGER)""")
        db.execSQL("CREATE TABLE draft(id TEXT PRIMARY KEY,start INTEGER,last INTEGER,active INTEGER,total INTEGER NOT NULL DEFAULT 0)")
        createWaypoints(db)
        db.execSQL("CREATE TABLE samples(lat REAL,lon REAL,ele REAL,utc INTEGER,first INTEGER)")
    }

    private fun createWaypoints(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE draft_marks(name TEXT,lat REAL,lon REAL,ele REAL,utc INTEGER)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createWaypoints(db)
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE draft ADD COLUMN total INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE draft SET total=max(last-start,active,0)")
        }
    }

    fun mark(id: String, waypoint: Waypoint) {
        writableDatabase.transaction {
            check(rawQuery("SELECT 1 FROM draft WHERE id=?", arrayOf(id)).use { it.moveToFirst() })
            val p = waypoint.point
            execSQL("INSERT INTO draft_marks VALUES(?,?,?,?,?)", arrayOf<Any?>(
                waypoint.name, p.lat, p.lon, p.elevation, p.utc))
        }
    }

    fun list(): List<Entry> = readableDatabase.rawQuery("SELECT * FROM trails ORDER BY created DESC", null).use { c ->
        buildList {
            while (c.moveToNext()) {
                add(Entry(c.getString(0), c.getString(1), c.getString(2), c.getString(3),
                    c.getLong(4), if (c.isNull(5)) null else c.getLong(5),
                    c.getDouble(6), c.getInt(7) == 1, c.getInt(8), if (c.isNull(9)) null else c.getLong(9)))
            }
        }
    }

    fun create(id: String, start: Long) {
        check(android.os.StatFs(context.filesDir.path).availableBytes >= 100_000_000 && context.filesDir.canWrite()) { "可用空间不足 100 MB，请先清理" }
        writableDatabase.transaction {
            check(!hasDraft()) { "请先处理上次记录" }
            execSQL("INSERT INTO draft(id,start,last,active) VALUES(?,?,?,0)", arrayOf<Any>(id, start, start))
        }
    }

    private fun hasDraft() = readableDatabase.rawQuery("SELECT id FROM draft", null).use { it.moveToFirst() }

    fun append(id: String, sample: Sample?, now: Long, active: Long, total: Long) {
        require(total >= active && active >= 0)
        writableDatabase.transaction {
            check(update("draft", android.content.ContentValues().apply { put("last", now); put("active", active); put("total", total) },
                "id=?", arrayOf(id)) == 1)
            sample?.run {
                execSQL("INSERT INTO samples VALUES(?,?,?,?,?)", arrayOf<Any?>(point.lat, point.lon,
                    point.elevation, point.utc, if (newSegment) 1 else 0))
            }
        }
    }

    fun draft(): Draft? = readableDatabase.rawQuery("SELECT * FROM draft", null).use { row ->
        if (!row.moveToFirst()) return null
        val segments = mutableListOf<MutableList<Point>>()
        readableDatabase.rawQuery("SELECT * FROM samples ORDER BY rowid", null).use { c ->
            while (c.moveToNext()) {
                if (c.getInt(4) == 1 || segments.isEmpty()) segments.add(mutableListOf())
                segments.last().add(Point(c.getDouble(0), c.getDouble(1),
                    if (c.isNull(2)) null else c.getDouble(2), c.getLong(3)))
            }
        }
        val marks = readableDatabase.rawQuery("SELECT * FROM draft_marks ORDER BY rowid", null).use { c ->
            buildList {
                while (c.moveToNext()) add(Waypoint(c.getString(0), Point(c.getDouble(1), c.getDouble(2),
                    if (c.isNull(3)) null else c.getDouble(3), c.getLong(4))))
            }
        }
        Draft(row.getString(0), row.getLong(1), row.getLong(2), segments, row.getLong(3), marks, total = row.getLong(4))
    }

    private fun SQLiteDatabase.clearDraft(id: String) {
        check(delete("draft", "id=?", arrayOf(id)) == 1)
        delete("samples", null, null)
        delete("draft_marks", null, null)
    }

    fun discard(id: String) {
        writableDatabase.transaction { clearDraft(id) }
        file(id).delete()
    }

    private fun file(id: String) = File(context.filesDir, id + ".gpx")

    fun open(entry: Entry): Trail = file(entry.id).inputStream().use {
        Gpx.read(it).single().copy(name = entry.name)
    }

    @Synchronized fun save(trail: Trail, activity: String, note: String, draft: Draft? = null): Entry {
        require(trail.name.isNotBlank() && trail.name.length <= 1024) { "请填写有效名称" }
        val entry = Entry(draft?.id ?: UUID.randomUUID().toString(), trail.name, activity, note,
            System.currentTimeMillis(), draft?.total ?: trail.duration,
            trail.metres, draft == null, trail.count, draft?.active)
        val temp = File(context.filesDir, entry.id + ".part")
        if (draft != null) check(readableDatabase.rawQuery("SELECT 1 FROM draft WHERE id=?", arrayOf(entry.id))
            .use { it.moveToFirst() }) { "该草稿已处理" }
        try {
            temp.outputStream().use { Gpx.write(trail, it); it.fd.sync() }
            temp.inputStream().use {
                check(Gpx.read(it).single() == trail) { "轨迹校验失败" }
            }
            check(temp.renameTo(file(entry.id))) { "无法写入轨迹文件" }
            writableDatabase.transaction {
                execSQL("INSERT INTO trails VALUES(?,?,?,?,?,?,?,?,?,?)", arrayOf<Any?>(entry.id, entry.name,
                    activity, note, entry.created, entry.duration, entry.metres, if (entry.imported) 1 else 0, entry.count, entry.active))
                if (draft != null) clearDraft(draft.id)
            }
        } finally {
            temp.delete()
        }
        return entry
    }

    fun edit(entry: Entry) {
        require(entry.name.isNotBlank())
        writableDatabase.execSQL("UPDATE trails SET name=?,activity=?,note=? WHERE id=?",
            arrayOf(entry.name, entry.activity, entry.note, entry.id))
    }

    fun delete(entry: Entry) {
        val f = file(entry.id)
        check(!f.exists() || f.delete()) { "清理文件失败，请重试" }
        writableDatabase.delete("trails", "id=?", arrayOf(entry.id))
    }
}
