package com.example.georecorder.camera

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.util.Range
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.example.georecorder.data.AppSettings
import com.example.georecorder.data.VideoResolution
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** Clean CameraX video recording (no overlay is drawn into the file). All methods run on the main thread. */
@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
class CameraRecorder(private val context: Context) {

    private val mainExecutor: Executor = ContextCompat.getMainExecutor(context)
    private var provider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var boundKey: String? = null

    /**
     * Binds preview + video capture. Returns an error message or null on success.
     * If a recording is running the use cases stay as they are and only the preview surface is re-attached.
     */
    suspend fun bind(owner: LifecycleOwner, previewView: PreviewView, settings: AppSettings, front: Boolean = false): String? {
        if (recording != null) {
            preview?.setSurfaceProvider(previewView.surfaceProvider)
            return null
        }
        val key = "${settings.resolution}|${settings.fps}|${settings.stabilization}|$front"
        if (videoCapture != null && boundKey == key) {
            // Already running with identical settings (e.g. coming back from another tab): just re-attach the viewfinder.
            preview?.setSurfaceProvider(previewView.surfaceProvider)
            return null
        }
        return try {
            val cameraProvider = provider
                ?: ProcessCameraProvider.getInstance(context).await(mainExecutor).also { provider = it }
            val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            val fpsRange = pickFpsRange(cameraProvider, selector, settings.fps)

            val quality = when (settings.resolution) {
                VideoResolution.HD -> Quality.HD
                VideoResolution.FHD -> Quality.FHD
                VideoResolution.UHD -> Quality.UHD
            }
            // Falls back to the nearest supported quality when e.g. 4K is not available.
            val qualitySelector = QualitySelector.from(
                quality, FallbackStrategy.lowerQualityOrHigherThan(quality)
            )
            val recorder = Recorder.Builder().setQualitySelector(qualitySelector).build()

            val videoBuilder = VideoCapture.Builder(recorder)
                .setVideoStabilizationEnabled(settings.stabilization)
            val previewBuilder = Preview.Builder()

            if (fpsRange != null) {
                videoBuilder.setTargetFrameRate(fpsRange)
                Camera2Interop.Extender(videoBuilder)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
                Camera2Interop.Extender(previewBuilder)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
            }
            if (!settings.stabilization) {
                // Keep optics fixed relative to the IMU as well.
                Camera2Interop.Extender(videoBuilder).setCaptureRequestOption(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF
                )
            }

            val newPreview = previewBuilder.build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val newVideo = videoBuilder.build()

            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(owner, selector, newPreview, newVideo)
            preview = newPreview
            videoCapture = newVideo
            boundKey = key
            null
        } catch (e: Exception) {
            "Camera error: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** Picks a supported AE target range: exact fps if possible, else 30 fps, else leaves CameraX default. */
    private fun pickFpsRange(p: ProcessCameraProvider, selector: CameraSelector, wanted: Int): Range<Int>? {
        val info = selector.filter(p.availableCameraInfos).firstOrNull() ?: return null
        val ranges = Camera2CameraInfo.from(info)
            .getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?: return null

        fun find(fps: Int): Range<Int>? =
            ranges.firstOrNull { it.lower == fps && it.upper == fps }
                ?: ranges.filter { it.upper == fps }.maxByOrNull { it.lower }

        return find(wanted) ?: if (wanted > 30) find(30) else null
    }

    /** Starts recording to [file]. [onEvent] is called on the main thread for every recorder event. */
    @SuppressLint("MissingPermission")
    fun start(file: File, withAudio: Boolean, onEvent: (VideoRecordEvent) -> Unit): Boolean {
        val capture = videoCapture ?: return false
        if (recording != null) return false
        return try {
            var pending = capture.output.prepareRecording(context, FileOutputOptions.Builder(file).build())
            if (withAudio) pending = pending.withAudioEnabled()
            recording = pending.start(mainExecutor) { event ->
                if (event is VideoRecordEvent.Finalize) recording = null
                onEvent(event)
            }
            true
        } catch (e: Exception) {
            recording = null
            false
        }
    }

    fun stop() {
        recording?.stop()
    }

    /**
     * Called when the viewfinder goes away. The camera stays bound so returning to the Record tab is
     * instant; only the preview surface is detached. A running recording keeps going either way.
     */
    fun release() {
        preview?.setSurfaceProvider(null)
    }

    /** Fully unbinds the camera (used when the view model is destroyed). */
    fun shutdown() {
        if (recording == null) {
            provider?.unbindAll()
            preview = null
            videoCapture = null
            boundKey = null
        }
    }

    private suspend fun <T> ListenableFuture<T>.await(executor: Executor): T =
        suspendCancellableCoroutine { cont ->
            addListener({
                try {
                    cont.resume(get())
                } catch (e: Exception) {
                    cont.resumeWithException(e)
                }
            }, executor)
        }
}
