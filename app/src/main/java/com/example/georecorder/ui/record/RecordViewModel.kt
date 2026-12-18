package com.example.georecorder.ui.record

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.camera.video.AudioStats
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import com.example.georecorder.camera.CameraRecorder
import com.example.georecorder.data.AppSettings
import com.example.georecorder.data.CsvTelemetryWriter
import com.example.georecorder.data.CSV_FILE
import com.example.georecorder.data.NorthReference
import com.example.georecorder.data.RecordingRepository
import com.example.georecorder.data.SettingsRepository
import com.example.georecorder.data.TelemetryRow
import com.example.georecorder.data.VIDEO_FILE
import com.example.georecorder.sensor.LocationTracker
import com.example.georecorder.sensor.MicLevelMeter
import com.example.georecorder.sensor.OrientationTracker
import com.example.georecorder.sensor.TelemetryReading
import com.example.georecorder.sensor.TelemetrySource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

data class RecordUiState(
    val isRecording: Boolean = false,
    val elapsedMs: Long = 0L,
    val live: TelemetryReading = TelemetryReading(),
    /** Mic level in dBFS, NaN when audio is off or the mic is unavailable. */
    val micDb: Double = Double.NaN,
    val error: String? = null,
    val lastSaved: String? = null,
    val frontCamera: Boolean = false
)

/** State for one in-flight recording. All timestamps use SystemClock.elapsedRealtimeNanos(). */
private class ActiveRecording(
    val dir: File,
    val settings: AppSettings,
    val wallStartMs: Long,
    val requestNs: Long,
    val writer: CsvTelemetryWriter,
    val front: Boolean
) {
    @Volatile var videoStartNs: Long = 0L
    @Volatile var firstRowNs: Long = 0L
    @Volatile var lastRowNs: Long = 0L
    @Volatile var rows: Long = 0L
    var sampler: Job? = null
}

class RecordViewModel(app: Application) : AndroidViewModel(app) {

    private val appContext = app.applicationContext
    private val settingsRepo = SettingsRepository(appContext)
    private val recordings = RecordingRepository(appContext)

    /** Null until DataStore has loaded, so the camera is never bound with default values first. */
    val settings: StateFlow<AppSettings?> =
        settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val camera = CameraRecorder(appContext)
    private val orientation = OrientationTracker(appContext)
    private val location = LocationTracker(appContext)
    private val source = TelemetrySource(orientation, location)
    private val micMeter = MicLevelMeter(appContext) { db -> _ui.update { it.copy(micDb = db) } }

    private val _ui = MutableStateFlow(RecordUiState())
    val ui: StateFlow<RecordUiState> = _ui.asStateFlow()

    // Sensor, GPS and microphone setup can take a while; keep it off the main thread so the camera
    // preview is never held up. A single thread keeps start/stop calls in order.
    private val sensorExecutor = Executors.newSingleThreadExecutor()
    private val sensorDispatcher = sensorExecutor.asCoroutineDispatcher()

    @Volatile
    private var active: ActiveRecording? = null
    private var tickerJob: Job? = null
    private var cameraShutdownJob: Job? = null
    private var viewfinderShown = false

    @Volatile
    private var sensorsRunning = false
    private var screenVisible = false

    // ---------------------------------------------------------------- screen lifecycle

    fun onScreenVisible(visible: Boolean) {
        screenVisible = visible
        if (!visible) resetToBackCamera()
        if (visible) startSensors() else if (active == null) stopSensors()
    }

    /** Re-subscribes to location, e.g. after the permission was granted or the interval changed. */
    fun restartLocation() {
        if (sensorsRunning) {
            val interval = settings.value?.gpsIntervalMs ?: 500L
            viewModelScope.launch(sensorDispatcher) { location.start(interval) }
        }
    }

    suspend fun bindCamera(owner: LifecycleOwner, previewView: PreviewView, s: AppSettings) {
        viewfinderShown = true
        cameraShutdownJob?.cancel()
        val front = _ui.value.frontCamera
        val error = camera.bind(owner, previewView, s, front)
        if (error != null) {
            // e.g. no front camera: fall back to the back camera so the viewfinder is not left blank.
            if (front) orientation.frontFacing = false
            _ui.update { it.copy(error = error, frontCamera = false) }
        }
    }

    /** The app always opens on the back camera; called whenever the viewfinder goes away. */
    fun resetToBackCamera() {
        if (active != null || !_ui.value.frontCamera) return
        orientation.frontFacing = false
        _ui.update { it.copy(frontCamera = false) }
    }

    fun flipCamera() {
        if (active != null) return
        val front = !_ui.value.frontCamera
        orientation.frontFacing = front
        _ui.update { it.copy(frontCamera = front) }
    }

    fun releaseCamera() {
        viewfinderShown = false
        camera.release()
        scheduleCameraShutdown()
    }

    /** Frees the camera if the Record tab stays hidden for [CAMERA_IDLE_MS]; a running recording is never touched. */
    private fun scheduleCameraShutdown() {
        cameraShutdownJob?.cancel()
        cameraShutdownJob = viewModelScope.launch {
            delay(CAMERA_IDLE_MS)
            if (!viewfinderShown && active == null) camera.shutdown()
        }
    }

    fun dismissError() = _ui.update { it.copy(error = null) }

    private fun startSensors() {
        if (sensorsRunning) return
        sensorsRunning = true
        val interval = settings.value?.gpsIntervalMs ?: 500L
        viewModelScope.launch(sensorDispatcher) {
            orientation.start()
            location.start(interval)
        }
        updateMic()
        tickerJob = viewModelScope.launch {
            while (isActive) {
                val northRef = settings.value?.northReference ?: NorthReference.MAGNETIC
                val reading = source.read(northRef)
                val a = active
                val elapsed = if (a != null) (SystemClock.elapsedRealtimeNanos() - a.requestNs) / 1_000_000 else 0L
                _ui.update { it.copy(live = reading, elapsedMs = elapsed) }
                delay(100)
            }
        }
    }

    private fun stopSensors() {
        if (!sensorsRunning) return
        sensorsRunning = false
        tickerJob?.cancel()
        tickerJob = null
        viewModelScope.launch(sensorDispatcher) {
            orientation.stop()
            location.stop()
            micMeter.stop()
        }
        _ui.update { it.copy(micDb = Double.NaN) }
    }

    /** Runs the standalone meter only while the screen is visible, audio is enabled and nothing is recording. */
    fun updateMic() {
        viewModelScope.launch(sensorDispatcher) {
            val wantMeter = sensorsRunning && active == null && settings.value?.recordAudio == true
            if (wantMeter) micMeter.start() else {
                micMeter.stop()
                if (active == null) _ui.update { it.copy(micDb = Double.NaN) }
            }
        }
    }

    // ---------------------------------------------------------------- recording

    fun toggleRecording() {
        if (active == null) startRecording() else camera.stop()
    }

    private fun startRecording() {
        val s = settings.value ?: return
        startSensors()

        val dir = recordings.newRecordingDir()
        val micGranted = ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val rec = ActiveRecording(
            dir = dir,
            settings = s,
            wallStartMs = System.currentTimeMillis(),
            requestNs = SystemClock.elapsedRealtimeNanos(),
            writer = CsvTelemetryWriter(File(dir, CSV_FILE), viewModelScope),
            front = _ui.value.frontCamera
        )
        active = rec
        micMeter.stop() // CameraX takes over the microphone
        _ui.update { it.copy(isRecording = true, error = null, lastSaved = null, elapsedMs = 0L) }

        val started = camera.start(File(dir, VIDEO_FILE), s.recordAudio && micGranted) { onVideoEvent(rec, it) }
        if (!started) {
            active = null
            _ui.update { it.copy(isRecording = false, error = "Could not start recording. Is the camera ready?") }
            viewModelScope.launch {
                rec.writer.close()
                dir.deleteRecursively()
            }
            return
        }
        rec.sampler = viewModelScope.launch(Dispatchers.Default) { runSampler(rec) }
    }

    /** Samples at the configured rate on a fixed grid, then hands rows to the IO writer. */
    private suspend fun runSampler(rec: ActiveRecording) {
        val periodNs = 1_000_000_000L / rec.settings.sensorRateHz
        var next = rec.requestNs
        while (currentCoroutineContext().isActive) {
            val now = SystemClock.elapsedRealtimeNanos()
            val r = source.read(rec.settings.northReference)
            val videoStart = rec.videoStartNs
            rec.writer.write(
                TelemetryRow(
                    timestampNs = now,
                    elapsedMs = (now - rec.requestNs) / 1e6,
                    // Wall time derived from the monotonic clock, so it never jumps if the clock is adjusted mid-recording.
                    utcMs = rec.wallStartMs + (now - rec.requestNs) / 1_000_000,
                    videoFrameTimeMs = if (videoStart == 0L) Double.NaN else (now - videoStart) / 1e6,
                    latitude = r.latitude,
                    longitude = r.longitude,
                    gpsAltitudeM = r.gpsAltitudeM,
                    baroAltitudeM = r.baroAltitudeM,
                    speedMps = r.speedMps,
                    gpsAccuracyM = r.gpsAccuracyM,
                    compassDeg = r.compassDeg,
                    yawDeg = r.yawDeg,
                    pitchDeg = r.pitchDeg,
                    rollDeg = r.rollDeg,
                    lightLux = r.lightLux
                )
            )
            if (rec.firstRowNs == 0L) rec.firstRowNs = now
            rec.lastRowNs = now
            rec.rows++

            next += periodNs
            val waitMs = (next - SystemClock.elapsedRealtimeNanos()) / 1_000_000
            if (waitMs > 0) delay(waitMs)
            else if (waitMs < -250) next = SystemClock.elapsedRealtimeNanos() // fell behind; resync the grid
        }
    }

    private fun onVideoEvent(rec: ActiveRecording, event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Start -> rec.videoStartNs = SystemClock.elapsedRealtimeNanos()
            is VideoRecordEvent.Finalize -> finishRecording(rec, event)
            is VideoRecordEvent.Status -> {
                val audio = event.recordingStats.audioStats
                val db = if (rec.settings.recordAudio && audio.audioState == AudioStats.AUDIO_STATE_ACTIVE)
                    MicLevelMeter.amplitudeToDb(audio.audioAmplitude) else Double.NaN
                _ui.update { it.copy(micDb = db) }
            }
            else -> Unit
        }
    }

    private fun finishRecording(rec: ActiveRecording, event: VideoRecordEvent.Finalize) {
        val endNs = SystemClock.elapsedRealtimeNanos()
        active = null
        _ui.update { it.copy(isRecording = false, elapsedMs = 0L) }

        viewModelScope.launch {
            rec.sampler?.cancelAndJoin()
            rec.writer.close() // flushes and closes telemetry.csv

            val unusable = event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA
            if (unusable) {
                rec.dir.deleteRecursively()
                _ui.update { it.copy(error = "Recording was too short to save.") }
            } else {
                val durationMs = event.recordingStats.recordedDurationNanos / 1_000_000
                withContext(Dispatchers.IO) {
                    recordings.writeMetadata(rec.dir, buildMetadata(rec, endNs, durationMs))
                }
                val problem = when {
                    event.hasError() -> "Recording stopped with error code ${event.error}; the file may be incomplete."
                    rec.writer.error != null -> "Telemetry write failed: ${rec.writer.error?.message}"
                    else -> null
                }
                _ui.update { it.copy(lastSaved = rec.dir.name, error = problem) }
            }
            if (!viewfinderShown) scheduleCameraShutdown()
            if (!screenVisible) {
                stopSensors()
                resetToBackCamera()
            } else updateMic()
        }
    }

    private fun buildMetadata(rec: ActiveRecording, endNs: Long, durationMs: Long): JSONObject {
        val s = rec.settings
        return JSONObject().apply {
            put("recording", rec.dir.name)
            put("camera", if (rec.front) "front" else "back")
            put("clock", "SystemClock.elapsedRealtimeNanos (monotonic, includes deep sleep)")
            put("wall_clock_start_ms", rec.wallStartMs)
            put("record_request_ns", rec.requestNs)
            put("video_start_ns", rec.videoStartNs)
            put("video_end_ns", endNs)
            put("telemetry_first_row_ns", rec.firstRowNs)
            put("telemetry_last_row_ns", rec.lastRowNs)
            put("telemetry_rows", rec.rows)
            put("video_duration_ms", durationMs)
            put(
                "alignment",
                "elapsed_ms = (timestamp_ns - record_request_ns) / 1e6. " +
                    "video_frame_time_ms = (timestamp_ns - video_start_ns) / 1e6, empty for rows logged before " +
                    "the encoder reported its start. video_start_ns approximates the first frame; " +
                    "expect a few tens of ms of start latency."
            )
            put("resolution_setting", s.resolution.name)
            put("fps_target", s.fps)
            put("stabilization", s.stabilization)
            put("audio", s.recordAudio)
            put("sensor_rate_hz", s.sensorRateHz)
            put("gps_interval_ms", s.gpsIntervalMs)
            put("north_reference", s.northReference.name)
            put("csv_angle_unit", "degrees")
            put("csv_columns_note", "yaw_deg is the compass heading wrapped to -180..180; compass_deg is 0..360.")
        }
    }

    private companion object {
        const val CAMERA_IDLE_MS = 5_000L
    }

    override fun onCleared() {
        active?.sampler?.cancel()
        sensorsRunning = false
        orientation.stop()
        location.stop()
        micMeter.stop()
        sensorExecutor.shutdown()
        camera.stop()
        camera.shutdown()
        super.onCleared()
    }
}
