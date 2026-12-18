package com.example.georecorder

import android.content.Intent
import android.os.Build
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import android.widget.Toast
import androidx.core.app.ActivityCompat
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.georecorder.ui.PermissionState
import com.example.georecorder.ui.GeoRecorderTheme
import com.example.georecorder.ui.record.RecordScreen
import com.example.georecorder.ui.recordings.RecordingsScreen
import com.example.georecorder.ui.record.RecordViewModel
import com.example.georecorder.ui.update.UpdateDialog
import com.example.georecorder.ui.update.UpdateViewModel
import com.example.georecorder.ui.update.ensureInstallPermission
import com.example.georecorder.ui.update.launchInstaller
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.example.georecorder.ui.settings.SettingsScreen
import com.example.georecorder.ui.settings.SettingsViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            GeoRecorderTheme { MainScreen() }
        }
    }
}

private enum class Tab(val label: String, val icon: ImageVector) {
    RECORD("Record", Icons.Default.FiberManualRecord),
    RECORDINGS("Recordings", Icons.Default.VideoLibrary),
    SETTINGS("Settings", Icons.Default.Settings)
}

@Composable
private fun MainScreen(settingsVm: SettingsViewModel = viewModel()) {
    val context = LocalContext.current
    val activity = context as ComponentActivity
    val settings by settingsVm.settings.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(Tab.RECORD) }

    var permissions by remember { mutableStateOf(PermissionState.read(context)) }
    fun openAppSettings() {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        )
    }

    // True when the request came from the "Allow" button on the Record tab (not the launch prompt).
    var fromBanner by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val now = PermissionState.read(context)
        permissions = now
        val missing = now.missing(settings.recordAudio)
        // Android stops showing the prompt after repeated denials; then only app settings can fix it.
        val cannotAskAgain = missing.isNotEmpty() && missing.none {
            ActivityCompat.shouldShowRequestPermissionRationale(activity, it)
        }
        if (fromBanner && cannotAskAgain) {
            Toast.makeText(context, "Turn these on under Permissions in app settings.", Toast.LENGTH_LONG).show()
            openAppSettings()
        }
        fromBanner = false
    }
    // Camera, location and microphone are requested together.
    fun requestMissing() {
        val missing = permissions.missing(settings.recordAudio)
        if (missing.isNotEmpty()) permissionLauncher.launch(missing)
    }

    // Android 11+: shared-storage access is a special settings screen, so explain it first.
    fun openStorageSettings() {
        if (Build.VERSION.SDK_INT >= 30) {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
            )
        } else requestMissing()
    }
    var askedStorage by rememberSaveable { mutableStateOf(false) }
    var showStorageDialog by remember { mutableStateOf(false) }
    LaunchedEffect(permissions) {
        if (Build.VERSION.SDK_INT >= 30 && !permissions.storage && !askedStorage && permissions.camera) {
            askedStorage = true
            showStorageDialog = true
        }
    }
    if (showStorageDialog) {
        AlertDialog(
            onDismissRequest = { showStorageDialog = false },
            title = { Text("Save recordings to a folder?") },
            text = {
                Text(
                    "Android is blocking saves to Documents/${BuildConfig.APP_NAME}. Allow \"All files access\" so " +
                        "recordings go there, where any file manager can find them. Without it they stay in hidden app storage."
                )
            },
            confirmButton = {
                TextButton(onClick = { showStorageDialog = false; openStorageSettings() }) { Text("Allow") }
            },
            dismissButton = { TextButton(onClick = { showStorageDialog = false }) { Text("Not now") } }
        )
    }

    // Ask once on launch; re-read after returning from system settings.
    var askedOnLaunch by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!askedOnLaunch) {
            askedOnLaunch = true
            requestMissing()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { permissions = PermissionState.read(context) }

    // ---- in-app updates: popup + installer hand-off
    val updateVm: UpdateViewModel = viewModel()
    val update by updateVm.ui.collectAsStateWithLifecycle()
    val installFile by updateVm.installFile.collectAsStateWithLifecycle()
    val recordVm: RecordViewModel = viewModel()
    val recording by remember { recordVm.ui.map { it.isRecording }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(false)

    LaunchedEffect(installFile) {
        installFile?.let {
            launchInstaller(context, it)
            updateVm.consumeInstallFile()
        }
    }
    val pending = update.available
    // Never interrupt a recording with a popup.
    if (update.promptVisible && pending != null && !recording) {
        UpdateDialog(
            info = pending,
            downloadProgress = update.downloadProgress,
            onNotNow = updateVm::notNow,
            onInstall = { if (ensureInstallPermission(context)) updateVm.startDownload() }
        )
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t },
                        icon = { Icon(t.icon, contentDescription = t.label) },
                        label = { Text(t.label) }
                    )
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (tab) {
                Tab.RECORD -> RecordScreen(
                    permissions = permissions,
                    onRequestPermissions = ::requestMissing,
                    onOpenAppSettings = ::openAppSettings,
                    onFixStorage = ::openStorageSettings,
                    onFixPermissions = {
                        fromBanner = true
                        requestMissing()
                    }
                )
                Tab.RECORDINGS -> RecordingsScreen()
                Tab.SETTINGS -> SettingsScreen(
                    permissions = permissions,
                    onPermissionsChanged = { permissions = PermissionState.read(context) }
                )
            }
        }
    }
}
