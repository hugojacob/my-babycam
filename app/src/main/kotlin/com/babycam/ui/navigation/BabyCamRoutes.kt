/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable
sealed interface BabyCamRoute : NavKey {
    @Serializable
    data object LiveMonitor : BabyCamRoute

    @Serializable
    data object SetupChecklist : BabyCamRoute

    @Serializable
    data object CameraList : BabyCamRoute

    @Serializable
    data class AddEditCamera(val cameraId: String? = null) : BabyCamRoute

    @Serializable
    data class Schedules(val cameraId: String? = null) : BabyCamRoute

    @Serializable
    data object AlertLog : BabyCamRoute

    @Serializable
    data object GlobalSettings : BabyCamRoute
}
