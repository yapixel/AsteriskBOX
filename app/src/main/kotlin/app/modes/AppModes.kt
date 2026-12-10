// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package app.modes

// Values match the persisted ids of earlier releases (VPN=0, TUN2SOCKS=2, BPF2SOCKS=4 are retired).
const val RunModeTproxy = 1
const val RunModeTun = 3
const val RunModeEbpf = 5

fun Int.isRootRunMode(): Boolean {
    return this == RunModeTproxy ||
        this == RunModeTun ||
        this == RunModeEbpf
}

fun normalizeRunMode(value: Int): Int = RunModeEbpf

const val HurgeModeRule = 0
const val HurgeModeGlobal = 1
const val HurgeModeDirect = 2

const val ProxyAppListModeBlacklist = 0
const val ProxyAppListModeWhitelist = 1
const val ProxyAppListModeGlobal = 2

const val HurgeProxyLayoutAuto = 0
const val HurgeProxyLayoutSingle = 1
const val HurgeProxyLayoutDouble = 2
const val HurgeProxyLayoutMultiple = 3

const val HurgeProxyGroupLayoutExpandable = 0
const val HurgeProxyGroupLayoutTabs = 1

const val HurgeProxySortDefault = 0
const val HurgeProxySortName = 1
const val HurgeProxySortDelay = 2

const val OutboundListLayoutAuto = 0
const val OutboundListLayoutSingle = 1
const val OutboundListLayoutDouble = 2
const val OutboundListLayoutMultiple = 3

const val OutboundListSortDefault = 0
const val OutboundListSortName = 1
const val OutboundListSortLatency = 2
const val OutboundListSortType = 3
