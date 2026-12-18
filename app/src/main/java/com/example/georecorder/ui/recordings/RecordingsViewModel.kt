package com.example.georecorder.ui.recordings

import android.app.Application
import android.content.IntentSender
import android.os.Build
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.georecorder.data.AppSettings
import com.example.georecorder.data.ExportKind
import com.example.georecorder.data.RecordingSession
import com.example.georecorder.data.RecordingRepository
import com.example.georecorder.data.SettingsRepository
import com.example.georecorder.data.TelemetryTable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class RecordingsViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = RecordingRepository(app)

    private val _recordings = MutableStateFlow<List<RecordingSession>>(emptyList())
    val recordings: StateFlow<List<RecordingSession>> = _recordings.asStateFlow()

    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _selected = MutableStateFlow<Set<String>>(emptySet())
    val selected: StateFlow<Set<String>> = _selected.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun consumeMessage() {
        _message.value = null
    }

    suspend fun reload() {
        val list = repo.list()
        _recordings.value = list
        _loading.value = false
        val names = list.map { it.name }.toSet()
        _selected.update { it intersect names }
    }

    fun refresh() {
        viewModelScope.launch { reload() }
    }

    private val _deleteRequest = MutableStateFlow<IntentSender?>(null)
    /** A system "allow deleting these files?" dialog for the screen to launch. */
    val deleteRequest: StateFlow<IntentSender?> = _deleteRequest.asStateFlow()
    private var stuck: List<RecordingSession> = emptyList()

    fun deleteRequestLaunched() {
        _deleteRequest.value = null
    }

    private suspend fun deleteRecordings(list: List<RecordingSession>) {
        val failed = withContext(Dispatchers.IO) { list.filterNot { repo.delete(it) } }
        if (failed.isNotEmpty()) {
            val uris = withContext(Dispatchers.IO) { repo.mediaUris(failed) }
            if (uris.isNotEmpty() && Build.VERSION.SDK_INT >= 30) {
                stuck = failed
                _deleteRequest.value = MediaStore.createDeleteRequest(getApplication<Application>().contentResolver, uris).intentSender
            } else {
                _message.value = cannotDelete(failed)
            }
        }
        reload()
    }

    private fun cannotDelete(failed: List<RecordingSession>) =
        "Couldn't delete ${failed.joinToString { it.name }}. Android only lets the app that created a file delete it. " +
            "Delete the folder in your file manager."

    /** Called after the system delete dialog closes. */
    fun afterDeleteRequest() {
        viewModelScope.launch {
            val failed = withContext(Dispatchers.IO) { stuck.filterNot { repo.delete(it) } }
            stuck = emptyList()
            if (failed.isNotEmpty()) _message.value = cannotDelete(failed)
            reload()
        }
    }

    fun toggleSelect(name: String) {
        _selected.update { if (name in it) it - name else it + name }
    }

    fun clearSelection() {
        _selected.value = emptySet()
    }

    private fun selectedRecordings() = _recordings.value.filter { it.name in _selected.value }

    fun shareSelected(onReady: (File) -> Unit) {
        val chosen = selectedRecordings()
        if (chosen.isEmpty()) return
        viewModelScope.launch {
            try {
                onReady(repo.createZip(chosen))
            } catch (e: Exception) {
                _message.value = "Export failed: ${e.message}"
            }
        }
    }

    fun saveSelectedToDownloads() {
        val chosen = selectedRecordings()
        if (chosen.isEmpty()) return
        viewModelScope.launch {
            _message.value = try {
                val zip = repo.createZip(chosen)
                "Saved to " + repo.saveToDownloads(zip, zip.name, "application/zip")
            } catch (e: Exception) {
                "Save failed: ${e.message}"
            }
        }
    }

    fun deleteSelected() {
        val chosen = selectedRecordings()
        if (chosen.isEmpty()) return
        viewModelScope.launch {
            _selected.value = emptySet()
            deleteRecordings(chosen)
        }
    }

    fun delete(recording: RecordingSession, onDone: () -> Unit) {
        viewModelScope.launch {
            deleteRecordings(listOf(recording))
            onDone()
        }
    }
}

class RecordingDetailViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = RecordingRepository(app)

    val settings: StateFlow<AppSettings> =
        SettingsRepository(app).settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    private val _table = MutableStateFlow(TelemetryTable.EMPTY)
    val table: StateFlow<TelemetryTable> = _table.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private var loadedFor: String? = null

    fun load(recording: RecordingSession) {
        if (loadedFor == recording.name) return
        loadedFor = recording.name
        viewModelScope.launch { _table.value = repo.loadTelemetry(recording.csvFile) }
    }

    fun consumeMessage() {
        _message.value = null
    }

    /** Resolves the file for [kind], zipping the recording first if needed, and hands it to [onReady]. */
    fun prepare(recording: RecordingSession, kind: ExportKind, onReady: (File) -> Unit) {
        viewModelScope.launch {
            try {
                val file = when (kind) {
                    ExportKind.VIDEO -> recording.videoFile
                    ExportKind.CSV -> recording.csvFile
                    ExportKind.ZIP -> repo.createZip(listOf(recording))
                }
                if (!file.exists()) {
                    _message.value = "${kind.fileSuffix} does not exist for this recording"
                    return@launch
                }
                onReady(file)
            } catch (e: Exception) {
                _message.value = "Export failed: ${e.message}"
            }
        }
    }

    fun saveToDownloads(recording: RecordingSession, kind: ExportKind) {
        prepare(recording, kind) { file ->
            viewModelScope.launch {
                try {
                    val name = if (kind == ExportKind.ZIP) "${recording.name}.zip" else "${recording.name}_${kind.fileSuffix}"
                    _message.value = "Saved to " + repo.saveToDownloads(file, name, kind.mime)
                } catch (e: Exception) {
                    _message.value = "Save failed: ${e.message}"
                }
            }
        }
    }
}
