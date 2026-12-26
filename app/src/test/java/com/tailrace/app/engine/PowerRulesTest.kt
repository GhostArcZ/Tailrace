package com.tailrace.app.engine

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerRulesTest {
    @Test
    fun theRulesHoldOnlyWhileNotCharging() {
        assertNull(PowerRules().holdFor(PowerState(charging = false, batteryPercent = 5)))
        assertEquals(DownloadStatus.WAITING_FOR_CHARGER, PowerRules(chargingOnly = true).holdFor(PowerState(false, 90)))
        assertNull(PowerRules(chargingOnly = true).holdFor(PowerState(true, 10)))
        assertEquals(DownloadStatus.WAITING_FOR_BATTERY, PowerRules(minBatteryPercent = 30).holdFor(PowerState(false, 29)))
        assertNull(PowerRules(minBatteryPercent = 30).holdFor(PowerState(false, 30)))
        assertNull(PowerRules(minBatteryPercent = 30).holdFor(PowerState(true, 5)))
    }

    private fun row(id: Long, status: DownloadStatus) =
        DownloadEntity(id = id, url = "https://e.example/$id", fileName = "$id", category = FileCategory.OTHER, status = status, connections = 1, createdAt = 0, folder = "Download", queueOrder = id)

    private val online = NetworkState(connected = true, unmetered = true)

    @Test
    fun heldDownloadsWaitAndComeBackWhenAllowed() {
        val list = listOf(
            row(1, DownloadStatus.QUEUED),
            row(2, DownloadStatus.WAITING_FOR_NETWORK),
            row(3, DownloadStatus.WAITING_FOR_BATTERY),
            row(4, DownloadStatus.PROCESSING),
        )
        val held = Admission.plan(list, emptySet(), 3, online, 0, powerHold = DownloadStatus.WAITING_FOR_CHARGER)
        // Nothing transfers; the combine of a stream's parts goes on; the battery wait changes its words.
        assertEquals(listOf(4L), held.start)
        assertEquals(listOf(1L, 2L, 3L), held.waitForPower)

        val free = Admission.plan(list, emptySet(), 4, online, 0, powerHold = null)
        assertTrue(3L in free.resumeFromWaiting)
        assertEquals(setOf(1L, 2L, 3L), free.start.filter { it != 4L }.toSet())
    }

    @Test
    fun withoutANetworkABatteryWaitBecomesANetworkWait() {
        val plan = Admission.plan(listOf(row(3, DownloadStatus.WAITING_FOR_CHARGER)), emptySet(), 3, NetworkState.Offline, 0, powerHold = null)
        assertEquals(listOf(3L), plan.waitForNetwork)
    }

    private fun torrent(id: Long, status: DownloadStatus) = row(id, status).copy(kind = com.tailrace.app.domain.model.DownloadKind.TORRENT)

    @Test
    fun withoutAVpnTorrentsWaitAndFilesGoOn() {
        val plan = Admission.plan(
            downloads = listOf(torrent(1, DownloadStatus.QUEUED), row(2, DownloadStatus.QUEUED), torrent(3, DownloadStatus.WAITING_FOR_NETWORK)),
            running = emptySet(),
            maxSimultaneous = 3,
            network = NetworkState(connected = true, unmetered = true),
            nowMs = 0,
            vpnHold = true,
        )
        assertEquals(listOf(1L, 3L), plan.waitForVpn)
        assertEquals(listOf(2L), plan.start)
    }

    @Test
    fun aTorrentWaitingForTheVpnGoesOnOnceItIsBack() {
        val plan = Admission.plan(
            downloads = listOf(torrent(1, DownloadStatus.WAITING_FOR_VPN)),
            running = emptySet(),
            maxSimultaneous = 3,
            network = NetworkState(connected = true, unmetered = true),
            nowMs = 0,
        )
        assertEquals(listOf(1L), plan.start)
        assertEquals(listOf(1L), plan.resumeFromWaiting)
    }

    @Test
    fun sharingTorrentsDontTakeADownloadSlot() {
        val plan = Admission.plan(
            downloads = listOf(torrent(1, DownloadStatus.SEEDING), row(2, DownloadStatus.QUEUED)),
            running = setOf(1L),
            maxSimultaneous = 1,
            network = NetworkState(connected = true, unmetered = true),
            nowMs = 0,
            sharing = setOf(1L),
        )
        assertEquals(listOf(2L), plan.start)
    }

    @Test
    fun aTorrentThatWasSharingGoesOnWithoutASlot() {
        val plan = Admission.plan(
            downloads = listOf(row(1, DownloadStatus.DOWNLOADING), torrent(2, DownloadStatus.SEEDING), row(3, DownloadStatus.QUEUED)),
            running = setOf(1L),
            maxSimultaneous = 1,
            network = NetworkState(connected = true, unmetered = true),
            nowMs = 0,
        )
        assertEquals(listOf(2L), plan.start)
    }
}
