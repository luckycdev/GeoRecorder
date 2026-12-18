package com.example.georecorder.ui.record

import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.georecorder.data.AngleUnit
import com.example.georecorder.sensor.TelemetryReading
import com.example.georecorder.ui.PermissionState
import com.example.georecorder.ui.formatAngle
import com.example.georecorder.ui.formatDuration
import com.example.georecorder.ui.formatNumber

@Composable
fun RecordScreen(
    permissions: PermissionState,
    onRequestPermissions: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onFixPermissions: () -> Unit,
    onFixStorage: () -> Unit,
    vm: RecordViewModel = viewModel()
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val s = settings
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val view = LocalView.current

    DisposableEffect(Unit) {
        vm.onScreenVisible(true)
        onDispose {
            vm.onScreenVisible(false)
            vm.releaseCamera()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { vm.onScreenVisible(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.onScreenVisible(false) }
    LaunchedEffect(permissions.location, s?.gpsIntervalMs) { vm.restartLocation() }
    LaunchedEffect(permissions.audio, s?.recordAudio) { vm.updateMic() }

    val keepAwake = ui.isRecording && (s?.keepScreenAwake == true)
    DisposableEffect(keepAwake) {
        view.keepScreenOn = keepAwake
        onDispose { view.keepScreenOn = false }
    }

    if (s == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    if (!permissions.camera) {
        PermissionGate(onRequestPermissions, onOpenAppSettings)
        return
    }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    LaunchedEffect(s.resolution, s.fps, s.stabilization, ui.frontCamera) {
        vm.bindCamera(lifecycleOwner, previewView, s)
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

        Column(
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp, start = 12.dp, end = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            TelemetryPill(
                reading = ui.live,
                unit = s.angleUnit,
                micDb = ui.micDb,
                audioEnabled = s.recordAudio
            )
            val micMissing = s.recordAudio && !permissions.audio
            if (!permissions.location || micMissing) {
                val lines = buildList {
                    if (!permissions.location) add("Location is off: GPS, altitude and true-north readings will be empty.")
                    if (micMissing) add("Microphone is off: videos will be recorded without audio.")
                }
                Spacer(Modifier.size(8.dp))
                WarningBanner(lines.joinToString("\n"), onFixPermissions)
            }
            if (!permissions.storage) {
                Spacer(Modifier.size(8.dp))
                WarningBanner(
                    "File access is off: recordings go to hidden app storage instead of Documents/GeoRecorder.",
                    onFixStorage
                )
            }
        }

        Column(
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 28.dp, start = 16.dp, end = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            ui.error?.let { message ->
                Row(
                    Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xCC8B1A1A)).padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(message, color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f, fill = false))
                    TextButton(onClick = vm::dismissError) { Text("OK", color = Color.White) }
                }
                Spacer(Modifier.size(12.dp))
            }
            ui.lastSaved?.takeIf { !ui.isRecording }?.let {
                Text("Saved $it", color = Color.White, fontSize = 13.sp,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0x99000000)).padding(horizontal = 12.dp, vertical = 6.dp))
                Spacer(Modifier.size(12.dp))
            }
            if (ui.isRecording) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0x99000000)).padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(Color.Red))
                    Spacer(Modifier.size(8.dp))
                    Text(formatDuration(ui.elapsedMs), color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 16.sp)
                }
                Spacer(Modifier.size(12.dp))
            }
            RecordButton(isRecording = ui.isRecording, onClick = vm::toggleRecording)
        }
    }
}

@Composable
private fun RecordButton(isRecording: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier.size(76.dp).border(4.dp, Color.White, CircleShape).padding(7.dp)
            .clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.size(if (isRecording) 28.dp else 60.dp)
                .clip(if (isRecording) RoundedCornerShape(6.dp) else CircleShape)
                .background(Color(0xFFFF3B30))
        )
    }
}

@Composable
private fun TelemetryPill(
    reading: TelemetryReading,
    unit: AngleUnit,
    micDb: Double,
    audioEnabled: Boolean,
    modifier: Modifier = Modifier
) {
    val acc = reading.gpsAccuracyM
    val dot = when {
        !reading.hasFix -> Color(0xFFFF453A)
        acc <= 10 -> Color(0xFF30D158)
        acc <= 30 -> Color(0xFFFFD60A)
        else -> Color(0xFFFF9F0A)
    }
    Row(
        modifier = modifier.clip(RoundedCornerShape(18.dp)).background(Color(0x8C000000))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.size(10.dp))
        Column {
            Text(
                "P ${formatAngle(reading.pitchDeg, unit)}  R ${formatAngle(reading.rollDeg, unit)}  " +
                    "HDG ${formatAngle(reading.compassDeg, unit)}",
                color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 12.sp
            )
            Text(
                if (reading.hasFix)
                    "${formatNumber(reading.latitude, 5)}, ${formatNumber(reading.longitude, 5)}  " +
                        "ALT ${formatNumber(reading.gpsAltitudeM, 1, " m")}  ±${formatNumber(reading.gpsAccuracyM, 0, " m")}"
                else "GPS: waiting for fix…",
                color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 12.sp
            )
            Text(
                if (reading.satellitesVisible < 0) "SATS: —"
                else "SATS ${reading.satellitesUsed} used / ${reading.satellitesVisible} visible",
                color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 12.sp
            )
            Text(
                when {
                    !audioEnabled -> "MIC: off"
                    micDb.isNaN() -> "MIC —"
                    else -> "MIC ${formatNumber(micDb, 0)} dBFS"
                } + "  LUX ${formatNumber(reading.lightLux, 0)}",
                color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun WarningBanner(text: String, onFix: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xE68B1A1A)).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f, fill = false))
        TextButton(onClick = onFix) { Text("Allow", color = Color.White) }
    }
}

@Composable
private fun PermissionGate(onRequest: () -> Unit, onOpenAppSettings: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Camera access needed", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.size(8.dp))
        Text(
            "Camera is required to record. Location improves the telemetry (GPS rows stay empty without it), " +
                "and the microphone is only used if you turn on audio in Settings.",
            textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium
        )
        Spacer(Modifier.size(20.dp))
        Button(onClick = onRequest, modifier = Modifier.fillMaxWidth()) { Text("Grant permissions") }
        TextButton(onClick = onOpenAppSettings) { Text("Open app settings") }
    }
}
