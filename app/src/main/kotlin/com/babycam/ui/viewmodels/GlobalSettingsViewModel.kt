/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.viewmodels

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.babycam.coordinator.AlertCoordinator
import com.babycam.core.alerts.WakeAlertAction
import com.babycam.core.data.backup.BackupPreview
import com.babycam.core.data.backup.ConfigBackupManager
import com.babycam.core.data.backup.ImportMode
import com.babycam.core.data.backup.ImportResult
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraRepository
import com.babycam.core.model.UserPreferences
import com.babycam.core.model.UserPreferencesRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class GlobalSettingsUiState(
    val preferences: UserPreferences = UserPreferences(),
    val cameras: List<CameraConfig> = emptyList(),
    val screenTimeoutLabel: String = "System default",
    val includeEncryptedPasswords: Boolean = false,
    val exportPassphrase: String = "",
    val showExportPassphraseDialog: Boolean = false,
    val advancedExpanded: Boolean = false,
    val pendingImportBytes: ByteArray? = null,
    val needsImportPassphrase: Boolean = false,
    val importPassphrase: String = "",
    val importPassphraseError: String? = null,
    val importPreview: BackupPreview? = null,
    val lastImportResult: ImportResult? = null,
    val statusMessage: String? = null,
    val isBusy: Boolean = false
)

class GlobalSettingsViewModel(
    private val userPreferencesRepository: UserPreferencesRepository,
    private val cameraRepository: CameraRepository,
    private val configBackupManager: ConfigBackupManager,
    private val alertCoordinator: AlertCoordinator,
    private val systemInspector: SetupSystemInspector,
    private val onMonitoringToggled: (Boolean) -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {

    private val _local = MutableStateFlow(LocalFormState())
    private val _screenTimeoutLabel = MutableStateFlow("System default")

    init {
        refreshTimeoutLabel()
    }

    val uiState: StateFlow<GlobalSettingsUiState> = combine(
        userPreferencesRepository.preferences,
        cameraRepository.cameras,
        _screenTimeoutLabel,
        _local
    ) { prefs, cameras, timeoutLabel, local ->
        GlobalSettingsUiState(
            preferences = prefs,
            cameras = cameras.sortedWith(compareBy<CameraConfig> { it.sortOrder }.thenBy { it.id }),
            screenTimeoutLabel = timeoutLabel,
            includeEncryptedPasswords = local.includeEncryptedPasswords,
            exportPassphrase = local.exportPassphrase,
            showExportPassphraseDialog = local.showExportPassphraseDialog,
            advancedExpanded = local.advancedExpanded,
            pendingImportBytes = local.pendingImportBytes,
            needsImportPassphrase = local.needsImportPassphrase,
            importPassphrase = local.importPassphrase,
            importPassphraseError = local.importPassphraseError,
            importPreview = local.importPreview,
            lastImportResult = local.lastImportResult,
            statusMessage = local.statusMessage,
            isBusy = local.isBusy
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = GlobalSettingsUiState()
    )

    fun refreshTimeoutLabel() {
        viewModelScope.launch(ioDispatcher) {
            val formatted = SetupChecklistViewModel.formatTimeoutMillis(
                systemInspector.screenOffTimeoutMillis()
            )
            _screenTimeoutLabel.value = formatted
        }
    }

    fun onExternalSettingsLaunch() {
        alertCoordinator.dispatch(WakeAlertAction.BeginExternalSettingsReturnTtl)
    }

    fun setMonitoringEnabled(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.update { it.copy(monitoringEnabled = enabled) }
            onMonitoringToggled(enabled)
        }
    }

    fun setDefaultSplitAudioCamera(cameraId: String?) {
        viewModelScope.launch {
            userPreferencesRepository.update { it.copy(defaultSplitAutoAudioCameraId = cameraId) }
        }
    }

    fun setTriggerDebounceSeconds(seconds: Int) {
        val clamped = seconds.coerceIn(1, 60)
        viewModelScope.launch {
            userPreferencesRepository.update { it.copy(triggerDebounceSeconds = clamped) }
        }
    }

    fun setTapoPackageName(packageName: String) {
        val trimmed = packageName.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            userPreferencesRepository.update { it.copy(tapoPackageName = trimmed) }
        }
    }

    fun setHoldCpuWakeLock(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.update { it.copy(holdCpuWakeLockWhileMonitoring = enabled) }
        }
    }

    fun setLogIgnoredTapoSummaries(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.update { it.copy(logIgnoredTapoSummaries = enabled) }
        }
    }

    fun setIncludeEncryptedPasswords(include: Boolean) {
        _local.update { it.copy(includeEncryptedPasswords = include) }
    }

    fun toggleAdvancedExpanded() {
        _local.update { it.copy(advancedExpanded = !it.advancedExpanded) }
    }

    fun requestExportPassphraseDialog(show: Boolean) {
        _local.update { it.copy(showExportPassphraseDialog = show) }
    }

    fun updateExportPassphrase(value: String) {
        _local.update { it.copy(exportPassphrase = value) }
    }

    fun exportToUri(contentResolver: ContentResolver, uri: Uri) {
        exportToWriter { jsonContent ->
            withContext(ioDispatcher) {
                runCatching {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(jsonContent.toByteArray(Charsets.UTF_8))
                    } ?: error("Unable to open backup file for writing")
                }
            }
        }
    }

    fun exportToWriter(writer: suspend (String) -> Result<Unit>) {
        val state = _local.value
        if (state.includeEncryptedPasswords && state.exportPassphrase.isEmpty()) {
            _local.update { it.copy(showExportPassphraseDialog = true) }
            return
        }
        viewModelScope.launch {
            _local.update { it.copy(isBusy = true, showExportPassphraseDialog = false) }
            val exportRes = configBackupManager.exportJson(
                includeEncryptedPasswords = state.includeEncryptedPasswords,
                passphrase = state.exportPassphrase.takeIf { state.includeEncryptedPasswords }
            )
            val message = exportRes.fold(
                onSuccess = { jsonText ->
                    withContext(ioDispatcher) { writer(jsonText) }.fold(
                        onSuccess = {
                            if (state.includeEncryptedPasswords) {
                                "Encrypted backup exported"
                            } else {
                                "Backup exported (passwords redacted)"
                            }
                        },
                        onFailure = { err -> err.message ?: "Failed to write backup file" }
                    )
                },
                onFailure = { err -> err.message ?: "Export failed" }
            )
            _local.update {
                it.copy(
                    isBusy = false,
                    exportPassphrase = "",
                    statusMessage = message
                )
            }
        }
    }

    fun importFromUri(contentResolver: ContentResolver, uri: Uri) {
        viewModelScope.launch {
            _local.update { it.copy(isBusy = true) }
            val readResult = withContext(ioDispatcher) {
                runCatching {
                    val maxRead = ConfigBackupManager.MAX_IMPORT_BYTES + 1
                    contentResolver.openInputStream(uri)?.use { input ->
                        val buffer = ByteArray(maxRead)
                        var total = 0
                        while (total < maxRead) {
                            val read = input.read(buffer, total, maxRead - total)
                            if (read == -1) break
                            total += read
                        }
                        buffer.copyOf(total)
                    } ?: error("Unable to read selected backup file")
                }
            }
            readResult.fold(
                onSuccess = { bytes -> beginImportFromBytes(bytes) },
                onFailure = { err ->
                    _local.update {
                        it.copy(
                            isBusy = false,
                            statusMessage = err.message ?: "Unable to read selected backup file"
                        )
                    }
                }
            )
        }
    }

    fun beginImportFromBytes(rawBytes: ByteArray) {
        viewModelScope.launch {
            _local.update {
                it.copy(
                    isBusy = true,
                    pendingImportBytes = rawBytes,
                    importPassphrase = "",
                    importPassphraseError = null,
                    needsImportPassphrase = false,
                    importPreview = null
                )
            }
            val res = configBackupManager.parseAndValidateImport(rawBytes, passphrase = null)
            res.fold(
                onSuccess = { preview ->
                    _local.update {
                        it.copy(isBusy = false, importPreview = preview, needsImportPassphrase = false)
                    }
                },
                onFailure = { err ->
                    val msg = err.message.orEmpty()
                    if (msg.contains("Passphrase is required", ignoreCase = true)) {
                        _local.update {
                            it.copy(
                                isBusy = false,
                                needsImportPassphrase = true,
                                importPassphraseError = null
                            )
                        }
                    } else {
                        _local.update {
                            it.copy(
                                isBusy = false,
                                pendingImportBytes = null,
                                statusMessage = "Import rejected: $msg"
                            )
                        }
                    }
                }
            )
        }
    }

    fun updateImportPassphrase(value: String) {
        _local.update { it.copy(importPassphrase = value, importPassphraseError = null) }
    }

    fun submitImportPassphrase() {
        val local = _local.value
        val bytes = local.pendingImportBytes ?: return
        if (local.importPassphrase.isEmpty()) {
            _local.update { it.copy(importPassphraseError = "Enter backup passphrase") }
            return
        }
        viewModelScope.launch {
            _local.update { it.copy(isBusy = true, importPassphraseError = null) }
            val res = configBackupManager.parseAndValidateImport(bytes, local.importPassphrase)
            res.fold(
                onSuccess = { preview ->
                    _local.update {
                        it.copy(
                            isBusy = false,
                            needsImportPassphrase = false,
                            importPreview = preview
                        )
                    }
                },
                onFailure = { err ->
                    _local.update {
                        it.copy(
                            isBusy = false,
                            importPassphraseError = err.message ?: "Wrong passphrase or corrupted backup"
                        )
                    }
                }
            )
        }
    }

    fun applyImport(mode: ImportMode) {
        val preview = _local.value.importPreview ?: return
        viewModelScope.launch {
            _local.update { it.copy(isBusy = true) }
            val res = configBackupManager.applyImport(preview, mode)
            res.fold(
                onSuccess = { result ->
                    val reentryNote = if (result.camerasRequiringPasswordReentry.isNotEmpty()) {
                        " · ${result.camerasRequiringPasswordReentry.size} camera(s) need password entry"
                    } else {
                        ""
                    }
                    _local.update {
                        it.copy(
                            isBusy = false,
                            pendingImportBytes = null,
                            importPreview = null,
                            importPassphrase = "",
                            lastImportResult = result,
                            statusMessage = "Imported ${result.importedCamerasCount} camera(s), ${result.importedSchedulesCount} schedule(s)$reentryNote"
                        )
                    }
                },
                onFailure = { err ->
                    _local.update {
                        it.copy(
                            isBusy = false,
                            statusMessage = err.message ?: "Import failed"
                        )
                    }
                }
            )
        }
    }

    fun dismissImportDialogs() {
        _local.update {
            it.copy(
                pendingImportBytes = null,
                needsImportPassphrase = false,
                importPassphrase = "",
                importPassphraseError = null,
                importPreview = null
            )
        }
    }

    fun clearStatusMessage() {
        _local.update { it.copy(statusMessage = null) }
    }

    private data class LocalFormState(
        val includeEncryptedPasswords: Boolean = false,
        val exportPassphrase: String = "",
        val showExportPassphraseDialog: Boolean = false,
        val advancedExpanded: Boolean = false,
        val pendingImportBytes: ByteArray? = null,
        val needsImportPassphrase: Boolean = false,
        val importPassphrase: String = "",
        val importPassphraseError: String? = null,
        val importPreview: BackupPreview? = null,
        val lastImportResult: ImportResult? = null,
        val statusMessage: String? = null,
        val isBusy: Boolean = false
    )

    class Factory(
        private val userPreferencesRepository: UserPreferencesRepository,
        private val cameraRepository: CameraRepository,
        private val configBackupManager: ConfigBackupManager,
        private val alertCoordinator: AlertCoordinator,
        private val systemInspector: SetupSystemInspector,
        private val onMonitoringToggled: (Boolean) -> Unit = {},
        private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            GlobalSettingsViewModel(
                userPreferencesRepository = userPreferencesRepository,
                cameraRepository = cameraRepository,
                configBackupManager = configBackupManager,
                alertCoordinator = alertCoordinator,
                systemInspector = systemInspector,
                onMonitoringToggled = onMonitoringToggled,
                ioDispatcher = ioDispatcher
            ) as T
    }
}
