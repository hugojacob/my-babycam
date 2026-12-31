/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.CameraRepository
import com.babycam.core.model.CredentialReadResult
import com.babycam.core.model.CredentialVault
import com.babycam.core.model.security.LanPolicy
import com.babycam.core.model.security.LocalSubnetValidator
import com.babycam.core.model.security.LogSanitizer
import com.babycam.core.onvif.DiscoveredCamera
import com.babycam.core.onvif.OnvifDiscoveryClient
import com.babycam.core.onvif.OnvifMediaPtzClient
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AddEditCameraUiState(
    val cameraId: String? = null,
    val isLoaded: Boolean = false,
    val enabled: Boolean = true,
    val displayName: String = "",
    val host: String = "",
    val onvifPortText: String = "2020",
    val username: String = "",
    val password: String = "",
    val hasExistingStoredPassword: Boolean = false,
    val requiresPasswordReentry: Boolean = false,
    val tapoCameraName: String = "",
    val tapoAliasesText: String = "",
    val mainStreamUri: String = "",
    val subStreamUri: String = "",
    val mainProfileToken: String? = null,
    val subProfileToken: String? = null,
    val ptzSupported: Boolean = false,
    val ptzProfileToken: String? = null,
    val ptzTimeoutSupported: Boolean = true,
    val ptzPanMin: Float = -1f,
    val ptzPanMax: Float = 1f,
    val ptzTiltMin: Float = -1f,
    val ptzTiltMax: Float = 1f,
    val onvifMotionSupported: Boolean = false,
    val clockOffsetMs: Long = 0L,
    val cryKeywordsText: String = CameraConfig.DEFAULT_TAPO_CRY_KEYWORDS.joinToString(", "),
    val negativeKeywordsText: String = CameraConfig.DEFAULT_TAPO_NEGATIVE_KEYWORDS.joinToString(", "),
    val sortOrder: Int = 0,
    val advancedExpanded: Boolean = false,
    val isScanning: Boolean = false,
    val discoveredCameras: List<DiscoveredCamera> = emptyList(),
    val scanMessage: String? = null,
    val isTestingOnvif: Boolean = false,
    val probeStatusMessage: String? = null,
    val probeIsError: Boolean = false,
    val validationError: String? = null,
    val isSaving: Boolean = false,
    val savedSuccessfully: Boolean = false
)

class AddEditCameraViewModel(
    private val editCameraId: String?,
    private val cameraRepository: CameraRepository,
    private val credentialVault: CredentialVault,
    private val onvifDiscoveryClient: OnvifDiscoveryClient,
    private val onvifMediaPtzClient: OnvifMediaPtzClient,
    private val lanPolicy: LanPolicy = LanPolicy()
) : ViewModel() {

    private val _uiState = MutableStateFlow(AddEditCameraUiState(cameraId = editCameraId))
    val uiState: StateFlow<AddEditCameraUiState> = _uiState.asStateFlow()

    init {
        if (editCameraId != null) {
            loadCamera(editCameraId)
        } else {
            _uiState.update { it.copy(isLoaded = true) }
        }
    }

    private fun loadCamera(cameraId: String) {
        viewModelScope.launch {
            val existing = cameraRepository.getById(cameraId)
            if (existing == null) {
                _uiState.update { it.copy(isLoaded = true) }
                return@launch
            }
            val credResult = credentialVault.readPassword(cameraId)
            val hasStored = credResult is CredentialReadResult.Found
            _uiState.update {
                it.copy(
                    cameraId = existing.id,
                    isLoaded = true,
                    enabled = existing.enabled,
                    displayName = existing.displayName,
                    host = existing.host,
                    onvifPortText = existing.onvifPort.toString(),
                    username = existing.username,
                    password = "",
                    hasExistingStoredPassword = hasStored,
                    requiresPasswordReentry = existing.requiresPasswordReentry || credResult is CredentialReadResult.Corrupted,
                    tapoCameraName = existing.tapoCameraName,
                    tapoAliasesText = existing.tapoAliases.joinToString(", "),
                    mainStreamUri = existing.mainStreamUri,
                    subStreamUri = existing.subStreamUri,
                    mainProfileToken = existing.mainProfileToken,
                    subProfileToken = existing.subProfileToken,
                    ptzSupported = existing.ptzSupported,
                    ptzProfileToken = existing.ptzProfileToken,
                    ptzTimeoutSupported = existing.ptzTimeoutSupported,
                    ptzPanMin = existing.ptzPanMin,
                    ptzPanMax = existing.ptzPanMax,
                    ptzTiltMin = existing.ptzTiltMin,
                    ptzTiltMax = existing.ptzTiltMax,
                    onvifMotionSupported = existing.onvifMotionSupported,
                    clockOffsetMs = existing.clockOffsetMs,
                    cryKeywordsText = existing.tapoKeywords.joinToString(", "),
                    negativeKeywordsText = existing.tapoNegativeKeywords.joinToString(", "),
                    sortOrder = existing.sortOrder
                )
            }
        }
    }

    fun updateDisplayName(value: String) = _uiState.update { it.copy(displayName = value, validationError = null) }
    fun updateHost(value: String) = _uiState.update { it.copy(host = value.trim(), validationError = null) }
    fun updatePort(value: String) = _uiState.update { it.copy(onvifPortText = value.filter { ch -> ch.isDigit() }, validationError = null) }
    fun selectPortPreset(port: Int) = _uiState.update { it.copy(onvifPortText = port.toString(), validationError = null) }
    fun updateUsername(value: String) = _uiState.update { it.copy(username = value, validationError = null) }
    fun updatePassword(value: String) = _uiState.update { it.copy(password = value, validationError = null) }
    fun updateTapoCameraName(value: String) = _uiState.update { it.copy(tapoCameraName = value, validationError = null) }
    fun updateTapoAliases(value: String) = _uiState.update { it.copy(tapoAliasesText = value, validationError = null) }
    fun updateMainStreamUri(value: String) = _uiState.update { it.copy(mainStreamUri = value.trim(), validationError = null) }
    fun updateSubStreamUri(value: String) = _uiState.update { it.copy(subStreamUri = value.trim(), validationError = null) }
    fun updateCryKeywords(value: String) = _uiState.update { it.copy(cryKeywordsText = value, validationError = null) }
    fun updateNegativeKeywords(value: String) = _uiState.update { it.copy(negativeKeywordsText = value, validationError = null) }
    fun toggleAdvancedExpanded() = _uiState.update { it.copy(advancedExpanded = !it.advancedExpanded) }

    fun scanLan() {
        if (_uiState.value.isScanning) return
        viewModelScope.launch {
            _uiState.update { it.copy(isScanning = true, scanMessage = "Scanning local Wi-Fi for ONVIF cameras...") }
            try {
                val results = onvifDiscoveryClient.discover()
                _uiState.update {
                    it.copy(
                        isScanning = false,
                        discoveredCameras = results,
                        scanMessage = if (results.isEmpty()) {
                            "No ONVIF cameras responded on Wi-Fi. Enter IP manually below."
                        } else {
                            "Found ${results.size} camera(s) on local Wi-Fi"
                        }
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isScanning = false,
                        scanMessage = LogSanitizer.redact(t.message ?: "Scan failed")
                    )
                }
            }
        }
    }

    fun applyDiscoveredCamera(discovered: DiscoveredCamera) {
        val suggestedName = discovered.nameHint?.takeIf { it.isNotBlank() }
        _uiState.update { current ->
            current.copy(
                host = discovered.host,
                onvifPortText = discovered.onvifPort.toString(),
                displayName = current.displayName.ifBlank { suggestedName ?: "Camera ${discovered.host.substringAfterLast('.')}" },
                tapoCameraName = current.tapoCameraName.ifBlank { suggestedName ?: "" },
                validationError = null
            )
        }
    }

    fun testOnvifAndFetchProfiles() {
        val state = _uiState.value
        val host = state.host.trim()
        if (!LocalSubnetValidator.isAllowedLanHost(host, lanPolicy)) {
            _uiState.update {
                it.copy(
                    probeStatusMessage = "Enter a valid local Wi-Fi IPv4 address (e.g., 192.168.1.50)",
                    probeIsError = true
                )
            }
            return
        }
        val port = state.onvifPortText.toIntOrNull()
        if (port == null || port !in 1..65535) {
            _uiState.update {
                it.copy(probeStatusMessage = "Port must be between 1 and 65535", probeIsError = true)
            }
            return
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(isTestingOnvif = true, probeStatusMessage = "Connecting to $host:$port...", probeIsError = false)
            }
            val effectivePassword = if (state.password.isNotEmpty()) {
                state.password
            } else if (state.cameraId != null) {
                when (val cred = credentialVault.readPassword(state.cameraId)) {
                    is CredentialReadResult.Found -> cred.plainPassword
                    else -> ""
                }
            } else {
                ""
            }

            val result = onvifMediaPtzClient.probeCamera(
                host = host,
                port = port,
                username = state.username.trim(),
                password = effectivePassword
            )
            result.fold(
                onSuccess = { probe ->
                    val summaryParts = buildList {
                        add(if (probe.mainStreamUri != null) "HD stream detected" else "No HD stream")
                        add(if (probe.subStreamUri != null) "SD stream detected" else "No SD stream")
                        add(if (probe.ptzSupported) "Pan/Tilt supported" else "View-only")
                        add(if (probe.onvifMotionSupported) "ONVIF Motion ready" else "Tapo Cry only")
                    }
                    _uiState.update { current ->
                        current.copy(
                            isTestingOnvif = false,
                            mainStreamUri = probe.mainStreamUri ?: current.mainStreamUri,
                            subStreamUri = probe.subStreamUri ?: current.subStreamUri,
                            mainProfileToken = probe.mainProfileToken ?: current.mainProfileToken,
                            subProfileToken = probe.subProfileToken ?: current.subProfileToken,
                            ptzSupported = probe.ptzSupported,
                            ptzProfileToken = probe.ptzProfileToken,
                            ptzTimeoutSupported = probe.ptzTimeoutSupported,
                            ptzPanMin = probe.ptzPanMin,
                            ptzPanMax = probe.ptzPanMax,
                            ptzTiltMin = probe.ptzTiltMin,
                            ptzTiltMax = probe.ptzTiltMax,
                            onvifMotionSupported = probe.onvifMotionSupported,
                            clockOffsetMs = probe.clockOffsetMs,
                            probeStatusMessage = summaryParts.joinToString(" · "),
                            probeIsError = false,
                            validationError = null
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isTestingOnvif = false,
                            probeStatusMessage = LogSanitizer.redact(err.message ?: "ONVIF test failed"),
                            probeIsError = true
                        )
                    }
                }
            )
        }
    }

    fun save() {
        val state = _uiState.value
        val displayName = state.displayName.trim()
        val host = state.host.trim()
        val port = state.onvifPortText.toIntOrNull()
        val username = state.username.trim()
        val tapoName = state.tapoCameraName.trim().ifBlank { displayName }

        if (displayName.isBlank()) {
            _uiState.update { it.copy(validationError = "Room name is required") }
            return
        }
        if (!LocalSubnetValidator.isAllowedLanHost(host, lanPolicy)) {
            _uiState.update {
                it.copy(validationError = "Camera IP must be a local Wi-Fi IPv4 address (RFC 1918, no DNS names)")
            }
            return
        }
        if (port == null || port !in 1..65535) {
            _uiState.update { it.copy(validationError = "ONVIF port must be between 1 and 65535") }
            return
        }
        if (state.requiresPasswordReentry && state.password.isEmpty()) {
            _uiState.update { it.copy(validationError = "Re-enter the camera password to unlock credentials") }
            return
        }

        val mainUri = state.mainStreamUri.trim()
        val subUri = state.subStreamUri.trim()
        if (mainUri.isBlank() || subUri.isBlank()) {
            _uiState.update {
                it.copy(validationError = "Tap \"Test ONVIF & Fetch Profiles\" or enter both Main & Sub RTSP URLs in Advanced")
            }
            return
        }
        val mainCheck = LocalSubnetValidator.validateLanRtspUri(mainUri, lanPolicy)
        if (mainCheck.isFailure) {
            _uiState.update {
                it.copy(validationError = "Main RTSP URL invalid: ${mainCheck.exceptionOrNull()?.message}")
            }
            return
        }
        val subCheck = LocalSubnetValidator.validateLanRtspUri(subUri, lanPolicy)
        if (subCheck.isFailure) {
            _uiState.update {
                it.copy(validationError = "Sub RTSP URL invalid: ${subCheck.exceptionOrNull()?.message}")
            }
            return
        }

        val aliases = parseCommaList(state.tapoAliasesText)
        val cryKeywords = parseCommaList(state.cryKeywordsText)
            .ifEmpty { CameraConfig.DEFAULT_TAPO_CRY_KEYWORDS }
        val negativeKeywords = parseCommaList(state.negativeKeywordsText)

        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true, validationError = null) }
            val existingAll = cameraRepository.getAll()
            val id = state.cameraId ?: "cam_${UUID.randomUUID().toString().take(8)}"
            val nextSortOrder = if (state.cameraId != null) {
                state.sortOrder
            } else {
                (existingAll.maxOfOrNull { it.sortOrder } ?: -1) + 1
            }

            val passwordToSave = state.password.takeIf { it.isNotEmpty() }
            val hasStoredAfterSave = passwordToSave != null || state.hasExistingStoredPassword

            val config = CameraConfig(
                id = id,
                displayName = displayName,
                enabled = state.enabled,
                host = host,
                onvifPort = port,
                username = username,
                hasStoredPassword = hasStoredAfterSave,
                requiresPasswordReentry = false,
                clockOffsetMs = state.clockOffsetMs,
                mainStreamUri = mainCheck.getOrThrow(),
                subStreamUri = subCheck.getOrThrow(),
                mainProfileToken = state.mainProfileToken,
                subProfileToken = state.subProfileToken,
                ptzSupported = state.ptzSupported,
                ptzProfileToken = state.ptzProfileToken,
                ptzTimeoutSupported = state.ptzTimeoutSupported,
                ptzPanMin = state.ptzPanMin,
                ptzPanMax = state.ptzPanMax,
                ptzTiltMin = state.ptzTiltMin,
                ptzTiltMax = state.ptzTiltMax,
                onvifMotionSupported = state.onvifMotionSupported,
                tapoCameraName = tapoName,
                tapoAliases = aliases,
                tapoKeywords = cryKeywords,
                tapoNegativeKeywords = negativeKeywords,
                sortOrder = nextSortOrder
            )

            runCatching {
                cameraRepository.upsert(config, plainPassword = passwordToSave)
            }.fold(
                onSuccess = {
                    _uiState.update { it.copy(isSaving = false, savedSuccessfully = true) }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isSaving = false,
                            validationError = LogSanitizer.redact(err.message ?: "Failed to save camera")
                        )
                    }
                }
            )
        }
    }

    private fun parseCommaList(raw: String): List<String> =
        raw.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    class Factory(
        private val editCameraId: String?,
        private val cameraRepository: CameraRepository,
        private val credentialVault: CredentialVault,
        private val onvifDiscoveryClient: OnvifDiscoveryClient,
        private val onvifMediaPtzClient: OnvifMediaPtzClient,
        private val lanPolicy: LanPolicy = LanPolicy()
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            AddEditCameraViewModel(
                editCameraId = editCameraId,
                cameraRepository = cameraRepository,
                credentialVault = credentialVault,
                onvifDiscoveryClient = onvifDiscoveryClient,
                onvifMediaPtzClient = onvifMediaPtzClient,
                lanPolicy = lanPolicy
            ) as T
    }
}
