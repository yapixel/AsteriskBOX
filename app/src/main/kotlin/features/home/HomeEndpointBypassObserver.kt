// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.home

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.AppState
import app.DefaultAtpdVpnTargetMode
import app.LocalAppServices
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import system.AndroidNetworks
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Locale

internal enum class HomeSystemVpnMode {
    None,
    EndpointBypass,
    VpnExit,
    VpnUpstream,
}

internal data class HomeSystemVpnState(
    val mode: HomeSystemVpnMode = HomeSystemVpnMode.None,
    val interfaceName: String? = null,
) {
    val isEndpointBypass: Boolean get() = mode == HomeSystemVpnMode.EndpointBypass
    val usesSystemVpnExit: Boolean get() = mode == HomeSystemVpnMode.EndpointBypass || mode == HomeSystemVpnMode.VpnExit
}

internal val LocalHomeSystemVpnState = compositionLocalOf { HomeSystemVpnState() }

@Composable
internal fun rememberHomeSystemVpnState(appState: AppState): HomeSystemVpnState {
    val services = LocalAppServices.current
    val honkRuntime = services.honkRuntime
    val proxyRunning = appState.proxyRunning
    val overrideAndroidVpn = appState.routeOverrideAndroidVpn
    val context = LocalContext.current.applicationContext
    val lifecycleOwner = LocalLifecycleOwner.current
    val state by produceState(
        initialValue = HomeSystemVpnState(),
        proxyRunning,
        overrideAndroidVpn,
        honkRuntime,
        context,
        lifecycleOwner,
    ) {
        if (!proxyRunning) {
            value = HomeSystemVpnState()
            return@produceState
        }
        val fallbackMode = if (overrideAndroidVpn) {
            HomeSystemVpnMode.VpnUpstream
        } else {
            HomeSystemVpnMode.VpnExit
        }
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            combine(
                honkRuntime.vpnBypassActive,
                honkRuntime.status,
                observeActiveVpnInterface(context).distinctUntilChanged(),
            ) { bypassActive, atpdStatus, vpnIface ->
                val activeBypass = bypassActive ||
                    atpdStatus.vpnActive ||
                    atpdStatus.currentMode.equals(DefaultAtpdVpnTargetMode, ignoreCase = true)
                when {
                    activeBypass -> HomeSystemVpnState(
                        mode = HomeSystemVpnMode.EndpointBypass,
                        interfaceName = atpdStatus.vpnInterface.orEmpty().ifBlank { vpnIface.orEmpty() }
                            .takeIf(String::isNotBlank),
                    )
                    vpnIface != null -> HomeSystemVpnState(
                        mode = fallbackMode,
                        interfaceName = vpnIface,
                    )
                    else -> HomeSystemVpnState()
                }
            }
                .distinctUntilChanged()
                .collect { observed ->
                    value = observed
                }
        }
    }
    return if (proxyRunning) state else HomeSystemVpnState()
}

private fun observeActiveVpnInterface(context: Context): Flow<String?> = callbackFlow {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    if (connectivity == null) {
        trySend(null)
        close()
        return@callbackFlow
    }

    val knownVpnNetworks = linkedSetOf<Network>()
    knownVpnNetworks.addAll(AndroidNetworks.get(context).snapshot())

    fun publish() {
        val snapshot = synchronized(knownVpnNetworks) { knownVpnNetworks.toList() }
        trySend(connectivity.resolveActiveVpnInterface(snapshot))
    }

    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            synchronized(knownVpnNetworks) { knownVpnNetworks += network }
            publish()
        }

        override fun onLost(network: Network) {
            synchronized(knownVpnNetworks) { knownVpnNetworks -= network }
            publish()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            synchronized(knownVpnNetworks) { knownVpnNetworks += network }
            publish()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            synchronized(knownVpnNetworks) { knownVpnNetworks += network }
            publish()
        }
    }

    val request = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        .build()

    val registered = try {
        connectivity.registerNetworkCallback(request, callback)
        true
    } catch (_: Throwable) {
        false
    }
    publish()
    awaitClose {
        if (registered) {
            try {
                connectivity.unregisterNetworkCallback(callback)
            } catch (_: Throwable) {
            }
        }
    }
}.conflate()

private fun ConnectivityManager.resolveActiveVpnInterface(networks: List<Network>): String? {
    val active = activeNetwork
    val ordered = if (active != null && active in networks) {
        listOf(active) + networks.filter { it != active }
    } else {
        networks
    }
    for (network in ordered) {
        val capabilities = getNetworkCapabilities(network) ?: continue
        if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
        if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
        val linkProperties = getLinkProperties(network) ?: continue
        val iface = linkProperties.interfaceName?.trim().orEmpty()
        val lower = iface.lowercase(Locale.ROOT)
        if (!lower.startsWith("tun") && !lower.startsWith("ipsec")) continue
        val hasTunnelAddress = linkProperties.linkAddresses.any { linkAddress ->
            linkAddress.address.isTunnelUnicastAddress()
        }
        if (!hasTunnelAddress) continue
        if (lower.startsWith("ipsec") && !linkProperties.routes.any { route -> route.isDefaultRoute }) {
            continue
        }
        return iface
    }
    return null
}

private fun InetAddress.isTunnelUnicastAddress(): Boolean {
    if (this !is Inet4Address && this !is Inet6Address) return false
    return !isAnyLocalAddress && !isLoopbackAddress && !isLinkLocalAddress && !isMulticastAddress
}
