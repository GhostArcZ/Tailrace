package com.tailrace.app.engine

import com.tailrace.app.domain.model.TimeWindow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/** Current connectivity. */
interface NetworkMonitor {
    val state: StateFlow<NetworkState>
}

/** Whether the phone is charging, and the battery's level in percent. */
data class PowerState(val charging: Boolean, val batteryPercent: Int) {
    companion object {
        val Plugged = PowerState(charging = true, batteryPercent = 100)
    }
}

/** The battery, as the engine needs it. */
interface PowerMonitor {
    val state: StateFlow<PowerState>
}

/** The user's battery rules (Settings): only while charging, and a level under which downloads wait. */
data class PowerRules(val chargingOnly: Boolean = false, val minBatteryPercent: Int = 0) {
    /** The waiting status [power] puts downloads in under these rules, or null when they may run. */
    fun holdFor(power: PowerState): com.tailrace.app.domain.model.DownloadStatus? = when {
        power.charging -> null
        chargingOnly -> com.tailrace.app.domain.model.DownloadStatus.WAITING_FOR_CHARGER
        minBatteryPercent > 0 && power.batteryPercent < minBatteryPercent -> com.tailrace.app.domain.model.DownloadStatus.WAITING_FOR_BATTERY
        else -> null
    }
}

/** Engine settings that can change while running. */
interface EngineConfig {
    val maxSimultaneous: Flow<Int>

    /** Cap on the combined speed of all downloads, bytes per second; 0 is no limit. */
    val speedLimit: Flow<Long> get() = flowOf(0L)

    /** When downloads may run, by the battery. */
    val powerRules: Flow<PowerRules> get() = flowOf(PowerRules())

    /** The hours downloads may run in; null: always. */
    val downloadHours: Flow<TimeWindow?> get() = flowOf(null)

    /** Torrents run only while a VPN carries the app's traffic. */
    val torrentVpnOnly: Flow<Boolean> get() = flowOf(false)

    /** How long a finished torrent shares. */
    val seedGoal: Flow<com.tailrace.app.domain.model.SeedGoal> get() = flowOf(com.tailrace.app.domain.model.SeedGoal.OFF)
}

/** Keeps the process alive while downloads of a [NetworkKind] are pending (UIDT job or worker). */
interface TransferHost {
    fun ensureRunning(kind: NetworkKind, estimatedBytes: Long?)

    /** Downloads wait for the charger (a battery rule): wake the app when one is connected. */
    fun resumeWhenCharging() = Unit
}

/** Wakes the app for a "Later" download (an exact alarm when allowed, an inexact one otherwise). */
interface StartScheduler {
    fun schedule(id: Long, atMs: Long)

    fun cancel(id: Long)
}

fun interface TimeSource {
    fun nowMs(): Long

    /** For measuring how long something takes: unlike [nowMs], setting the phone's clock doesn't change it. */
    fun elapsedMs(): Long = nowMs()
}

/**
 * Whether this app's traffic goes through a VPN now. Only the app's own default network counts: a
 * VPN that leaves the app out (split tunnelling) is no VPN for its torrents.
 */
interface VpnMonitor {
    val state: StateFlow<com.tailrace.app.domain.model.VpnState>
}
