package app.steppop

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/** Food photo storage: copies, rotates and shrinks images into the app's private folder. */
object PhotoStore {
    private const val MAX_PX = 1600
    private val EXIF_TIME = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

    fun dir(ctx: Context): File = File(ctx.filesDir, "food").also { it.mkdirs() }
    fun file(ctx: Context, name: String): File = File(dir(ctx), name)
    fun cameraFile(ctx: Context): File = File(File(ctx.cacheDir, "camera").also { it.mkdirs() }, "capture.jpg")

    /** Runs on a background thread. Returns null if the image couldn't be read. */
    fun import(ctx: Context, open: () -> InputStream?, day: Long): Photo? {
        return try {
            val bounds = BitmapFactory.Options()
            bounds.inJustDecodeBounds = true
            val probe = open() ?: return null
            probe.use { BitmapFactory.decodeStream(it, null, bounds) } // only reads the size
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_PX) sample *= 2
            val opts = BitmapFactory.Options()
            opts.inSampleSize = sample
            val raw = open()?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null

            var orientation = ExifInterface.ORIENTATION_NORMAL
            var taken: LocalDateTime? = null
            try {
                open()?.use { s ->
                    val exif = ExifInterface(s)
                    orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                    taken = parseExif(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
                        ?: parseExif(exif.getAttribute(ExifInterface.TAG_DATETIME))
                }
            } catch (e: Exception) {
            }

            val m = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            }
            val scale = min(1f, MAX_PX.toFloat() / max(raw.width, raw.height))
            if (scale < 1f) m.postScale(scale, scale)
            val bmp = if (m.isIdentity) raw else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)

            val ts = timestampFor(day, taken)
            val name = "food_${day}_${ts}_${System.nanoTime() % 100000}.jpg"
            FileOutputStream(file(ctx, name)).use { bmp.compress(Bitmap.CompressFormat.JPEG, 86, it) }
            val id = Db.get(ctx).addPhoto(day, ts, name)
            Photo(id, day, ts, name)
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    /** The photo's own capture time if it's from that day, else now (today) or noon (past days). */
    fun timestampFor(day: Long, taken: LocalDateTime?): Long {
        val zone = ZoneId.systemDefault()
        if (taken != null && taken.toLocalDate().toEpochDay() == day) {
            return taken.atZone(zone).toInstant().toEpochMilli()
        }
        return if (day == Days.today()) System.currentTimeMillis()
        else LocalDate.ofEpochDay(day).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    }

    private fun parseExif(s: String?): LocalDateTime? =
        try {
            if (s == null) null else LocalDateTime.parse(s.trim(), EXIF_TIME)
        } catch (e: Exception) {
            null
        }

    fun delete(ctx: Context, p: Photo) {
        file(ctx, p.file).delete()
        Db.get(ctx).deletePhoto(p.id)
        Thumbs.evict(p.file)
    }
}

/** Async thumbnail loading with an in-memory cache. */
object Thumbs {
    val exec: ExecutorService = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8 / 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    fun load(ctx: Context, file: String, px: Int, into: ImageView) {
        val key = "$file@$px"
        into.tag = key
        val hit = cache.get(key)
        if (hit != null) {
            into.setImageBitmap(hit)
            return
        }
        into.setImageDrawable(null)
        val f = PhotoStore.file(ctx, file)
        exec.execute {
            val bmp = decode(f, px)
            if (bmp != null) cache.put(key, bmp)
            main.post { if (into.tag == key && bmp != null) into.setImageBitmap(bmp) }
        }
    }

    private fun decode(f: File, px: Int): Bitmap? =
        try {
            val o = BitmapFactory.Options()
            o.inJustDecodeBounds = true
            BitmapFactory.decodeFile(f.absolutePath, o)
            var sample = 1
            while (min(o.outWidth, o.outHeight) / (sample * 2) >= px) sample *= 2
            val o2 = BitmapFactory.Options()
            o2.inSampleSize = sample
            BitmapFactory.decodeFile(f.absolutePath, o2)
        } catch (e: Throwable) {
            null
        }

    fun evict(file: String) {
        for (k in cache.snapshot().keys) if (k.startsWith("$file@")) cache.remove(k)
    }
}

/**
 * Minimal FileProvider so the camera app can write the photo straight into our cache folder
 * (no storage permission needed).
 */
class PhotoProvider : ContentProvider() {
    companion object {
        fun uriFor(ctx: Context, f: File): Uri = Uri.parse("content://${ctx.packageName}.photos/${f.name}")
    }

    private fun fileFor(uri: Uri): File {
        val name = File(uri.lastPathSegment ?: "x").name
        return File(PhotoStore.cameraFile(context!!).parentFile, name)
    }

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? =
        ParcelFileDescriptor.open(fileFor(uri), ParcelFileDescriptor.parseMode(mode))

    override fun query(
        uri: Uri, projection: Array<String>?, selection: String?,
        selectionArgs: Array<String>?, sortOrder: String?,
    ): Cursor {
        val f = fileFor(uri)
        val cols = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val c = MatrixCursor(cols, 1)
        c.addRow(arrayOf<Any>(f.name, f.length()))
        return c
    }

    override fun getType(uri: Uri): String = "image/jpeg"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0
}
