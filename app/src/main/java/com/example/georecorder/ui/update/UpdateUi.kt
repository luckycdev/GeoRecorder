package com.example.georecorder.ui.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.georecorder.BuildConfig
import com.example.georecorder.data.UpdateInfo
import java.io.File

/** Small "update available" popup with Not now / Install. */
@Composable
fun UpdateDialog(info: UpdateInfo, downloadProgress: Float?, onNotNow: () -> Unit, onInstall: () -> Unit) {
    AlertDialog(
        onDismissRequest = onNotNow,
        title = { Text("Update available") },
        text = {
            Column {
                val kind = if (info.isPrerelease) " (beta)" else ""
                Text(
                    "${BuildConfig.APP_NAME} ${info.tag}$kind is available. You have v${BuildConfig.VERSION_NAME}.",
                    style = MaterialTheme.typography.bodyMedium
                )
                if (info.notes.isNotEmpty() && downloadProgress == null) {
                    Text(
                        info.notes,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 6,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 10.dp)
                    )
                }
                if (downloadProgress != null) {
                    LinearProgressIndicator(
                        progress = { downloadProgress },
                        modifier = Modifier.fillMaxWidth().padding(top = 14.dp)
                    )
                    Text(
                        "Downloading… ${(downloadProgress * 100).toInt()}%",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onInstall, enabled = downloadProgress == null) { Text("Install") }
        },
        dismissButton = { TextButton(onClick = onNotNow) { Text("Not now") } }
    )
}

/** True if the app may install APKs; otherwise opens the system screen where the user allows it. */
fun ensureInstallPermission(context: Context): Boolean {
    if (context.packageManager.canRequestPackageInstalls()) return true
    Toast.makeText(
        context,
        "Allow installs from ${BuildConfig.APP_NAME}, go back, then tap Install again.",
        Toast.LENGTH_LONG
    ).show()
    context.startActivity(
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
    return false
}

/** Opens the system package installer for a downloaded APK. */
fun launchInstaller(context: Context, apk: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "application/vnd.android.package-archive")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, "No installer found on this device.", Toast.LENGTH_LONG).show()
    }
}
