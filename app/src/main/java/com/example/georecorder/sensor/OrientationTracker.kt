package com.example.georecorder.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.view.Display
import android.view.Surface
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2

/** Where the active camera lens points, independent of how the phone is held. Angles in degrees. */
data class Orientation(
    /** 0 = level with horizon, +90 = straight up, -90 = straight down. */
    val pitchDeg: Double,
    /** Bank of the image about the optical axis; positive = right side of the image drops. */
    val rollDeg: Double,
    /** Azimuth of the optical axis, 0..360, relative to MAGNETIC north. */
    val headingMagneticDeg: Double
)

class OrientationTracker(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(SensorManager::class.java)
    private val displayManager = context.getSystemService(DisplayManager::class.java)

    private val rotationSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val accelerometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val magnetometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
    private val barometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_PRESSURE)
    private val lightSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT)

    @Volatile
    var latest: Orientation? = null
        private set

    /** Latest barometric pressure in hPa, NaN when the device has no barometer. */
    @Volatile
    var pressureHpa: Float = Float.NaN
        private set

    /** Ambient light in lux from the (front-facing) light sensor, NaN when unavailable. */
    @Volatile
    var lightLux: Float = Float.NaN
        private set

    /** True when the front (selfie) camera is in use: the lens then looks along device +Z, out of the screen. */
    @Volatile
    var frontFacing: Boolean = false

    private var thread: HandlerThread? = null
    private var started = false

    // Only touched on the sensor thread.
    private val rotationMatrix = FloatArray(9)
    private val accel = FloatArray(3)
    private val magnet = FloatArray(3)
    private var haveAccel = false
    private var haveMagnet = false

    @Synchronized
    fun start() {
        if (started) return
        started = true
        val t = HandlerThread("orientation-sensors").also { it.start() }
        thread = t
        val handler = Handler(t.looper)
        val periodUs = 10_000 // 100 Hz upper bound; the CSV sampler picks its own rate.
        if (rotationSensor != null) {
            sensorManager.registerListener(this, rotationSensor, periodUs, handler)
        } else {
            accelerometer?.let { sensorManager.registerListener(this, it, periodUs, handler) }
            magnetometer?.let { sensorManager.registerListener(this, it, periodUs, handler) }
        }
        barometer?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI, handler) }
        lightSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI, handler) }
    }

    @Synchronized
    fun stop() {
        if (!started) return
        started = false
        sensorManager.unregisterListener(this)
        thread?.quitSafely()
        thread = null
        haveAccel = false
        haveMagnet = false
        latest = null
        lightLux = Float.NaN
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                latest = compute(rotationMatrix)
            }
            Sensor.TYPE_ACCELEROMETER -> {
                lowPass(event.values, accel, haveAccel)
                haveAccel = true
                updateFromAccelMag()
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                lowPass(event.values, magnet, haveMagnet)
                haveMagnet = true
                updateFromAccelMag()
            }
            Sensor.TYPE_PRESSURE -> pressureHpa = event.values[0]
            Sensor.TYPE_LIGHT -> lightLux = event.values[0]
        }
    }

    private fun lowPass(input: FloatArray, output: FloatArray, initialised: Boolean) {
        if (!initialised) {
            for (i in 0..2) output[i] = input[i]
        } else {
            for (i in 0..2) output[i] += 0.15f * (input[i] - output[i])
        }
    }

    private fun updateFromAccelMag() {
        if (!haveAccel || !haveMagnet) return
        if (SensorManager.getRotationMatrix(rotationMatrix, null, accel, magnet)) {
            latest = compute(rotationMatrix)
        }
    }

    /**
     * [r] maps device coordinates to world (East, North, Up). The rear camera looks along device -Z.
     * The image "up" and "right" directions in device coordinates depend on the display rotation,
     * which is what makes the result follow the viewfinder rather than the table-flat screen axes.
     */
    private fun compute(r: FloatArray): Orientation {
        val rotation = displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0

        // Rear lens looks along -Z; the front lens along +Z, which also mirrors the image-right direction.
        val s = if (frontFacing) -1f else 1f

        // Image right / up unit vectors expressed in device (x, y).
        val rx: Float; val ry: Float; val ux: Float; val uy: Float
        when (rotation) {
            Surface.ROTATION_90 -> { rx = 0f; ry = -1f; ux = 1f; uy = 0f }
            Surface.ROTATION_180 -> { rx = -1f; ry = 0f; ux = 0f; uy = -1f }
            Surface.ROTATION_270 -> { rx = 0f; ry = 1f; ux = -1f; uy = 0f }
            else -> { rx = 1f; ry = 0f; ux = 0f; uy = 1f }
        }

        // World vectors (E, N, U).
        val lookE = (-s * r[2]).toDouble(); val lookN = (-s * r[5]).toDouble(); val lookU = (-s * r[8]).toDouble()
        val rightU = (s * (r[6] * rx + r[7] * ry)).toDouble()
        val upE = (r[0] * ux + r[1] * uy).toDouble()
        val upN = (r[3] * ux + r[4] * uy).toDouble()
        val upU = (r[6] * ux + r[7] * uy).toDouble()

        val pitch = Math.toDegrees(asin(lookU.coerceIn(-1.0, 1.0)))
        val roll = Math.toDegrees(atan2(-rightU, upU))

        // Near vertical the horizontal part of the look vector vanishes; use the image-up vector instead.
        var heading = if (abs(lookU) < 0.99) {
            Math.toDegrees(atan2(lookE, lookN))
        } else {
            val h = Math.toDegrees(atan2(upE, upN))
            if (lookU > 0) h + 180.0 else h
        }
        heading = ((heading % 360.0) + 360.0) % 360.0
        return Orientation(pitch, roll, heading)
    }
}
