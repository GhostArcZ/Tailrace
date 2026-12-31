package com.tailrace.app.engine

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.domain.model.DownloadStatus

data class NetworkState(val connected: Boolean, val unmetered: Boolean) {
    companion object {
        val Offline = NetworkState(connected = false, unmetered = false)
    }
}

/** Which kind of network a download needs; one background host runs per kind. */
enum class NetworkKind { ANY, UNMETERED }

val DownloadEntity.networkKind: NetworkKind get() = if (wifiOnly) NetworkKind.UNMETERED else NetworkKind.ANY

fun NetworkState.allows(download: DownloadEntity): Boolean = connected && (!download.wifiOnly || unmetered)

/**
 * A running stream whose parts are all downloaded and are being combined, or a torrent being copied
 * to its folder: it goes on with any network, or none.
 */
val DownloadEntity.needsNoNetwork: Boolean
    get() = status == DownloadStatus.PROCESSING || (kind == DownloadKind.TORRENT && status == DownloadStatus.PUBLISHING)

/** What the queue should do next, given the current downloads. */
data class AdmissionPlan(
    val start: List<Long>,
    val waitForNetwork: List<Long>,
    val resumeFromWaiting: List<Long>,
    val promoteScheduled: List<Long>,
    /** Held back by a battery rule or the time of day: they take [powerHold] as their status. */
    val waitForPower: List<Long> = emptyList(),
    val powerHold: DownloadStatus? = null,
    /** Torrents held back until a VPN is connected ("Only over a VPN"). */
    val waitForVpn: List<Long> = emptyList(),
    /** Earliest future scheduled start, so the engine can wake up for it. */
    val nextScheduledAt: Long?,
)

object Admission {
    /** Held back by a battery rule or the time of day. */
    val powerWaits = setOf(DownloadStatus.WAITING_FOR_CHARGER, DownloadStatus.WAITING_FOR_BATTERY, DownloadStatus.WAITING_FOR_HOURS)

    /** States that want to be transferring. Interrupted ones (after process death) count too, sharing torrents too. */
    private val wantsToRun = setOf(DownloadStatus.QUEUED, DownloadStatus.CONNECTING, DownloadStatus.DOWNLOADING, DownloadStatus.PROCESSING, DownloadStatus.SEEDING)

    /** States that keep a background host alive. */
    val pending = setOf(
        DownloadStatus.QUEUED,
        DownloadStatus.CONNECTING,
        DownloadStatus.DOWNLOADING,
        DownloadStatus.PROCESSING,
        DownloadStatus.WAITING_FOR_NETWORK,
        // A VPN can come back at any moment and nothing else would wake the app for it.
        DownloadStatus.WAITING_FOR_VPN,
        DownloadStatus.SEEDING,
        // Not the battery waits, nor the time of day: the app isn't kept running for hours for a
        // charger (see TransferHost) or the night (an alarm wakes it then).
        DownloadStatus.VERIFYING,
        DownloadStatus.PUBLISHING,
    )

    fun plan(
        downloads: List<DownloadEntity>,
        running: Set<Long>,
        maxSimultaneous: Int,
        network: NetworkState,
        nowMs: Long,
        /** Downloads that need no network to go on: streams with every part on disk. */
        noNetwork: Set<Long> = emptySet(),
        /** The waiting status a battery rule or the time of day holds downloads in now, or null when they may run. */
        powerHold: DownloadStatus? = null,
        /** "Only over a VPN" is on and there is none: torrents may not run. */
        vpnHold: Boolean = false,
        /** Of [running], torrents that are only sharing: they don't take a download slot. */
        sharing: Set<Long> = emptySet(),
    ): AdmissionPlan {
        val live = downloads.filter { it.deletedAt == null }
        val due = live.filter { it.status == DownloadStatus.SCHEDULED && (it.scheduledAt ?: 0) <= nowMs }
        val nextScheduled = live.filter { it.status == DownloadStatus.SCHEDULED && (it.scheduledAt ?: 0) > nowMs }
            .minOfOrNull { it.scheduledAt ?: Long.MAX_VALUE }

        val waiting = mutableListOf<Long>()
        val resume = mutableListOf<Long>()
        val candidates = mutableListOf<DownloadEntity>()
        val power = mutableListOf<Long>()
        val vpn = mutableListOf<Long>()
        for (d in live) {
            if (d.id in running) continue
            val torrent = d.kind == com.tailrace.app.domain.model.DownloadKind.TORRENT
            if (torrent && vpnHold) {
                if (d.status in wantsToRun || d.status == DownloadStatus.WAITING_FOR_NETWORK || d.status in powerWaits) vpn += d.id
                continue
            }
            if (d.status == DownloadStatus.WAITING_FOR_VPN) {
                // The VPN is back (or the rule is off): it waits for what else it needs, or goes.
                when {
                    powerHold != null -> power += d.id
                    network.allows(d) -> {
                        resume += d.id
                        candidates += d
                    }
                    else -> waiting += d.id
                }
                continue
            }
            val allowed = network.allows(d) || d.id in noNetwork
            // Combining a stream's parts is the end of the work, not a transfer: it isn't held back.
            val held = powerHold != null && d.status != DownloadStatus.PROCESSING
            when (d.status) {
                in wantsToRun -> when {
                    held -> power += d.id
                    allowed -> candidates += d
                    else -> waiting += d.id
                }
                DownloadStatus.WAITING_FOR_NETWORK -> when {
                    held -> power += d.id
                    allowed -> {
                        resume += d.id
                        candidates += d
                    }
                }
                in powerWaits -> when {
                    // Held for another reason now (the charger came out, the battery ran low, the hours ended): its words change.
                    held -> if (d.status != powerHold) power += d.id
                    allowed -> {
                        resume += d.id
                        candidates += d
                    }
                    // Nothing holds it any more but the network isn't there: it waits for that instead.
                    else -> waiting += d.id
                }
                else -> Unit
            }
        }
        // Interrupted transfers go first, then the queue in order.
        val ordered = candidates.sortedWith(
            compareBy<DownloadEntity> { if (it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.CONNECTING || it.status == DownloadStatus.PROCESSING) 0 else 1 }
                .thenBy { it.queueOrder }
                .thenBy { it.id },
        )
        val slots = (maxSimultaneous - (running - sharing).size).coerceAtLeast(0)
        // A torrent that was sharing (the app was stopped, or it waited for something) goes on at once: it takes no slot.
        val (resharing, downloading) = ordered.partition { it.status == DownloadStatus.SEEDING || it.hasOnlySharingLeft }
        return AdmissionPlan(
            start = resharing.map { it.id } + downloading.take(slots).map { it.id },
            waitForNetwork = waiting,
            resumeFromWaiting = resume,
            promoteScheduled = due.map { it.id },
            nextScheduledAt = nextScheduled,
            waitForPower = power,
            powerHold = powerHold,
            waitForVpn = vpn,
        )
    }
}
