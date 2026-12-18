package com.example.georecorder.ui.settings

import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.example.georecorder.BuildConfig
import com.example.georecorder.R
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.georecorder.data.AngleUnit
import com.example.georecorder.data.AppVersion
import com.example.georecorder.data.NorthReference
import com.example.georecorder.data.VideoResolution
import com.example.georecorder.ui.PermissionState
import com.example.georecorder.ui.update.UpdateViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    permissions: PermissionState,
    onPermissionsChanged: () -> Unit,
    vm: SettingsViewModel = viewModel(),
    updateVm: UpdateViewModel = viewModel()
) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val isBeta = AppVersion.parse(BuildConfig.VERSION_NAME)?.isPrerelease == true
    val upd by updateVm.ui.collectAsStateWithLifecycle()
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        onPermissionsChanged()
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
        Section("Video")
        ChoiceSetting(
            "Resolution", "Higher is sharper but makes bigger files.",
            VideoResolution.entries, s.resolution, { it.label }
        ) { v -> vm.update { it.copy(resolution = v) } }
        ChoiceSetting(
            "Frame rate", "Higher is smoother but makes bigger files.",
            listOf(30, 60), s.fps, { "$it FPS" }
        ) { v -> vm.update { it.copy(fps = v) } }
        SwitchSetting(
            "Video stabilization", "Leave off so the angle data matches the video.", s.stabilization
        ) { v -> vm.update { it.copy(stabilization = v) } }
        SwitchSetting(
            "Record audio", "Also shows the mic level on the Record screen.", s.recordAudio
        ) { v ->
            vm.update { it.copy(recordAudio = v) }
            if (v && !permissions.audio) micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }

        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Section("Telemetry")
        ChoiceSetting(
            "Sensor logging rate", "How many data rows are saved per second.",
            listOf(10, 30, 50, 100), s.sensorRateHz, { "$it Hz" }
        ) { v -> vm.update { it.copy(sensorRateHz = v) } }
        ChoiceSetting(
            "GPS update interval", "Faster uses more battery.",
            listOf(100L, 500L, 1000L), s.gpsIntervalMs,
            { when (it) { 100L -> "100 ms (10 Hz)"; 500L -> "500 ms (2 Hz)"; else -> "1000 ms (1 Hz)" } }
        ) { v -> vm.update { it.copy(gpsIntervalMs = v) } }
        ChoiceSetting(
            "Angle units", "Only changes what is shown. Saved files always use degrees.",
            AngleUnit.entries, s.angleUnit, { it.label }
        ) { v -> vm.update { it.copy(angleUnit = v) } }
        ChoiceSetting(
            "North reference", "Magnetic is what a compass shows. True needs a GPS fix.",
            NorthReference.entries, s.northReference, { it.label }
        ) { v -> vm.update { it.copy(northReference = v) } }

        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Section("Recording")
        SwitchSetting("Keep screen awake", "While recording.", s.keepScreenAwake) { v ->
            vm.update { it.copy(keepScreenAwake = v) }
        }

        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Section("Updates")
        SwitchSetting(
            "Check for updates automatically",
            "Checks when the app opens and about once an hour." +
                if (isBeta) " You're on a beta, so you'll also hear about newer betas." else "",
            s.autoUpdateCheck
        ) { v -> vm.update { it.copy(autoUpdateCheck = v) } }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            OutlinedButton(
                onClick = updateVm::checkNow,
                enabled = !upd.checking && upd.downloadProgress == null
            ) { Text(if (upd.checking) "Checking…" else "Check for updates") }
            upd.status?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }

        AboutFooter()
    }
}

@Composable
private fun AboutFooter() {
    val context = LocalContext.current
    val appName = stringResource(R.string.app_name)
    HorizontalDivider(Modifier.padding(top = 16.dp, bottom = 8.dp))
    Row(
        Modifier.fillMaxWidth().padding(bottom = 16.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "$appName v${BuildConfig.VERSION_NAME}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        IconButton(onClick = {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BuildConfig.GITHUB_URL)))
        }) {
            Icon(painterResource(R.drawable.ic_github), contentDescription = "$appName on GitHub")
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(
        title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> ChoiceSetting(
    title: String,
    subtitle: String,
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(
            Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            options.forEach { option ->
                FilterChip(
                    selected = option == selected,
                    onClick = { onSelect(option) },
                    label = { Text(label(option)) }
                )
            }
        }
    }
}

@Composable
private fun SwitchSetting(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
