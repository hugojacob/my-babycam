/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.model.security

data class LanPolicy(
    val allowLoopbackForTesting: Boolean = false,
    val allowLinkLocalIfWifiIsLinkLocal: Boolean = false
)
