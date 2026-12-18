package com.example.georecorder.ui.recordings

import android.content.ClipData
import android.content.Context
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.DocumentsContract
import com.example.georecorder.BuildConfig
import com.example.georecorder.data.RecordingSession
import com.example.georecorder.data.RecordingRepository
import androidx.core.content.FileProvider
import java.io.File

fun shareFile(context: Context, file: File, mime: String, title: String) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(file.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, title))
}

/**
 * Opens the recording's folder in the system file manager. A recording in hidden app storage can't be
 * opened by file managers, so the user is told how to get it into Documents instead.
 */
@Suppress("DEPRECATION")
fun openSavedFolder(context: Context, recording: RecordingSession) {
    val storageRoot = android.os.Environment.getExternalStorageDirectory().absolutePath + "/"
    val path = recording.dir.absolutePath
        .takeIf { it.startsWith(storageRoot) && !it.startsWith(storageRoot + "Android/") }
        ?.removePrefix(storageRoot)
    if (path == null) {
        android.widget.Toast.makeText(
            context,
            "This recording is in hidden app storage. Allow All files access so recordings are saved to " +
                "Documents/${BuildConfig.APP_NAME}.",
            android.widget.Toast.LENGTH_LONG
        ).show()
        return
    }
    val folder = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$path")
    val viewFolder = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(folder, "vnd.android.document/directory")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(viewFolder)
    } catch (e: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e2: ActivityNotFoundException) {
            android.widget.Toast.makeText(context, "No file manager found. Look in $path.", android.widget.Toast.LENGTH_LONG).show()
        }
    }
}
