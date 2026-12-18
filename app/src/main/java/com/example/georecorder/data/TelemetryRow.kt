package com.example.georecorder.data

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val UTC_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

fun formatUtc(epochMs: Long): String =
    if (epochMs <= 0) "" else UTC_FORMAT.format(Instant.ofEpochMilli(epochMs))

const val CSV_HEADER =
    "timestamp_ns,elapsed_ms,utc_time,video_frame_time_ms,latitude,longitude,gps_altitude_m," +
        "baro_altitude_m,speed_mps,gps_accuracy_m,compass_deg,yaw_deg,pitch_deg,roll_deg,light_lux"

/**
 * One telemetry sample. Any value that is unknown is NaN and is written as an empty CSV cell.
 * All angles are stored in degrees in the file (the "angle unit" setting only affects the UI).
 */
data class TelemetryRow(
    val timestampNs: Long,
    val elapsedMs: Double,
    /** Wall-clock time (epoch ms, UTC) of the sample; 0 = unknown. */
    val utcMs: Long,
    val videoFrameTimeMs: Double,
    val latitude: Double,
    val longitude: Double,
    val gpsAltitudeM: Double,
    val baroAltitudeM: Double,
    val speedMps: Double,
    val gpsAccuracyM: Double,
    val compassDeg: Double,
    val yawDeg: Double,
    val pitchDeg: Double,
    val rollDeg: Double,
    val lightLux: Double = Double.NaN
) {
    fun toCsvLine(): String {
        val sb = StringBuilder(176)
        sb.append(timestampNs).append(',')
        sb.num(elapsedMs, 3).append(',')
        sb.append(formatUtc(utcMs)).append(',')
        sb.num(videoFrameTimeMs, 3).append(',')
        sb.num(latitude, 7).append(',')
        sb.num(longitude, 7).append(',')
        sb.num(gpsAltitudeM, 2).append(',')
        sb.num(baroAltitudeM, 2).append(',')
        sb.num(speedMps, 2).append(',')
        sb.num(gpsAccuracyM, 1).append(',')
        sb.num(compassDeg, 2).append(',')
        sb.num(yawDeg, 2).append(',')
        sb.num(pitchDeg, 2).append(',')
        sb.num(rollDeg, 2).append(',')
        sb.num(lightLux, 1)
        return sb.toString()
    }

    private fun StringBuilder.num(v: Double, decimals: Int): StringBuilder {
        if (!v.isNaN() && !v.isInfinite()) append(String.format(Locale.US, "%.${decimals}f", v))
        return this
    }

    companion object {
        /** Parses one CSV line using the column positions from [index] (column name -> position). */
        fun parse(line: String, index: Map<String, Int>): TelemetryRow? {
            val f = line.split(',')
            fun d(name: String): Double {
                val i = index[name] ?: return Double.NaN
                return f.getOrNull(i)?.takeIf { it.isNotBlank() }?.toDoubleOrNull() ?: Double.NaN
            }
            val ts = index["timestamp_ns"]?.let { f.getOrNull(it)?.toLongOrNull() } ?: return null
            return TelemetryRow(
                timestampNs = ts,
                elapsedMs = d("elapsed_ms"),
                utcMs = index["utc_time"]?.let { f.getOrNull(it) }?.takeIf { it.isNotBlank() }
                    ?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L,
                videoFrameTimeMs = d("video_frame_time_ms"),
                latitude = d("latitude"),
                longitude = d("longitude"),
                gpsAltitudeM = d("gps_altitude_m"),
                baroAltitudeM = d("baro_altitude_m"),
                speedMps = d("speed_mps"),
                gpsAccuracyM = d("gps_accuracy_m"),
                compassDeg = d("compass_deg"),
                yawDeg = d("yaw_deg"),
                pitchDeg = d("pitch_deg"),
                rollDeg = d("roll_deg"),
                lightLux = d("light_lux")
            )
        }
    }
}

/**
 * Parsed telemetry for playback. [timesMs] is the position of each row on the *video* timeline.
 * Rows logged before the encoder reported its start have no video time; their time is
 * extrapolated from the constant offset between elapsed_ms and video_frame_time_ms.
 */
class TelemetryTable(val rows: List<TelemetryRow>, private val timesMs: DoubleArray) {

    fun indexAt(videoPositionMs: Double): Int {
        if (rows.isEmpty()) return -1
        var lo = 0
        var hi = timesMs.size - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (timesMs[mid] < videoPositionMs) lo = mid + 1 else hi = mid
        }
        if (lo > 0 && videoPositionMs - timesMs[lo - 1] <= timesMs[lo] - videoPositionMs) return lo - 1
        return lo
    }

    companion object {
        val EMPTY = TelemetryTable(emptyList(), DoubleArray(0))

        fun from(rows: List<TelemetryRow>): TelemetryTable {
            if (rows.isEmpty()) return EMPTY
            val firstAligned = rows.firstOrNull { !it.videoFrameTimeMs.isNaN() && !it.elapsedMs.isNaN() }
            val offset = if (firstAligned != null) firstAligned.elapsedMs - firstAligned.videoFrameTimeMs else 0.0
            val times = DoubleArray(rows.size) { i ->
                val r = rows[i]
                if (!r.videoFrameTimeMs.isNaN()) r.videoFrameTimeMs else r.elapsedMs - offset
            }
            return TelemetryTable(rows, times)
        }
    }
}
