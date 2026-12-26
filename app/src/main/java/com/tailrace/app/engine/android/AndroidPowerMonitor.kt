package com.tailrace.app.engine.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import com.tailrace.app.di.ApplicationScope
import com.tailrace.app.engine.PowerMonitor
import com.tailrace.app.engine.PowerState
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

/** The battery from the system's sticky ACTION_BATTERY_CHANGED, followed while the process lives. */
@Singleton
class AndroidPowerMonitor @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @ApplicationScope scope: CoroutineScope,
) : PowerMonitor {
    override val state: StateFlow<PowerState> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(intent.toPowerState())
            }
        }
        val sticky = ContextCompat.registerReceiver(context, receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        sticky?.let { trySend(it.toPowerState()) }
        awaitClose { context.unregisterReceiver(receiver) }
    }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, current())

    private fun current(): PowerState =
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.toPowerState() ?: PowerState.Plugged

    private fun Intent.toPowerState(): PowerState {
        val plugged = getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val status = getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = plugged || status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val level = getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = getIntExtra(BatteryManager.EXTRA_SCALE, 100).takeIf { it > 0 } ?: 100
        // No reading (a device without a battery): treated as full.
        val percent = if (level < 0) 100 else level * 100 / scale
        return PowerState(charging, percent)
    }
}
