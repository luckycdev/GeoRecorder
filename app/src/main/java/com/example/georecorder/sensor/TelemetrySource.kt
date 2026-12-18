package com.example.georecorder.sensor

import android.hardware.SensorManager
import android.os.SystemClock
import com.example.georecorder.data.NorthReference

/** A combined snapshot of orientation, GPS and barometer. Unknown values are NaN. */
data class TelemetryReading(
    val pitchDeg: Double = Double.NaN,
    val rollDeg: Double = Double.NaN,
    val compassDeg: Double = Double.NaN,
    val yawDeg: Double = Double.NaN,
    val latitude: Double = Double.NaN,
    val longitude: Double = Double.NaN,
    val gpsAltitudeM: Double = Double.NaN,
    val baroAltitudeM: Double = Double.NaN,
    val speedMps: Double = Double.NaN,
    val gpsAccuracyM: Double = Double.NaN,
    val lightLux: Double = Double.NaN,
    /** Satellites used in the fix / visible; -1 when unknown. */
    val satellitesUsed: Int = -1,
    val satellitesVisible: Int = -1
) {
    val hasFix: Boolean get() = !latitude.isNaN() && !longitude.isNaN()
}

class TelemetrySource(
    private val orientation: OrientationTracker,
    private val location: LocationTracker
) {
    fun read(northReference: NorthReference): TelemetryReading {
        val o = orientation.latest
        val fix = location.latest?.takeIf {
            SystemClock.elapsedRealtimeNanos() - it.timeNs < FIX_STALE_NS
        }

        var compass = o?.headingMagneticDeg ?: Double.NaN
        if (northReference == NorthReference.TRUE && !compass.isNaN()) {
            // Never mix references in one file: without a known declination, leave the heading blank.
            val declination = location.declinationDeg
            compass = if (declination.isNaN()) Double.NaN
            else (((compass + declination) % 360.0) + 360.0) % 360.0
        }
        val yaw = when {
            compass.isNaN() -> Double.NaN
            compass > 180.0 -> compass - 360.0
            else -> compass
        }
        val pressure = orientation.pressureHpa
        val baro = if (pressure.isNaN()) Double.NaN
        else SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, pressure).toDouble()

        return TelemetryReading(
            pitchDeg = o?.pitchDeg ?: Double.NaN,
            rollDeg = o?.rollDeg ?: Double.NaN,
            compassDeg = compass,
            yawDeg = yaw,
            latitude = fix?.latitude ?: Double.NaN,
            longitude = fix?.longitude ?: Double.NaN,
            gpsAltitudeM = fix?.altitudeM ?: Double.NaN,
            baroAltitudeM = baro,
            speedMps = fix?.speedMps ?: Double.NaN,
            gpsAccuracyM = fix?.accuracyM ?: Double.NaN,
            lightLux = orientation.lightLux.toDouble(),
            satellitesUsed = location.satellitesUsed,
            satellitesVisible = location.satellitesVisible
        )
    }

    private companion object {
        /** A fix older than this is treated as lost rather than logged as current. */
        const val FIX_STALE_NS = 10_000_000_000L
    }
}
