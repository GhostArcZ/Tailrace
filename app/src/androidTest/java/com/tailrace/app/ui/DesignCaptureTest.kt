package com.tailrace.app.ui

import android.Manifest
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.onRoot
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.tailrace.app.MainActivity
import com.tailrace.app.data.sample.SampleData
import com.tailrace.app.data.sample.SampleTorrents
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.ProxyType
import com.tailrace.app.domain.model.SeedGoal
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.swipeDown
import com.tailrace.app.data.settings.SettingsRepository
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import javax.inject.Inject

/**
 * Not a check: renders the app's screens with the sample data and saves each as a PNG.
 * Runs only when asked (`-e design true`), and names its files with
 * the `-e theme` argument ("light" or "dark"; set the system's dark mode to match before).
 *
 * The PNGs land in the app's external files folder under `design/`; pull them with adb.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
class DesignCaptureTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val notifications: GrantPermissionRule = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    } else {
        GrantPermissionRule.grant()
    }

    @get:Rule(order = 2)
    val compose = createAndroidComposeRule<MainActivity>()

    @Inject lateinit var repository: FakeDownloadRepository
    @Inject lateinit var files: FakeFilesRepository
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var torrents: FakeTorrentInspector
    @Inject lateinit var prober: FakeLinkProber

    private val args get() = InstrumentationRegistry.getArguments()
    private val theme get() = args.getString("theme") ?: "light"

    @Before
    fun setUp() {
        assumeTrue(args.getString("design") == "true")
        hilt.inject()
        // The app's own colours, not the emulator wallpaper's: the design is the brand palette.
        runBlocking {
            settings.setUseWallpaperColors(false)
            settings.setNotificationPromptShown()
        }
        files.storageState.value = SampleData.storage
    }

    private fun seedCurrent() = SampleData.downloads().forEach(repository::add)

    /** Torrents first, then two plain downloads under them. */
    private fun seedTorrents() {
        SampleTorrents.downloads().forEach(repository::add)
        SampleData.downloads().filter { it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.COMPLETED }.take(2).forEach(repository::add)
    }

    @Test
    fun newScreens() {
        runBlocking {
            settings.setTorrentVpnOnly(true)
            settings.setSeedGoal(SeedGoal.RATIO_1)
            settings.setProxy(
                ProxySettings(
                    type = ProxyType.SOCKS5,
                    host = "proxy.example.net",
                    port = 1080,
                    auth = true,
                    username = "user",
                    password = "correct-horse",
                    forBrowser = false,
                ),
            )
        }
        seedTorrents()
        compose.waitUntilAtLeastOneExists(hasText("Sintel (2010) Open Movie"), TIMEOUT_MS)
        capture("10_downloads_torrents")
        compose.onRoot().performTouchInput { swipeUp(startY = bottom * 0.8f, endY = bottom * 0.45f, durationMillis = 700) }
        capture("11_downloads_torrents_scrolled")
        compose.onRoot().performTouchInput { swipeDown(startY = bottom * 0.3f, endY = bottom * 0.9f, durationMillis = 400) }

        compose.onAllNodesWithText("Sintel (2010) Open Movie").onFirst().performClick()
        compose.waitUntilAtLeastOneExists(hasText("Transfer"), TIMEOUT_MS)
        capture("12_torrent_details")
        back()

        compose.onAllNodesWithText("Big Buck Bunny 4K").onFirst().performClick()
        compose.waitUntilAtLeastOneExists(hasText("Stop sharing"), TIMEOUT_MS)
        capture("15_torrent_details_sharing")
        back()

        // A magnet link typed into New download goes to the Add torrent sheet.
        torrents.delayMs = 5_000
        compose.onNodeWithContentDescription("New download").performClick()
        compose.waitUntilAtLeastOneExists(hasText("Torrent file"), TIMEOUT_MS)
        Thread.sleep(SETTLE_MS)
        capture("16_new_download_torrent_chip")
        compose.onNode(hasSetTextAction()).performTextInput(SampleTorrents.MAGNET)
        compose.waitUntilAtLeastOneExists(hasText("Getting the file list", substring = true), TIMEOUT_MS)
        Thread.sleep(1_600)
        capture("17_add_torrent_loading")
        compose.waitUntilAtLeastOneExists(hasText("Sintel.2010.1080p.mkv"), TIMEOUT_MS)
        // One file left out, as on the downloading screen: its priority menu, Don't download.
        compose.onNodeWithContentDescription("Sintel.2010.720p.mkv: Normal priority").performClick()
        Thread.sleep(SETTLE_MS)
        capture("18c_add_torrent_file_priority")
        compose.onNodeWithText("Don’t download").performClick()
        Thread.sleep(SETTLE_MS)
        capture("18_add_torrent_files")
        compose.onNodeWithText("Extras").performScrollTo().performClick()
        Thread.sleep(SETTLE_MS)
        capture("18d_add_torrent_folder_open")
        compose.onNodeWithText("First and last pieces first").performScrollTo()
        Thread.sleep(SETTLE_MS)
        capture("18b_add_torrent_options")
        back()

        compose.onNodeWithContentDescription("Settings").performClick()
        compose.waitUntilAtLeastOneExists(hasText("Speed and connections"), TIMEOUT_MS)
        compose.onAllNodes(hasText("Torrents")).onFirst().performClick()
        compose.waitUntilAtLeastOneExists(hasText("Only over a VPN"), TIMEOUT_MS)
        capture("19_settings_torrents")
        back()
        compose.onNodeWithText("Proxy").performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasText("Use for"), TIMEOUT_MS)
        Thread.sleep(SETTLE_MS)
        capture("20_proxy_sheet")
    }

    /** The torrent downloading screen's files (with priorities), web sources and Check files. */
    @Test
    fun torrentFilesScreens() {
        seedTorrents()
        prober.sizeBytes = 1_230_000_000
        compose.waitUntilAtLeastOneExists(hasText("Sintel (2010) Open Movie"), TIMEOUT_MS)
        compose.onAllNodesWithText("Sintel (2010) Open Movie").onFirst().performClick()
        compose.waitUntilAtLeastOneExists(hasText("Sintel.2010.1080p.mkv"), TIMEOUT_MS)
        compose.onAllNodesWithText("Sintel.2010.1080p.mkv").onFirst().performScrollTo()
        compose.onRoot().performTouchInput { swipeUp(startY = bottom * 0.8f, endY = bottom * 0.3f, durationMillis = 900) }
        capture("21_torrent_files")
        compose.onNodeWithText("Extras").performClick()
        Thread.sleep(SETTLE_MS)
        capture("21b_torrent_folder_open")
        compose.onNodeWithContentDescription("Sintel.2010.1080p.mkv: High priority").performClick()
        Thread.sleep(SETTLE_MS)
        capture("22_torrent_file_priority")
        back()
        compose.onNodeWithContentDescription("Extras: Mixed priority").performClick()
        Thread.sleep(SETTLE_MS)
        capture("22b_torrent_folder_priority")
        back()
        detailsTab("Peers")
        compose.onNodeWithText("Web sources").performScrollTo()
        compose.onRoot().performTouchInput { swipeUp(startY = bottom * 0.7f, endY = bottom * 0.3f, durationMillis = 700) }
        capture("23_torrent_web_sources")
        compose.onNodeWithText("Check files").performScrollTo()
        compose.onRoot().performTouchInput { swipeUp(startY = bottom * 0.6f, endY = bottom * 0.4f, durationMillis = 700) }
        capture("24_torrent_check_files")
        compose.onNodeWithText("Add web link").performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasText("Add link"), TIMEOUT_MS)
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("https://cdn.example.org/films/Sintel.2010.1080p.mkv")
        compose.waitUntilAtLeastOneExists(hasText("Same file size", substring = true), TIMEOUT_MS)
        Thread.sleep(SETTLE_MS)
        capture("25_add_web_link")
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextClearance()
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("https://mirror.example.org/pub/")
        compose.waitUntilAtLeastOneExists(hasText("The torrent’s files are there", substring = true), TIMEOUT_MS)
        Thread.sleep(SETTLE_MS)
        capture("25b_add_web_link_all_files")
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK").close()
        Thread.sleep(SETTLE_MS)
        compose.onAllNodes(hasText("The torrent’s folder", substring = true)).onFirst().performClick()
        Thread.sleep(SETTLE_MS)
        capture("25c_web_link_file_menu")
    }

    /**
     * The torrent's own folder as the first row of Files: open at first, one priority for
     * every file in it (all left out, then the one wanted file on High).
     */
    @Test
    fun torrentFolderScreens() {
        seedTorrents()
        compose.waitUntilAtLeastOneExists(hasText("Sintel (2010) Open Movie"), TIMEOUT_MS)
        compose.onAllNodesWithText("Sintel (2010) Open Movie").onFirst().performClick()
        compose.waitUntilAtLeastOneExists(hasText("Transfer"), TIMEOUT_MS)
        detailsTab("Files")
        capture("32_files_torrent_folder")
        compose.onNodeWithContentDescription("Sintel (2010) Open Movie: Mixed priority").performClick()
        Thread.sleep(SETTLE_MS)
        capture("32b_torrent_folder_priority")
        compose.onNodeWithText("Don’t download").performClick()
        Thread.sleep(SETTLE_MS)
        capture("32c_torrent_folder_all_skipped")
        compose.onNodeWithContentDescription("Sintel.2010.1080p.mkv: Don’t download priority").performClick()
        Thread.sleep(SETTLE_MS)
        compose.onAllNodesWithText("High").onLast().performClick()
        Thread.sleep(SETTLE_MS)
        capture("32d_torrent_folder_one_file_high")
        compose.onNode(hasText("Sintel (2010) Open Movie", substring = true) and androidx.compose.ui.test.hasClickAction() and androidx.compose.ui.test.hasStateDescription("Open")).performClick()
        Thread.sleep(SETTLE_MS)
        capture("32e_torrent_folder_closed")
        back()

        // A sharing torrent pauses (no Open, no Stop sharing); finished, it resumes.
        compose.onAllNodesWithText("Big Buck Bunny 4K").onFirst().performClick()
        compose.waitUntilAtLeastOneExists(hasText("Pause"), TIMEOUT_MS)
        capture("33_sharing_pause")
        compose.onNodeWithText("Pause").performClick()
        compose.waitUntilAtLeastOneExists(hasText("Resume"), TIMEOUT_MS)
        capture("33b_finished_resume")
        detailsTab("Files")
        capture("33c_finished_files_priority")
        back()
        compose.waitUntilAtLeastOneExists(hasText("Sintel (2010) Open Movie"), TIMEOUT_MS)
        capture("33d_downloads_row_resume")
    }

    /** A link waiting out a busy server, and Try again on one that failed. */
    @Test
    fun webLinkStateScreens() {
        seedTorrents()
        compose.waitUntilAtLeastOneExists(hasText("Sintel (2010) Open Movie"), TIMEOUT_MS)
        compose.onAllNodesWithText("Sintel (2010) Open Movie").onFirst().performClick()
        compose.waitUntilAtLeastOneExists(hasText("Transfer"), TIMEOUT_MS)
        detailsTab("Peers")
        compose.onNodeWithText("Server busy", substring = true).performScrollTo()
        capture("34_web_links_waiting_retry")
    }

    /**
     * The Status tab's one card, its two buttons in the same place in every state: one
     * torrent walked from downloading to paused, the end of its download (100%, its files being
     * saved), sharing, and finished.
     */
    @Test
    fun statusCardScreens() {
        seedTorrents()
        compose.waitUntilAtLeastOneExists(hasText("Sintel (2010) Open Movie"), TIMEOUT_MS)
        compose.onAllNodesWithText("Sintel (2010) Open Movie").onFirst().performClick()
        compose.waitUntilAtLeastOneExists(hasText("Transfer"), TIMEOUT_MS)
        val id = 101L
        fun step(name: String, change: (com.tailrace.app.domain.model.Download) -> com.tailrace.app.domain.model.Download) {
            repository.replace(id, change)
            Thread.sleep(SETTLE_MS * 2)
            capture(name)
        }
        Thread.sleep(SETTLE_MS)
        capture("37_status_downloading")
        step("37b_status_paused") { it.copy(status = DownloadStatus.PAUSED, bytesPerSecond = 0, etaSeconds = null) }
        step("37c_status_complete") { it.copy(status = DownloadStatus.DOWNLOADING, downloadedBytes = it.totalBytes ?: it.downloadedBytes, bytesPerSecond = 0, etaSeconds = 0) }
        step("37d_status_saving") { it.copy(status = DownloadStatus.PUBLISHING) }
        step("37e_status_sharing") {
            it.copy(
                status = DownloadStatus.SEEDING,
                completedAt = java.time.Instant.now(),
                torrent = it.torrent?.copy(uploadedBytes = 214_000_000, uploadBytesPerSecond = 860_000, seedGoal = com.tailrace.app.domain.model.SeedGoal.RATIO_1),
            )
        }
        step("37f_status_finished") { it.copy(status = DownloadStatus.COMPLETED, torrent = it.torrent?.copy(uploadBytesPerSecond = 0)) }
    }

    /** Web sources first on the Peers tab (they send pieces as peers do); Trackers without them. */
    @Test
    fun webSourcesInPeersScreens() {
        seedTorrents()
        compose.waitUntilAtLeastOneExists(hasText("Sintel (2010) Open Movie"), TIMEOUT_MS)
        compose.onAllNodesWithText("Sintel (2010) Open Movie").onFirst().performClick()
        compose.waitUntilAtLeastOneExists(hasText("Transfer"), TIMEOUT_MS)
        detailsTab("Peers")
        capture("35_tab_peers_web_sources")
        compose.onNodeWithText("Add peer").performScrollTo()
        Thread.sleep(SETTLE_MS)
        capture("35b_tab_peers_list")
        detailsTab("Trackers")
        capture("35c_tab_trackers")
    }

    /** The torrent details as tabs: each tab, the menus and sheets they open. */
    @Test
    fun torrentTabsScreens() {
        seedTorrents()
        compose.waitUntilAtLeastOneExists(hasText("Sintel (2010) Open Movie"), TIMEOUT_MS)
        compose.onAllNodesWithText("Sintel (2010) Open Movie").onFirst().performClick()
        compose.waitUntilAtLeastOneExists(hasText("Transfer"), TIMEOUT_MS)
        capture("26_tab_status")
        slowScroll()
        capture("26b_tab_status_transfer")
        detailsTab("Files")
        capture("27_tab_files")
        detailsTab("Trackers")
        capture("28_tab_trackers")
        slowScroll()
        capture("28b_tab_trackers_list")
        compose.onRoot().performTouchInput { swipeDown(startY = bottom * 0.3f, endY = bottom * 0.9f, durationMillis = 400) }
        compose.onRoot().performTouchInput { swipeDown(startY = bottom * 0.3f, endY = bottom * 0.9f, durationMillis = 400) }
        compose.onNodeWithText("udp://open.demonii.com:1337/announce").performClick()
        Thread.sleep(SETTLE_MS)
        capture("28c_tracker_menu")
        back()
        compose.onNodeWithText("Add trackers").performScrollTo().performClick()
        Thread.sleep(SETTLE_MS)
        capture("28d_add_trackers")
        back()
        back()
        detailsTab("Peers")
        capture("29_tab_peers")
        compose.onNodeWithText("Add peer").performScrollTo().performClick()
        Thread.sleep(SETTLE_MS)
        capture("29b_add_peer")
        back()
        back()
        detailsTab("Pieces")
        capture("30_tab_pieces")
        detailsTab("Info")
        capture("31_tab_info")
        slowScroll()
        capture("31b_tab_info_options")
        compose.onNodeWithText("Share after downloading").performScrollTo().performClick()
        Thread.sleep(SETTLE_MS)
        capture("31c_share_goal_menu")
        back()
        slowScroll()
        capture("31d_tab_info_about")
        back()
        // A finished torrent: Start sharing.
        compose.onAllNodesWithText("Big Buck Bunny 4K").onFirst().performClick()
        compose.waitUntilAtLeastOneExists(hasText("Stop sharing"), TIMEOUT_MS)
        capture("32_tab_status_sharing")
    }

    /** A tab of the torrent details (its title may carry a count: "Trackers · 4"). */
    private fun detailsTab(name: String) {
        compose.onAllNodes(hasText(name, substring = true)).onFirst().performClick()
        Thread.sleep(SETTLE_MS * 2)
    }

    private fun slowScroll() {
        compose.onRoot().performTouchInput { swipeUp(startY = bottom * 0.85f, endY = bottom * 0.2f, durationMillis = 900) }
    }

    @Test
    fun currentScreens() {
        seedCurrent()
        compose.waitUntilAtLeastOneExists(hasText("mountain-trail-4k.mp4"), TIMEOUT_MS)
        capture("01_downloads")

        compose.onAllNodesWithText("mountain-trail-4k.mp4").onFirst().performClick()
        compose.waitUntilAtLeastOneExists(hasText("Connections", substring = true, ignoreCase = true), TIMEOUT_MS)
        capture("02_details_downloading")
        slowScroll()
        capture("03_details_downloading_scrolled")
        back()

        compose.waitUntilAtLeastOneExists(hasContentDescription("New download"), TIMEOUT_MS)
        compose.onNodeWithContentDescription("New download").performClick()
        compose.waitForIdle()
        Thread.sleep(SETTLE_MS)
        capture("04_new_download")
        back()

        tab("Browser")
        Thread.sleep(SETTLE_MS)
        capture("05_browser_start")

        tab("Files")
        Thread.sleep(SETTLE_MS)
        capture("06_files")

        tab("Downloads")
        Thread.sleep(SETTLE_MS)
        compose.onNodeWithContentDescription("Settings").performClick()
        Thread.sleep(SETTLE_MS)
        capture("07_settings")
        compose.onNodeWithText("Saving files").performClick()
        Thread.sleep(SETTLE_MS)
        capture("08_settings_saving")
        back()
        compose.onNodeWithText("Speed and connections").performClick()
        Thread.sleep(SETTLE_MS)
        capture("09_settings_speed")
    }

    /** A tab in the floating bar: only the shown one has its name written out. */
    private fun tab(name: String) {
        val node = hasText(name) or hasContentDescription(name)
        compose.waitUntilAtLeastOneExists(node, TIMEOUT_MS)
        compose.onAllNodes(node).onFirst().performClick()
    }

    private fun back() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK").close()
        Thread.sleep(SETTLE_MS)
    }

    /** The whole screen, system bars included, as the phone shows it. */
    private fun capture(name: String) {
        compose.waitForIdle()
        Thread.sleep(SETTLE_MS)
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        val dir = File(compose.activity.getExternalFilesDir(null), "design").apply { mkdirs() }
        File(dir, "${name}_$theme.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val SETTLE_MS = 900L
    }
}
