package com.tailrace.app.engine.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import com.tailrace.app.di.ApplicationScope
import com.tailrace.app.engine.NetworkMonitor
import com.tailrace.app.engine.NetworkState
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

@Singleton
class AndroidNetworkMonitor @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @ApplicationScope scope: CoroutineScope,
) : NetworkMonitor {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    override val state: StateFlow<NetworkState> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                trySend(caps.toState())
            }

            override fun onLost(network: Network) {
                // Right after the loss the system can still name the lost network as the active
                // one. A new default network, if any, reports itself through onCapabilitiesChanged.
                val active = connectivity.activeNetwork
                trySend(if (active == null || active == network) NetworkState.Offline else current())
            }
        }
        trySend(current())
        connectivity.registerDefaultNetworkCallback(callback)
        awaitClose { connectivity.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, current())

    private fun current(): NetworkState =
        connectivity.getNetworkCapabilities(connectivity.activeNetwork)?.toState() ?: NetworkState.Offline

    private fun NetworkCapabilities.toState(): NetworkState {
        val unmetered = hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED))
        // Behind a sign-in page (hotel, café, train Wi-Fi) every request gets that page, not the file:
        // downloads wait for the network as if there were none, instead of failing one by one.
        val captive = hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        return NetworkState(connected = hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !captive, unmetered = unmetered)
    }
}
