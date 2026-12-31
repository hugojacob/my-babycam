package com.babycam.core.model.security

data class LanPolicy(
    val allowLoopbackForTesting: Boolean = false,
    val allowLinkLocalIfWifiIsLinkLocal: Boolean = false
)
