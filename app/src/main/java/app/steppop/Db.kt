package app.steppop

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class DayRow(val day: Long, val steps: Int, val goal: Int, val bestCombo: Int)

data class Photo(val id: Long, val day: Long, val ts: Long, val file: String)

data class TrackPoint(val ts: Long, val lat: Double, val lon: Double)

/** Local SQLite storage. Days are stored as epoch days (LocalDate.toEpochDay()). */
class Db private constructor(context: Context) :
    SQLiteOpenHelper(context, "steppop.db", null, 2) {

    companion object {
        @Volatile
        private var inst: Db? = null

        fun get(context: Context): Db =
            inst ?: synchronized(this) { inst ?: Db(context.applicationContext).also { inst = it } }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE days(day INTEGER PRIMARY KEY, steps INTEGER NOT NULL DEFAULT 0, " +
                "goal INTEGER NOT NULL DEFAULT 0, best_combo INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE hours(day INTEGER NOT NULL, hour INTEGER NOT NULL, " +
                "steps INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(day, hour))"
        )
        db.execSQL(
            "CREATE TABLE photos(id INTEGER PRIMARY KEY AUTOINCREMENT, day INTEGER NOT NULL, " +
                "ts INTEGER NOT NULL, file TEXT NOT NULL)"
        )
        db.execSQL("CREATE INDEX photos_day ON photos(day)")
        db.execSQL("CREATE TABLE meta(k TEXT PRIMARY KEY, v INTEGER NOT NULL)")
        createTrack(db)
    }

    private fun createTrack(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS track(day INTEGER NOT NULL, ts INTEGER NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS track_day ON track(day, ts)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createTrack(db)
    }

    fun addTrackPoint(day: Long, ts: Long, lat: Double, lon: Double) {
        writableDatabase.execSQL("INSERT INTO track(day, ts, lat, lon) VALUES(?, ?, ?, ?)", arrayOf<Any>(day, ts, lat, lon))
    }

    fun track(day: Long): List<TrackPoint> {
        val out = ArrayList<TrackPoint>()
        readableDatabase.rawQuery("SELECT ts, lat, lon FROM track WHERE day = ? ORDER BY ts", arrayOf(day.toString())).use { c ->
            while (c.moveToNext()) out.add(TrackPoint(c.getLong(0), c.getDouble(1), c.getDouble(2)))
        }
        return out
    }

    /**
     * Adds counted steps and saves the hardware-counter position in ONE transaction, so a crash can
     * never count the same steps twice or lose them.
     */
    fun flushSteps(
        day: Long, hours: IntArray, total: Int, goal: Int, bestCombo: Int,
        counter: Long, bootCount: Int,
    ) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("INSERT OR IGNORE INTO days(day) VALUES(?)", arrayOf<Any>(day))
            db.execSQL(
                "UPDATE days SET steps = steps + ?, goal = ?, best_combo = MAX(best_combo, ?) WHERE day = ?",
                arrayOf<Any>(total, goal, bestCombo, day)
            )
            for (h in 0 until 24) {
                if (hours[h] <= 0) continue
                db.execSQL("INSERT OR IGNORE INTO hours(day, hour) VALUES(?, ?)", arrayOf<Any>(day, h))
                db.execSQL(
                    "UPDATE hours SET steps = steps + ? WHERE day = ? AND hour = ?",
                    arrayOf<Any>(hours[h], day, h)
                )
            }
            putMeta(db, "last_counter", counter)
            putMeta(db, "last_boot", bootCount.toLong())
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun putMeta(db: SQLiteDatabase, k: String, v: Long) {
        db.execSQL("INSERT OR REPLACE INTO meta(k, v) VALUES(?, ?)", arrayOf<Any>(k, v))
    }

    fun meta(k: String, def: Long): Long =
        readableDatabase.rawQuery("SELECT v FROM meta WHERE k = ?", arrayOf(k)).use { c ->
            if (c.moveToFirst()) c.getLong(0) else def
        }

    fun setGoal(day: Long, goal: Int) {
        val db = writableDatabase
        db.execSQL("INSERT OR IGNORE INTO days(day) VALUES(?)", arrayOf<Any>(day))
        db.execSQL("UPDATE days SET goal = ? WHERE day = ?", arrayOf<Any>(goal, day))
    }

    fun day(day: Long): DayRow? =
        readableDatabase.rawQuery(
            "SELECT day, steps, goal, best_combo FROM days WHERE day = ?", arrayOf(day.toString())
        ).use { c -> if (c.moveToFirst()) DayRow(c.getLong(0), c.getInt(1), c.getInt(2), c.getInt(3)) else null }

    fun daySteps(day: Long): Int = day(day)?.steps ?: 0

    fun days(from: Long, to: Long): HashMap<Long, DayRow> {
        val out = HashMap<Long, DayRow>()
        readableDatabase.rawQuery(
            "SELECT day, steps, goal, best_combo FROM days WHERE day BETWEEN ? AND ?",
            arrayOf(from.toString(), to.toString())
        ).use { c ->
            while (c.moveToNext()) out[c.getLong(0)] = DayRow(c.getLong(0), c.getInt(1), c.getInt(2), c.getInt(3))
        }
        return out
    }

    fun allDays(): List<DayRow> {
        val out = ArrayList<DayRow>()
        readableDatabase.rawQuery("SELECT day, steps, goal, best_combo FROM days ORDER BY day", null).use { c ->
            while (c.moveToNext()) out.add(DayRow(c.getLong(0), c.getInt(1), c.getInt(2), c.getInt(3)))
        }
        return out
    }

    fun hours(day: Long): IntArray {
        val out = IntArray(24)
        readableDatabase.rawQuery("SELECT hour, steps FROM hours WHERE day = ?", arrayOf(day.toString())).use { c ->
            while (c.moveToNext()) {
                val h = c.getInt(0)
                if (h in 0..23) out[h] = c.getInt(1)
            }
        }
        return out
    }

    fun addPhoto(day: Long, ts: Long, file: String): Long {
        val v = ContentValues()
        v.put("day", day)
        v.put("ts", ts)
        v.put("file", file)
        return writableDatabase.insert("photos", null, v)
    }

    fun deletePhoto(id: Long) {
        writableDatabase.delete("photos", "id = ?", arrayOf(id.toString()))
    }

    private fun readPhotos(where: String, args: Array<String>, limit: String? = null): List<Photo> {
        val out = ArrayList<Photo>()
        val sql = "SELECT id, day, ts, file FROM photos WHERE $where ORDER BY day DESC, ts ASC" +
            (if (limit != null) " LIMIT $limit" else "")
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) out.add(Photo(c.getLong(0), c.getLong(1), c.getLong(2), c.getString(3)))
        }
        return out
    }

    fun photos(day: Long): List<Photo> = readPhotos("day = ?", arrayOf(day.toString()))

    fun photosBetween(from: Long, to: Long): List<Photo> =
        readPhotos("day BETWEEN ? AND ?", arrayOf(from.toString(), to.toString()))
}
