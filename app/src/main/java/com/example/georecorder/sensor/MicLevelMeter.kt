package com.example.georecorder.sensor

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Reads the microphone level for the viewfinder pill while NOT recording. During a recording the
 * mic belongs to CameraX, so the level comes from its audio stats instead and this meter is stopped.
 * The value is dBFS (0 = digital full scale, about -90 = silence), not calibrated sound pressure.
 */
class MicLevelMeter(context: Context, private val onLevel: (Double) -> Unit) {

    private val appContext = context.applicationContext
    private var thread: Thread? = null

    @Volatile
    private var running = false

    @SuppressLint("MissingPermission")
    @Synchronized
    fun start() {
        if (running) return
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        val rate = 44100
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, minBuf * 2
            )
        } catch (e: Exception) {
            return
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return
        }
        running = true
        thread = Thread({
            val buffer = ShortArray(rate / 10) // ~100 ms windows
            try {
                record.startRecording()
                while (running) {
                    val n = record.read(buffer, 0, buffer.size)
                    if (n <= 0) continue
                    var sum = 0.0
                    for (i in 0 until n) {
                        val v = buffer[i] / 32768.0
                        sum += v * v
                    }
                    val rms = sqrt(sum / n)
                    onLevel(amplitudeToDb(rms))
                }
            } catch (_: Exception) {
                // Mic taken by another app; the pill just stops updating.
            } finally {
                runCatching { record.stop() }
                record.release()
            }
        }, "mic-level").also { it.start() }
    }

    @Synchronized
    fun stop() {
        running = false
        thread?.join(500)
        thread = null
    }

    companion object {
        fun amplitudeToDb(amplitude: Double): Double = 20.0 * log10(amplitude.coerceAtLeast(1e-5))
    }
}
