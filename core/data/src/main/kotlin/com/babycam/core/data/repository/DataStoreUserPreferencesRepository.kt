/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.babycam.core.model.FullscreenGridConfig
import com.babycam.core.model.GridLayoutPreset
import com.babycam.core.model.GridSlotConfig
import com.babycam.core.model.TileScaleMode
import com.babycam.core.model.UserPreferences
import com.babycam.core.model.UserPreferencesRepository
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

class DataStoreUserPreferencesRepository(
    private val dataStore: DataStore<Preferences>
) : UserPreferencesRepository {

    override val preferences: Flow<UserPreferences> = dataStore.data
        .catch { cause ->
            if (cause is IOException) {
                emit(emptyPreferences())
            } else {
                throw cause
            }
        }
        .map(::mapPreferences)

    override suspend fun current(): UserPreferences = preferences.first()

    override suspend fun update(transform: (UserPreferences) -> UserPreferences) {
        dataStore.edit { mutablePrefs ->
            val current = mapPreferences(mutablePrefs)
            val updated = transform(current)
            mutablePrefs[KEY_MONITORING_ENABLED] = updated.monitoringEnabled
            mutablePrefs[KEY_TAPO_PACKAGE_NAME] = updated.tapoPackageName.ifBlank {
                UserPreferences().tapoPackageName
            }
            mutablePrefs[KEY_TRIGGER_DEBOUNCE_SECONDS] =
                updated.triggerDebounceSeconds.coerceIn(MIN_DEBOUNCE_SECONDS, MAX_DEBOUNCE_SECONDS)
            mutablePrefs[KEY_HOLD_CPU_WAKE_LOCK] = updated.holdCpuWakeLockWhileMonitoring
            val defaultAudioCamId = updated.defaultSplitAutoAudioCameraId
            if (defaultAudioCamId == null) {
                mutablePrefs.remove(KEY_DEFAULT_SPLIT_AUTO_AUDIO_CAMERA_ID)
            } else {
                mutablePrefs[KEY_DEFAULT_SPLIT_AUTO_AUDIO_CAMERA_ID] = defaultAudioCamId
            }
            mutablePrefs[KEY_ALERT_LOG_MAX_ENTRIES] = updated.alertLogMaxEntries.coerceAtLeast(1)
            mutablePrefs[KEY_ALERT_LOG_RETENTION_DAYS] = updated.alertLogRetentionDays.coerceAtLeast(0)
            mutablePrefs[KEY_LOG_IGNORED_TAPO_SUMMARIES] = updated.logIgnoredTapoSummaries

            val grid = updated.fullscreenGridConfig
            mutablePrefs[KEY_FULLSCREEN_GRID_PRESET] = grid.preset.name
            mutablePrefs[KEY_FULLSCREEN_GRID_SLOTS] = encodeGridSlots(grid.slots)
            mutablePrefs[KEY_FULLSCREEN_GRID_SCALE_MODE] = grid.tileScaleMode.name
            mutablePrefs[KEY_FULLSCREEN_GRID_PREFER_IMMERSIVE] = grid.preferImmersiveOnSplit
        }
    }

    private fun mapPreferences(prefs: Preferences): UserPreferences {
        val defaults = UserPreferences()
        val preset = prefs[KEY_FULLSCREEN_GRID_PRESET]?.let { raw ->
            runCatching { GridLayoutPreset.valueOf(raw) }.getOrNull()
        } ?: defaults.fullscreenGridConfig.preset
        val scaleMode = prefs[KEY_FULLSCREEN_GRID_SCALE_MODE]?.let { raw ->
            runCatching { TileScaleMode.valueOf(raw) }.getOrNull()
        } ?: defaults.fullscreenGridConfig.tileScaleMode
        val slots = decodeGridSlots(prefs[KEY_FULLSCREEN_GRID_SLOTS])
        val preferImmersive = prefs[KEY_FULLSCREEN_GRID_PREFER_IMMERSIVE]
            ?: defaults.fullscreenGridConfig.preferImmersiveOnSplit

        return UserPreferences(
            monitoringEnabled = prefs[KEY_MONITORING_ENABLED] ?: defaults.monitoringEnabled,
            tapoPackageName = prefs[KEY_TAPO_PACKAGE_NAME] ?: defaults.tapoPackageName,
            triggerDebounceSeconds = (prefs[KEY_TRIGGER_DEBOUNCE_SECONDS] ?: defaults.triggerDebounceSeconds)
                .coerceIn(MIN_DEBOUNCE_SECONDS, MAX_DEBOUNCE_SECONDS),
            holdCpuWakeLockWhileMonitoring = prefs[KEY_HOLD_CPU_WAKE_LOCK]
                ?: defaults.holdCpuWakeLockWhileMonitoring,
            defaultSplitAutoAudioCameraId = prefs[KEY_DEFAULT_SPLIT_AUTO_AUDIO_CAMERA_ID]
                ?: defaults.defaultSplitAutoAudioCameraId,
            alertLogMaxEntries = (prefs[KEY_ALERT_LOG_MAX_ENTRIES] ?: defaults.alertLogMaxEntries)
                .coerceAtLeast(1),
            alertLogRetentionDays = (prefs[KEY_ALERT_LOG_RETENTION_DAYS] ?: defaults.alertLogRetentionDays)
                .coerceAtLeast(0),
            logIgnoredTapoSummaries = prefs[KEY_LOG_IGNORED_TAPO_SUMMARIES]
                ?: defaults.logIgnoredTapoSummaries,
            fullscreenGridConfig = FullscreenGridConfig(
                preset = preset,
                slots = slots,
                tileScaleMode = scaleMode,
                preferImmersiveOnSplit = preferImmersive
            )
        )
    }

    private fun encodeGridSlots(slots: List<GridSlotConfig>): String {
        if (slots.isEmpty()) return ""
        val array = arrayOfNulls<String>(FullscreenGridConfig.MAX_SLOTS)
        for (slot in slots) {
            if (slot.slotIndex in 0 until FullscreenGridConfig.MAX_SLOTS) {
                array[slot.slotIndex] = slot.cameraId?.takeIf { it.isNotBlank() }?.replace(",", "")
            }
        }
        return if (array.all { it == null }) {
            ""
        } else {
            array.joinToString(separator = ",") { it.orEmpty() }
        }
    }

    private fun decodeGridSlots(raw: String?): List<GridSlotConfig> {
        if (raw.isNullOrBlank()) return emptyList()
        val parts = raw.split(",")
        val seen = HashSet<String>(FullscreenGridConfig.MAX_SLOTS)
        return List(FullscreenGridConfig.MAX_SLOTS) { idx ->
            val token = parts.getOrNull(idx)?.trim()?.takeIf { it.isNotEmpty() }
            val uniqueId = if (token != null && seen.add(token)) token else null
            GridSlotConfig(slotIndex = idx, cameraId = uniqueId)
        }
    }

    companion object {
        private const val DATASTORE_FILE_NAME = "babycam_user_preferences"
        private const val MIN_DEBOUNCE_SECONDS = 1
        private const val MAX_DEBOUNCE_SECONDS = 60

        private val KEY_MONITORING_ENABLED = booleanPreferencesKey("monitoring_enabled")
        private val KEY_TAPO_PACKAGE_NAME = stringPreferencesKey("tapo_package_name")
        private val KEY_TRIGGER_DEBOUNCE_SECONDS = intPreferencesKey("trigger_debounce_seconds")
        private val KEY_HOLD_CPU_WAKE_LOCK = booleanPreferencesKey("hold_cpu_wake_lock_while_monitoring")
        private val KEY_DEFAULT_SPLIT_AUTO_AUDIO_CAMERA_ID =
            stringPreferencesKey("default_split_auto_audio_camera_id")
        private val KEY_ALERT_LOG_MAX_ENTRIES = intPreferencesKey("alert_log_max_entries")
        private val KEY_ALERT_LOG_RETENTION_DAYS = intPreferencesKey("alert_log_retention_days")
        private val KEY_LOG_IGNORED_TAPO_SUMMARIES = booleanPreferencesKey("log_ignored_tapo_summaries")
        private val KEY_FULLSCREEN_GRID_PRESET = stringPreferencesKey("fullscreen_grid_preset")
        private val KEY_FULLSCREEN_GRID_SLOTS = stringPreferencesKey("fullscreen_grid_slots")
        private val KEY_FULLSCREEN_GRID_SCALE_MODE = stringPreferencesKey("fullscreen_grid_scale_mode")
        private val KEY_FULLSCREEN_GRID_PREFER_IMMERSIVE =
            booleanPreferencesKey("fullscreen_grid_prefer_immersive_on_split")

        fun createDataStore(
            context: Context,
            scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ): DataStore<Preferences> = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { context.applicationContext.preferencesDataStoreFile(DATASTORE_FILE_NAME) }
        )
    }
}
