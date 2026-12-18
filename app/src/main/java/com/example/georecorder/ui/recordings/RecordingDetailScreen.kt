package com.example.georecorder.ui.recordings

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.georecorder.data.AngleUnit
import com.example.georecorder.data.ExportKind
import com.example.georecorder.data.RecordingSession
import com.example.georecorder.data.TelemetryRow
import com.example.georecorder.data.formatUtc
import com.example.georecorder.ui.formatAngle
import com.example.georecorder.ui.formatBytes
import com.example.georecorder.ui.formatDuration
import com.example.georecorder.ui.formatNumber
import kotlinx.coroutines.delay
import kotlin.math.max

private class TableColumn(val title: String, val width: Dp, val value: (TelemetryRow) -> String)

private val tableColumns = listOf(
    TableColumn("elapsed_ms", 92.dp) { formatNumber(it.elapsedMs, 1) },
    TableColumn("utc_time", 170.dp) { formatUtc(it.utcMs).ifEmpty { "—" } },
    TableColumn("video_ms", 92.dp) { formatNumber(it.videoFrameTimeMs, 1) },
    TableColumn("lat", 96.dp) { formatNumber(it.latitude, 6) },
    TableColumn("lon", 96.dp) { formatNumber(it.longitude, 6) },
    TableColumn("gps_alt", 70.dp) { formatNumber(it.gpsAltitudeM, 1) },
    TableColumn("baro_alt", 70.dp) { formatNumber(it.baroAltitudeM, 1) },
    TableColumn("speed", 60.dp) { formatNumber(it.speedMps, 1) },
    TableColumn("acc", 52.dp) { formatNumber(it.gpsAccuracyM, 0) },
    TableColumn("compass", 70.dp) { formatNumber(it.compassDeg, 1) },
    TableColumn("yaw", 66.dp) { formatNumber(it.yawDeg, 1) },
    TableColumn("pitch", 62.dp) { formatNumber(it.pitchDeg, 1) },
    TableColumn("roll", 62.dp) { formatNumber(it.rollDeg, 1) },
    TableColumn("lux", 60.dp) { formatNumber(it.lightLux, 0) }
)

@Composable
fun RecordingDetailScreen(
    recording: RecordingSession,
    onBack: () -> Unit,
    onDelete: () -> Unit,
    vm: RecordingDetailViewModel = viewModel(key = recording.name)
) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val table by vm.table.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()

    LaunchedEffect(recording.name) { vm.load(recording) }
    LaunchedEffect(message) {
        message?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            vm.consumeMessage()
        }
    }

    // ---- player
    val player = remember(recording.name) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(recording.videoFile)))
            prepare()
            playWhenReady = false
        }
    }
    var isPlaying by remember { mutableStateOf(false) }
    var durationMs by remember { mutableLongStateOf(recording.durationMs) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && player.duration > 0) durationMs = player.duration
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(player) {
        while (true) {
            if (!dragging) positionMs = player.currentPosition
            delay(33)
        }
    }

    val rowIndex = table.indexAt(positionMs.toDouble())
    val current = table.rows.getOrNull(rowIndex)

    // ---- export helpers (Downloads needs a permission only on Android 8-9)
    var pendingDownload by remember { mutableStateOf<ExportKind?>(null) }
    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val kind = pendingDownload
        pendingDownload = null
        if (ok && kind != null) vm.saveToDownloads(recording, kind)
        else Toast.makeText(context, "Storage permission is needed to save files", Toast.LENGTH_LONG).show()
    }
    fun saveToDownloads(kind: ExportKind) {
        val needsPermission = Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            pendingDownload = kind
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else vm.saveToDownloads(recording, kind)
    }

    var showDelete by remember { mutableStateOf(false) }
    var showDownloadMenu by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(recording.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { showDelete = true }) { Icon(Icons.Default.Delete, "Delete") }
        }

        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setBackgroundColor(android.graphics.Color.BLACK)
                    this.player = player
                }
            },
            update = { it.player = player },
            modifier = Modifier.fillMaxWidth().height(260.dp)
        )

        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = {
                if (isPlaying) player.pause() else {
                    if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                    player.play()
                }
            }) {
                Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, if (isPlaying) "Pause" else "Play")
            }
            Text(formatDuration(positionMs), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            Slider(
                value = positionMs.toFloat().coerceIn(0f, max(1f, durationMs.toFloat())),
                onValueChange = {
                    dragging = true
                    positionMs = it.toLong()
                    player.seekTo(it.toLong())
                },
                onValueChangeFinished = { dragging = false },
                valueRange = 0f..max(1f, durationMs.toFloat()),
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
            )
            Text(formatDuration(durationMs), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        }

        TelemetryReadout(current, settings.angleUnit)

        // ---- actions
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(onClick = {
                vm.prepare(recording, ExportKind.VIDEO) { shareFile(context, it, ExportKind.VIDEO.mime, "Share video") }
            }) { Icon(Icons.Default.Share, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp)); Text("Video") }
            OutlinedButton(onClick = {
                vm.prepare(recording, ExportKind.CSV) { shareFile(context, it, ExportKind.CSV.mime, "Share telemetry") }
            }) { Icon(Icons.Default.Share, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp)); Text("CSV") }
            OutlinedButton(onClick = {
                vm.prepare(recording, ExportKind.ZIP) { shareFile(context, it, ExportKind.ZIP.mime, "Share recording") }
            }) { Icon(Icons.Default.Share, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp)); Text("ZIP") }
            Box {
                OutlinedButton(onClick = { showDownloadMenu = true }) {
                    Icon(Icons.Default.Download, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp)); Text("Save to Downloads")
                }
                DropdownMenu(expanded = showDownloadMenu, onDismissRequest = { showDownloadMenu = false }) {
                    DropdownMenuItem(text = { Text("Whole recording (.zip)") }, onClick = {
                        showDownloadMenu = false; saveToDownloads(ExportKind.ZIP)
                    })
                    DropdownMenuItem(text = { Text("Video (${formatBytes(recording.videoBytes)})") }, onClick = {
                        showDownloadMenu = false; saveToDownloads(ExportKind.VIDEO)
                    })
                    DropdownMenuItem(text = { Text("Telemetry CSV (${formatBytes(recording.csvBytes)})") }, onClick = {
                        showDownloadMenu = false; saveToDownloads(ExportKind.CSV)
                    })
                }
            }
            OutlinedButton(onClick = { openSavedFolder(context, recording) }) {
                Icon(Icons.Default.FolderOpen, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp)); Text("View in folder")
            }
        }

        Text(
            "Telemetry (${table.rows.size} rows)",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp)
        )
        TelemetryTableView(table.rows, rowIndex)
        Spacer(Modifier.height(24.dp))
    }

    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text("Delete recording?") },
            text = { Text("The video, telemetry CSV and metadata for ${recording.name} will be permanently deleted.") },
            confirmButton = {
                TextButton(onClick = { showDelete = false; onDelete() }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { showDelete = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun TelemetryReadout(row: TelemetryRow?, unit: AngleUnit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth()) {
                ReadoutItem("Pitch", formatAngle(row?.pitchDeg ?: Double.NaN, unit), Modifier.weight(1f))
                ReadoutItem("Roll", formatAngle(row?.rollDeg ?: Double.NaN, unit), Modifier.weight(1f))
                ReadoutItem("Compass", formatAngle(row?.compassDeg ?: Double.NaN, unit), Modifier.weight(1f))
                ReadoutItem("Yaw", formatAngle(row?.yawDeg ?: Double.NaN, unit), Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth()) {
                ReadoutItem(
                    "Lat / Lon",
                    if (row == null || row.latitude.isNaN()) "—" else "${formatNumber(row.latitude, 6)}, ${formatNumber(row.longitude, 6)}",
                    Modifier.weight(2f)
                )
                ReadoutItem("GPS alt", formatNumber(row?.gpsAltitudeM ?: Double.NaN, 1, " m"), Modifier.weight(1f))
                ReadoutItem("Baro alt", formatNumber(row?.baroAltitudeM ?: Double.NaN, 1, " m"), Modifier.weight(1f))
                ReadoutItem("Light", formatNumber(row?.lightLux ?: Double.NaN, 0, " lx"), Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ReadoutItem(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
    }
}

@Composable
private fun TelemetryTableView(rows: List<TelemetryRow>, highlighted: Int) {
    val totalWidth = tableColumns.fold(0.dp) { acc, c -> acc + c.width }
    val listState = rememberLazyListState()
    LaunchedEffect(highlighted) {
        if (highlighted >= 0) listState.scrollToItem(max(0, highlighted - 3))
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).horizontalScroll(rememberScrollState())
    ) {
        Row(Modifier.width(totalWidth).background(MaterialTheme.colorScheme.surfaceVariant)) {
            tableColumns.forEach { c ->
                Text(c.title, Modifier.width(c.width).padding(4.dp), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            }
        }
        HorizontalDivider(Modifier.width(totalWidth))
        LazyColumn(Modifier.width(totalWidth).height(260.dp), state = listState) {
            itemsIndexed(rows) { i, r ->
                val bg = if (i == highlighted) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
                Row(Modifier.width(totalWidth).background(bg)) {
                    tableColumns.forEach { c ->
                        Text(c.value(r), Modifier.width(c.width).padding(horizontal = 4.dp, vertical = 2.dp),
                            fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }
}
