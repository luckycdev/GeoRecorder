package com.example.georecorder.data

import android.content.ContentValues
import com.example.georecorder.BuildConfig
import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

const val VIDEO_FILE = "video.mp4"
const val CSV_FILE = "telemetry.csv"
const val META_FILE = "metadata.json"

data class RecordingSession(
    val name: String,
    val dir: File,
    val startMillis: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val fps: Int,
    val videoBytes: Long,
    val csvBytes: Long
) {
    val videoFile: File get() = File(dir, VIDEO_FILE)
    val csvFile: File get() = File(dir, CSV_FILE)
    val metaFile: File get() = File(dir, META_FILE)
}

data class VideoInfo(val width: Int, val height: Int, val durationMs: Long, val fps: Int)

enum class ExportKind(val fileSuffix: String, val mime: String) {
    VIDEO("video.mp4", "video/mp4"),
    CSV("telemetry.csv", "text/csv"),
    ZIP("recording.zip", "application/zip")
}

class RecordingRepository(context: Context) {
    private val appContext = context.applicationContext

    /**
     * App-specific external storage (Movies/GeoRecorder). It needs no storage permission on any
     * Android version, is shareable through FileProvider, and falls back to internal storage
     * if external storage is unavailable. Use "Save to Downloads" to copy recordings to public storage.
     */
    private val privateRoot: File by lazy {
        val base = appContext.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: appContext.filesDir
        File(base, BuildConfig.APP_NAME).apply { mkdirs() }
    }

    /**
     * Where new recordings are written: Documents/GeoRecorder/Recordings when the app can write there,
     * otherwise the app-private folder above (hard to find, but needs no permission).
     */
    val root: File
        get() {
            if (hasPublicStorageAccess(appContext)) {
                val shared = File(publicRoot(), "Recordings")
                shared.mkdirs()
                if (shared.isDirectory && shared.canWrite()) return shared
            }
            return privateRoot.apply { mkdirs() }
        }

    /** Both locations are listed, so recordings made before storage access was granted still show up. */
    private fun allRoots(): List<File> = buildList {
        if (hasPublicStorageAccess(appContext)) add(File(publicRoot(), "Recordings"))
        add(privateRoot)
    }

    fun newRecordingDir(): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val base = root
        var dir = File(base, "Recording_$stamp")
        var n = 1
        while (dir.exists()) dir = File(base, "Recording_${stamp}_${n++}")
        dir.mkdirs()
        return dir
    }

    suspend fun list(): List<RecordingSession> = withContext(Dispatchers.IO) {
        val dirs = allRoots().flatMap { r ->
            r.listFiles { f -> f.isDirectory && File(f, VIDEO_FILE).exists() }?.toList() ?: emptyList()
        }
        dirs.mapNotNull { readRecording(it) }.distinctBy { it.name }.sortedByDescending { it.startMillis }
    }

    private fun readRecording(dir: File): RecordingSession? {
        val video = File(dir, VIDEO_FILE)
        if (!video.exists()) return null
        val csv = File(dir, CSV_FILE)
        val meta = runCatching { JSONObject(File(dir, META_FILE).readText()) }.getOrNull()

        var duration = meta?.optLong("video_duration_ms", 0L) ?: 0L
        var width = meta?.optInt("video_width", 0) ?: 0
        var height = meta?.optInt("video_height", 0) ?: 0
        var fps = meta?.optInt("video_fps", 0) ?: 0
        if (fps <= 0) fps = meta?.optInt("fps_target", 0) ?: 0
        if (duration <= 0 || width <= 0) {
            readVideoInfo(video)?.let {
                if (duration <= 0) duration = it.durationMs
                if (width <= 0) { width = it.width; height = it.height }
                if (fps <= 0) fps = it.fps
            }
        }
        val wall = meta?.optLong("wall_clock_start_ms", 0L) ?: 0L
        val start = if (wall > 0) wall else parseStamp(dir.name) ?: dir.lastModified()
        return RecordingSession(
            name = dir.name, dir = dir, startMillis = start, durationMs = duration,
            width = width, height = height, fps = fps,
            videoBytes = video.length(), csvBytes = if (csv.exists()) csv.length() else 0L
        )
    }

    private fun parseStamp(name: String): Long? = runCatching {
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(name.removePrefix("Recording_").take(15))?.time
    }.getOrNull()

    fun readVideoInfo(video: File): VideoInfo? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(video.absolutePath)
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            var fps = 0
            if (Build.VERSION.SDK_INT >= 28 && dur > 0) {
                val frames = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull() ?: 0L
                if (frames > 0) fps = Math.round(frames * 1000.0 / dur).toInt()
            }
            val swap = rot == 90 || rot == 270
            VideoInfo(if (swap) h else w, if (swap) w else h, dur, fps)
        } catch (e: Exception) {
            null
        } finally {
            runCatching { r.release() }
        }
    }

    /** Writes metadata.json, adding measured video properties to [meta]. */
    fun writeMetadata(dir: File, meta: JSONObject) {
        val video = File(dir, VIDEO_FILE)
        if (video.exists()) {
            readVideoInfo(video)?.let {
                meta.put("video_width", it.width)
                meta.put("video_height", it.height)
                meta.put("video_fps", it.fps)
                if (!meta.has("video_duration_ms") || meta.optLong("video_duration_ms") <= 0) {
                    meta.put("video_duration_ms", it.durationMs)
                }
            }
            meta.put("video_bytes", video.length())
        }
        File(dir, META_FILE).writeText(meta.toString(2))
    }

    /** True when the folder is gone. Android can refuse to delete files that another install of the app created. */
    fun delete(recording: RecordingSession): Boolean = recording.dir.deleteRecursively() || !recording.dir.exists()

    /**
     * MediaStore entries for the files inside [recordings]. Android 11+ lets the app delete these after the
     * user confirms a system dialog, even when it can't delete them directly.
     */
    fun mediaUris(recordings: List<RecordingSession>): List<android.net.Uri> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val uris = ArrayList<android.net.Uri>()
        for (r in recordings) {
            val prefix = r.dir.absolutePath.replace("\\", "\\\\").replace("_", "\\_").replace("%", "\\%") + "/%"
            runCatching {
                appContext.contentResolver.query(
                    collection,
                    arrayOf(MediaStore.Files.FileColumns._ID),
                    "${MediaStore.Files.FileColumns.DATA} LIKE ? ESCAPE '\\'",
                    arrayOf(prefix),
                    null
                )?.use { c ->
                    while (c.moveToNext()) uris.add(android.content.ContentUris.withAppendedId(collection, c.getLong(0)))
                }
            }
        }
        return uris
    }

    suspend fun loadTelemetry(csv: File): TelemetryTable = withContext(Dispatchers.IO) {
        if (!csv.exists()) return@withContext TelemetryTable.EMPTY
        val rows = ArrayList<TelemetryRow>()
        csv.bufferedReader().use { reader ->
            val header = reader.readLine() ?: return@withContext TelemetryTable.EMPTY
            val index = header.split(',').withIndex().associate { it.value.trim() to it.index }
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                TelemetryRow.parse(line, index)?.let { rows.add(it) }
            }
        }
        TelemetryTable.from(rows)
    }

    /**
     * Zips the given recording folders (each keeps its own folder inside the zip) into cache/exports.
     * One recording is named after it; several get a combined name.
     */
    suspend fun createZip(recordings: List<RecordingSession>): File = withContext(Dispatchers.IO) {
        val outDir = File(appContext.cacheDir, "exports").apply { mkdirs() }
        outDir.listFiles()?.forEach { it.delete() }
        val zipName = if (recordings.size == 1) "${recordings[0].name}.zip" else {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            "${BuildConfig.APP_NAME}_${recordings.size}_recordings_$stamp.zip"
        }
        val zip = File(outDir, zipName)
        ZipOutputStream(FileOutputStream(zip).buffered()).use { zos ->
            for (recording in recordings) {
                recording.dir.listFiles()?.filter { it.isFile }?.forEach { f ->
                    zos.putNextEntry(ZipEntry("${recording.name}/${f.name}"))
                    FileInputStream(f).use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
        }
        zip
    }

    /**
     * Copies a file to public Downloads/GeoRecorder. On Android 10+ this uses MediaStore
     * (no permission); on Android 8-9 it needs WRITE_EXTERNAL_STORAGE, which the caller must hold.
     * Returns a human-readable location.
     */
    suspend fun saveToDownloads(source: File, displayName: String, mime: String): String =
        withContext(Dispatchers.IO) {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/${BuildConfig.APP_NAME}")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = appContext.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Could not create file in Downloads")
                try {
                    resolver.openOutputStream(uri)!!.use { out -> FileInputStream(source).use { it.copyTo(out) } }
                    val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                    resolver.update(uri, done, null, null)
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
                "Downloads/${BuildConfig.APP_NAME}/$displayName"
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), BuildConfig.APP_NAME)
                dir.mkdirs()
                val target = File(dir, displayName)
                FileInputStream(source).use { input -> FileOutputStream(target).use { input.copyTo(it) } }
                "Downloads/${BuildConfig.APP_NAME}/$displayName"
            }
        }

    companion object {
        /** /storage/emulated/0/Documents/<appName> */
        @Suppress("DEPRECATION")
        fun publicRoot(): File =
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), BuildConfig.APP_NAME)

        @Volatile
        private var knownWritable = false

        /**
         * True if the app can really create files in Documents/<appName>. This is tested by writing a
         * small file, because whether Android allows it without extra permission depends on the version
         * and phone. Android 8-9 needs the storage permission first; if the test fails on Android 11+,
         * the user can grant "All files access".
         */
        fun hasPublicStorageAccess(context: Context): Boolean {
            if (knownWritable) return true
            if (Build.VERSION.SDK_INT <= 29 &&
                androidx.core.content.ContextCompat.checkSelfPermission(
                    context, android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) return false
            val ok = runCatching {
                val dir = File(publicRoot(), "Recordings").apply { mkdirs() }
                val probe = File(dir, ".write-test")
                probe.writeText("ok")
                probe.delete()
                dir.isDirectory
            }.getOrDefault(false)
            knownWritable = ok
            return ok
        }
    }
}
