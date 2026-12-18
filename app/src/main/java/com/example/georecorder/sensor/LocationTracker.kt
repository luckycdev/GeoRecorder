package com.example.georecorder.sensor

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

data class GpsFix(
    val latitude: Double,
    val longitude: Double,
    val altitudeM: Double,
    val speedMps: Double,
    val accuracyM: Double,
    /** SystemClock.elapsedRealtimeNanos() timestamp of the fix. */
    val timeNs: Long
)

/** Fused location with a LocationManager fallback when Google Play services is unavailable. */
class LocationTracker(context: Context) {

    private val appContext = context.applicationContext

    @Volatile
    var latest: GpsFix? = null
        private set

    /** Magnetic declination (degrees, east positive) at the latest fix; NaN until the first fix. */
    @Volatile
    var declinationDeg: Double = Double.NaN
        private set

    /** Satellites used in the current fix / visible overall; -1 until the first GNSS status arrives. */
    @Volatile
    var satellitesUsed: Int = -1
        private set

    @Volatile
    var satellitesVisible: Int = -1
        private set

    private var gnssCallback: GnssStatus.Callback? = null
    private var gnssManager: LocationManager? = null

    private var fused: FusedLocationProviderClient? = null
    private var fusedCallback: LocationCallback? = null
    private var locationManager: LocationManager? = null
    private var managerListener: LocationListener? = null

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun hasFine(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    @Synchronized
    fun start(intervalMs: Long) {
        stop()
        if (!hasPermission()) return
        registerGnss()
        val playServices = GoogleApiAvailability.getInstance()
            .isGooglePlayServicesAvailable(appContext) == ConnectionResult.SUCCESS
        if (playServices) {
            val request = LocationRequest.Builder(
                if (hasFine()) Priority.PRIORITY_HIGH_ACCURACY else Priority.PRIORITY_BALANCED_POWER_ACCURACY,
                intervalMs
            )
                .setMinUpdateIntervalMillis(intervalMs)
                .setMinUpdateDistanceMeters(0f)
                .build()
            val callback = object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    result.lastLocation?.let { onLocation(it) }
                }
            }
            val client = LocationServices.getFusedLocationProviderClient(appContext)
            fused = client
            fusedCallback = callback
            client.requestLocationUpdates(request, callback, Looper.getMainLooper())
                .addOnFailureListener { startLocationManager(intervalMs) }
        } else {
            startLocationManager(intervalMs)
        }
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    private fun startLocationManager(intervalMs: Long) {
        if (managerListener != null || !hasPermission()) return
        val lm = appContext.getSystemService(LocationManager::class.java) ?: return
        val provider = when {
            hasFine() && lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> return
        }
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) = onLocation(location)
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit

            @Deprecated("Deprecated in API 29")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        locationManager = lm
        managerListener = listener
        lm.requestLocationUpdates(provider, intervalMs, 0f, listener, Looper.getMainLooper())
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun registerGnss() {
        if (!hasFine()) return
        val lm = appContext.getSystemService(LocationManager::class.java) ?: return
        val callback = object : GnssStatus.Callback() {
            override fun onSatelliteStatusChanged(status: GnssStatus) {
                var used = 0
                for (i in 0 until status.satelliteCount) if (status.usedInFix(i)) used++
                satellitesUsed = used
                satellitesVisible = status.satelliteCount
            }
        }
        try {
            lm.registerGnssStatusCallback(callback, Handler(Looper.getMainLooper()))
            gnssManager = lm
            gnssCallback = callback
        } catch (e: SecurityException) {
            // Permission revoked while starting; satellite count just stays unknown.
        }
    }

    @Synchronized
    fun stop() {
        gnssCallback?.let { cb -> gnssManager?.unregisterGnssStatusCallback(cb) }
        gnssCallback = null
        gnssManager = null
        satellitesUsed = -1
        satellitesVisible = -1
        fusedCallback?.let { cb -> fused?.removeLocationUpdates(cb) }
        fusedCallback = null
        fused = null
        managerListener?.let { l -> locationManager?.removeUpdates(l) }
        managerListener = null
        locationManager = null
    }

    private fun onLocation(loc: Location) {
        val altitude = when {
            Build.VERSION.SDK_INT >= 34 && loc.hasMslAltitude() -> loc.mslAltitudeMeters
            loc.hasAltitude() -> loc.altitude
            else -> Double.NaN
        }
        latest = GpsFix(
            latitude = loc.latitude,
            longitude = loc.longitude,
            altitudeM = altitude,
            speedMps = if (loc.hasSpeed()) loc.speed.toDouble() else Double.NaN,
            accuracyM = if (loc.hasAccuracy()) loc.accuracy.toDouble() else Double.NaN,
            timeNs = loc.elapsedRealtimeNanos
        )
        runCatching {
            declinationDeg = GeomagneticField(
                loc.latitude.toFloat(),
                loc.longitude.toFloat(),
                (if (loc.hasAltitude()) loc.altitude else 0.0).toFloat(),
                System.currentTimeMillis()
            ).declination.toDouble()
        }
    }
}
