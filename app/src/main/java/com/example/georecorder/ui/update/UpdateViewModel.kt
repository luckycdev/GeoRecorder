package com.example.georecorder.ui.update

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.georecorder.BuildConfig
import com.example.georecorder.data.SettingsRepository
import com.example.georecorder.data.UpdateChecker
import com.example.georecorder.data.UpdateInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class UpdateUiState(
    val checking: Boolean = false,
    val available: UpdateInfo? = null,
    val promptVisible: Boolean = false,
    /** null = not downloading, otherwise 0..1. */
    val downloadProgress: Float? = null,
    val status: String? = null
)

class UpdateViewModel(app: Application) : AndroidViewModel(app) {

    private val checker = UpdateChecker(app)
    private val settingsRepo = SettingsRepository(app)

    private val _ui = MutableStateFlow(UpdateUiState())
    val ui: StateFlow<UpdateUiState> = _ui.asStateFlow()

    /** Set when an APK is downloaded and ready to hand to the system installer. */
    private val _installFile = MutableStateFlow<File?>(null)
    val installFile: StateFlow<File?> = _installFile.asStateFlow()

    /** "Not now" mutes the popup for that release until the app is restarted or you check manually. */
    private var dismissedTag: String? = null
    private var downloadJob: Job? = null

    init {
        // Runs a check at startup and then roughly hourly, only while automatic checking is on.
        viewModelScope.launch {
            settingsRepo.settings.map { it.autoUpdateCheck }.distinctUntilChanged().collectLatest { enabled ->
                if (enabled) {
                    while (true) {
                        runCheck(manual = false)
                        delay(CHECK_INTERVAL_MS)
                    }
                }
            }
        }
    }

    fun checkNow() {
        viewModelScope.launch { runCheck(manual = true) }
    }

    private suspend fun runCheck(manual: Boolean) {
        val state = _ui.value
        if (state.checking || state.downloadProgress != null) return
        _ui.update { it.copy(checking = true, status = if (manual) "Checking…" else it.status) }
        try {
            val info = checker.check()
            if (manual) dismissedTag = null
            if (info == null) {
                _ui.update {
                    it.copy(
                        available = null,
                        promptVisible = false,
                        status = if (manual) "You're on the latest version (v${BuildConfig.VERSION_NAME})." else it.status
                    )
                }
            } else {
                _ui.update {
                    it.copy(
                        available = info,
                        promptVisible = info.tag != dismissedTag,
                        status = "Update available: ${info.tag}"
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never a popup: the failure only shows as text under "Check for updates" in Settings.
            _ui.update { it.copy(status = "Last check failed: ${e.message ?: "network error"}") }
        } finally {
            _ui.update { it.copy(checking = false) }
        }
    }

    fun notNow() {
        downloadJob?.cancel()
        downloadJob = null
        dismissedTag = _ui.value.available?.tag
        _ui.update { it.copy(promptVisible = false, downloadProgress = null) }
    }

    fun startDownload() {
        val info = _ui.value.available ?: return
        if (downloadJob?.isActive == true) return
        downloadJob = viewModelScope.launch {
            _ui.update { it.copy(downloadProgress = 0f) }
            try {
                val file = checker.download(info) { p -> _ui.update { it.copy(downloadProgress = p) } }
                _ui.update { it.copy(downloadProgress = null, promptVisible = false) }
                _installFile.value = file
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update {
                    it.copy(downloadProgress = null, status = "Update download failed: ${e.message ?: "network error"}")
                }
            }
        }
    }

    fun consumeInstallFile() {
        _installFile.value = null
    }

    private companion object {
        const val CHECK_INTERVAL_MS = 60 * 60 * 1000L
    }
}
