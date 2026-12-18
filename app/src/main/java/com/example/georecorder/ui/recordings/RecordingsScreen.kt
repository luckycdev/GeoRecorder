package com.example.georecorder.ui.recordings

import android.graphics.Bitmap
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import android.media.MediaMetadataRetriever
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Videocam
import androidx.activity.result.IntentSenderRequest
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.pulltorefresh.PullToRefreshContainer
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.input.nestedscroll.nestedScroll
import kotlinx.coroutines.flow.filter
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.georecorder.data.RecordingSession
import com.example.georecorder.ui.formatBytes
import com.example.georecorder.ui.formatDuration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun RecordingsScreen(vm: RecordingsViewModel = viewModel()) {
    val context = LocalContext.current
    val recordings by vm.recordings.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    var openName by rememberSaveable { mutableStateOf<String?>(null) }
    var showDelete by remember { mutableStateOf(false) }

    val pullState = rememberPullToRefreshState()
    LaunchedEffect(Unit) {
        snapshotFlow { pullState.isRefreshing }.filter { it }.collect {
            vm.reload()
            pullState.endRefresh()
        }
    }

    // Android asks the user before deleting files this install didn't create.
    val deleteRequest by vm.deleteRequest.collectAsStateWithLifecycle()
    val deleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        vm.afterDeleteRequest()
    }
    LaunchedEffect(deleteRequest) {
        deleteRequest?.let {
            deleteLauncher.launch(IntentSenderRequest.Builder(it).build())
            vm.deleteRequestLaunched()
        }
    }

    LaunchedEffect(Unit) { vm.refresh() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }
    LaunchedEffect(message) {
        message?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            vm.consumeMessage()
        }
    }

    // Saving to Downloads needs a permission only on Android 8-9.
    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) vm.saveSelectedToDownloads()
        else Toast.makeText(context, "Storage permission is needed to save files", Toast.LENGTH_LONG).show()
    }
    fun downloadSelected() {
        val needsPermission = Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        else vm.saveSelectedToDownloads()
    }

    val open = recordings.firstOrNull { it.name == openName }
    BackHandler(enabled = open != null) { openName = null }
    BackHandler(enabled = open == null && selected.isNotEmpty()) { vm.clearSelection() }

    if (open != null) {
        RecordingDetailScreen(
            recording = open,
            onBack = { openName = null },
            onDelete = { vm.delete(open) { openName = null } }
        )
        return
    }

    Column(Modifier.fillMaxSize()) {
        if (selected.isEmpty()) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Recordings", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = vm::refresh) { Icon(Icons.Default.Refresh, contentDescription = "Reload") }
            }
        } else {
            SelectionBar(
                count = selected.size,
                onDownload = ::downloadSelected,
                onShare = {
                    vm.shareSelected { zip -> shareFile(context, zip, "application/zip", "Share zip") }
                },
                onDelete = { showDelete = true }
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().nestedScroll(pullState.nestedScrollConnection)) {
        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            recordings.isEmpty() -> LazyColumn(Modifier.fillMaxSize()) {
                item {
                    Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                        Text("No recordings yet.\nRecord something from the Record tab.", style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            else -> LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(recordings, key = { it.name }) { s ->
                    val isSelected = s.name in selected
                    RecordingCard(
                        recording = s,
                        selected = isSelected,
                        onClick = { if (selected.isNotEmpty()) vm.toggleSelect(s.name) else openName = s.name },
                        onLongClick = { vm.toggleSelect(s.name) }
                    )
                }
            }
        }
        // The indicator rests just above the list, so draw it only while it is being pulled or refreshing.
        if (pullState.progress > 0f || pullState.isRefreshing) {
            PullToRefreshContainer(state = pullState, modifier = Modifier.align(Alignment.TopCenter))
        }
        }
    }

    if (showDelete) {
        val n = selected.size
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text(if (n == 1) "Delete recording?" else "Delete $n recordings?") },
            text = { Text("The video, telemetry CSV and metadata will be permanently deleted. This can't be undone.") },
            confirmButton = {
                TextButton(onClick = { showDelete = false; vm.deleteSelected() }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { showDelete = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun SelectionBar(
    count: Int,
    onDownload: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "$count selected",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f).padding(start = 12.dp)
            )
            BarAction(Icons.Default.Download, "Download zip", onDownload)
            BarAction(Icons.Default.Share, "Share zip", onShare)
            BarAction(Icons.Default.Delete, "Delete", onDelete)
        }
    }
}

@Composable
private fun BarAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier.clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, contentDescription = label)
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecordingCard(recording: RecordingSession, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val thumb by produceState<ImageBitmap?>(null, recording.name) {
        value = withContext(Dispatchers.IO) { loadThumbnail(recording) }
    }
    Card(
        modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick),
        colors = if (selected) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        else CardDefaults.cardColors()
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(width = 112.dp, height = 72.dp).clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                val bmp = thumb
                if (bmp != null) {
                    Image(bmp, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Icon(Icons.Default.Videocam, null)
                }
                if (selected) {
                    Box(Modifier.fillMaxSize().background(Color(0x66000000)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.CheckCircle, "Selected", tint = Color.White, modifier = Modifier.size(32.dp))
                    }
                }
            }
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(recording.startMillis)),
                    style = MaterialTheme.typography.titleSmall
                )
                val res = if (recording.width > 0) "${recording.width}×${recording.height}" else "—"
                val fps = if (recording.fps > 0) " · ${recording.fps} fps" else ""
                Text("${formatDuration(recording.durationMs)} · $res$fps", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Video ${formatBytes(recording.videoBytes)} · CSV ${formatBytes(recording.csvBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun loadThumbnail(recording: RecordingSession): ImageBitmap? {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(recording.videoFile.absolutePath)
        val frame = r.getFrameAtTime(300_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
        val targetW = 320
        val scaled = if (frame.width > targetW) {
            Bitmap.createScaledBitmap(frame, targetW, (frame.height * targetW.toFloat() / frame.width).toInt(), true)
        } else frame
        scaled.asImageBitmap()
    } catch (e: Exception) {
        null
    } finally {
        runCatching { r.release() }
    }
}
