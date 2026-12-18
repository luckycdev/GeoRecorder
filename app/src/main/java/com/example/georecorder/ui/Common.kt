package com.example.georecorder.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.example.georecorder.data.AngleUnit
import java.util.Locale

@Composable
fun GeoRecorderTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

data class PermissionState(val camera: Boolean, val location: Boolean, val audio: Boolean, val storage: Boolean) {
    companion object {
        fun read(context: Context) = PermissionState(
            camera = granted(context, Manifest.permission.CAMERA),
            location = granted(context, Manifest.permission.ACCESS_FINE_LOCATION) ||
                granted(context, Manifest.permission.ACCESS_COARSE_LOCATION),
            audio = granted(context, Manifest.permission.RECORD_AUDIO),
            storage = com.example.georecorder.data.RecordingRepository.hasPublicStorageAccess(context)
        )

        private fun granted(context: Context, permission: String) =
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    /** Permissions still worth asking for. Microphone is only requested when audio recording is enabled. */
    fun missing(audioEnabled: Boolean): Array<String> = buildList {
        if (!camera) add(Manifest.permission.CAMERA)
        if (!location) {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (audioEnabled && !audio) add(Manifest.permission.RECORD_AUDIO)
        // Android 10 and older ask for storage like any permission; Android 11+ uses a settings screen instead.
        if (Build.VERSION.SDK_INT < 30 && !storage) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }.toTypedArray()
}

fun formatAngle(deg: Double, unit: AngleUnit): String = when {
    deg.isNaN() -> "—"
    unit == AngleUnit.RADIANS -> String.format(Locale.US, "%.3f rad", Math.toRadians(deg))
    else -> String.format(Locale.US, "%.1f°", deg)
}

fun formatNumber(v: Double, decimals: Int, suffix: String = ""): String =
    if (v.isNaN()) "—" else String.format(Locale.US, "%.${decimals}f%s", v, suffix)

fun formatDuration(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%02d:%02d", m, s)
}

fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
    bytes >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
    bytes >= 1L shl 10 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
