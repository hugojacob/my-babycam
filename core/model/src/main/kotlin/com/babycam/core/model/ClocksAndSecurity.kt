/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.model

import java.time.Instant
import java.time.ZoneId

interface ClockProvider {
    fun now(): Instant
    fun zoneId(): ZoneId
}

interface MonotonicClock {
    fun elapsedRealtimeMs(): Long
}

sealed interface CredentialReadResult {
    data class Found(val plainPassword: String) : CredentialReadResult
    data object Missing : CredentialReadResult
    data class Corrupted(val cause: Throwable) : CredentialReadResult
}

interface CredentialVault {
    suspend fun savePassword(cameraId: String, plainPassword: String)
    suspend fun readPassword(cameraId: String): CredentialReadResult
    suspend fun deletePassword(cameraId: String)
}
