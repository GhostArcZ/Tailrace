package com.tailrace.app.engine.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import com.tailrace.app.di.ApplicationScope
import com.tailrace.app.domain.model.VpnState
import com.tailrace.app.engine.VpnMonitor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Follows the app's default network (Android hands each app its own: the VPN when the VPN covers
 * the app, the plain network when it leaves the app out). A VPN is connected when that network is
 * one; its interface name ("tun0") is what the torrent session binds to.
 */
@Singleton
class AndroidVpnMonitor @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @ApplicationScope scope: CoroutineScope,
) : VpnMonitor {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    override val state: StateFlow<VpnState> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var active: Network? = null
            private var caps: NetworkCapabilities? = null
            private var link: LinkProperties? = null

            override fun onAvailable(network: Network) {
                if (active != network) {
                    active = network
                    caps = null
                    link = null
                }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (active != network) {
                    active = network
                    link = null
                }
                caps = networkCapabilities
                report()
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                if (active != network) {
                    active = network
                    caps = null
                }
                link = linkProperties
                report()
            }

            /**
             * Both come one after the other for a new network; asked for in here, they could still be the last
             * one's. No VPN is said at once, a VPN once its addresses are known.
             */
            private fun report() {
                val caps = caps ?: return
                if (link != null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) trySend(stateOf(caps, link))
            }

            override fun onLost(network: Network) {
                if (active != null && active != network) return
                active = null
                caps = null
                link = null
                // A VPN that drops hands the app back its plain network (or none): no VPN either way,
                // and the next default network says so itself through onCapabilitiesChanged.
                trySend(VpnState.None)
            }
        }
        trySend(current())
        connectivity.registerDefaultNetworkCallback(callback)
        awaitClose { connectivity.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, current())

    private fun current(): VpnState {
        val network = connectivity.activeNetwork ?: return VpnState.None
        return stateOf(connectivity.getNetworkCapabilities(network), connectivity.getLinkProperties(network))
    }

    private fun stateOf(caps: NetworkCapabilities?, link: LinkProperties?): VpnState =
        if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
            VpnState(
                connected = true,
                interfaceName = link?.interfaceName,
                // Addresses the VPN reaches the internet from: a link-local IPv6 one (fe80::) can't be
                // bound for outgoing connections, and loopback isn't the VPN.
                addresses = link?.linkAddresses.orEmpty().mapNotNull { it.address }
                    .filterNot { it.isLinkLocalAddress || it.isLoopbackAddress || it.isAnyLocalAddress }
                    .mapNotNull { it.hostAddress?.substringBefore('%') },
            )
        } else {
            VpnState.None
        }
}
