package com.tailrace.app.ui.screens

import androidx.compose.foundation.background
import com.tailrace.app.ui.browser.TabSwitcher
import com.tailrace.app.ui.browser.TabInfo
import com.tailrace.app.ui.browser.StartMenuContent
import com.tailrace.app.ui.browser.PrivateOffDialog
import com.tailrace.app.ui.browser.PrivateTheme
import com.tailrace.app.ui.browser.SiteSettingsDialog
import com.tailrace.app.ui.browser.PageFailure
import com.tailrace.app.ui.browser.Connection
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import com.tailrace.app.ui.components.LocalThumbnails
import com.tailrace.app.ui.components.ThumbnailOf
import com.tailrace.app.ui.components.Thumbnails
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.LayoutDirection
import com.tailrace.app.R
import com.tailrace.app.data.sample.SampleData
import com.tailrace.app.data.sample.SampleTorrents
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.ProxyCheck
import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.ProxyType
import com.tailrace.app.ui.browser.BrowserActions
import com.tailrace.app.ui.browser.BrowserScreen
import com.tailrace.app.ui.browser.BrowserUiState
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.details.DetailsScreen
import com.tailrace.app.ui.details.DetailsUiState
import com.tailrace.app.ui.details.MismatchPanel
import com.tailrace.app.domain.model.HashCheck
import com.tailrace.app.ui.downloads.CopiedLink
import com.tailrace.app.ui.downloads.DownloadFilter
import com.tailrace.app.ui.downloads.DownloadsScreen
import com.tailrace.app.ui.downloads.buildDownloadsUiState
import com.tailrace.app.ui.files.FileRowActions
import com.tailrace.app.ui.files.FilesScreen
import com.tailrace.app.ui.files.buildFilesUiState
import com.tailrace.app.ui.newdownload.NewDownloadContent
import com.tailrace.app.ui.newdownload.NewDownloadUiState
import com.tailrace.app.ui.newdownload.VideoOptions
import com.tailrace.app.data.repository.KnownSource
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.engine.stream.StreamContainer
import com.tailrace.app.engine.stream.StreamInfo
import com.tailrace.app.engine.stream.StreamCodecs
import com.tailrace.app.engine.stream.StreamQuality
import com.tailrace.app.engine.stream.SubtitleTrack
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarData
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.unit.dp
import com.tailrace.app.domain.model.Download
import com.tailrace.app.engine.stream.StreamRefusal
import com.tailrace.app.ui.browser.RefusedContent
import com.tailrace.app.ui.components.FloatingNavBar
import com.tailrace.app.ui.components.NavDestination
import com.tailrace.app.ui.components.NavFabAction
import com.tailrace.app.ui.components.StartedSnackbar
import com.tailrace.app.ui.components.StartedVisuals
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import com.tailrace.app.domain.model.HistoryEntry
import com.tailrace.app.domain.model.SearchEngine
import com.tailrace.app.ui.browser.AddressSuggestions
import com.tailrace.app.ui.browser.BrowserMenuContent
import com.tailrace.app.ui.browser.SuggestionList
import com.tailrace.app.ui.browser.Playback
import com.tailrace.app.ui.browser.SampleVideos
import com.tailrace.app.domain.model.VideoQuality
import com.tailrace.app.ui.browser.VideoSelection
import com.tailrace.app.ui.browser.VideoSheetContent
import com.tailrace.app.ui.settings.ChoiceDialog
import com.tailrace.app.ui.settings.videoQualityName
import com.tailrace.app.ui.settings.BackupPasswordContent
import com.tailrace.app.ui.settings.LanguageDialog
import com.tailrace.app.ui.settings.PreviewAppInfo
import com.tailrace.app.ui.settings.ProxyContent
import com.tailrace.app.ui.settings.SettingsPage
import com.tailrace.app.ui.settings.SettingsScreen
import com.tailrace.app.ui.settings.SettingsUiState
import com.tailrace.app.ui.stats.Statistics
import com.tailrace.app.ui.stats.StatsScreen
import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.ui.details.rememberTorrentFileList
import com.tailrace.app.ui.details.torrentFiles
import com.tailrace.app.ui.details.torrentFilesCard
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import com.tailrace.app.ui.torrent.AddTorrentContent
import com.tailrace.app.ui.torrent.AddTorrentUiState
import com.tailrace.app.ui.torrent.TorrentPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.ui.newdownload.ProbeState
import androidx.compose.ui.res.stringResource
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowEnvironment
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The app's screens, drawn on the computer in each language and with large text: each one opens,
 * reads in that language and in its direction, and no button cuts its words off.
 *
 * With the environment variable `TAILRACE_SCREENS` set to a folder, each is saved there as a PNG.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, qualifiers = "w400dp-h2600dp-hdpi")
class ScreensTest(private val language: String, private val fontScale: Float) {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var name by mutableStateOf("")

    private val now = Instant.now()
    private val zone = ZoneId.systemDefault()

    private val screens: Map<String, @Composable () -> Unit> = mapOf<String, @Composable () -> Unit>(
        "downloads" to {
            DownloadsScreen(
                state = buildDownloadsUiState(SampleTorrents.downloads() + SampleData.downloads(), DownloadFilter.ALL, "", now, zone),
                onEvent = {}, onOpenDetails = {}, onOpenSettings = {}, onNewDownload = {}, copiedLink = CopiedLink({}, {}),
                recentSpeeds = List(60) { 9_000_000L + it * 50_000 + (it * 7919L % 13) * 150_000 },
            )
        },
        "selecting" to {
            val all = SampleData.downloads()
            val finished = all.filter { it.status == DownloadStatus.COMPLETED }.take(2).map { it.id }.toSet()
            DownloadsScreen(
                state = buildDownloadsUiState(all, DownloadFilter.DONE, "", now, zone, selected = finished),
                onEvent = {}, onOpenDetails = {}, onOpenSettings = {}, onNewDownload = {},
            )
        },
        "empty" to {
            DownloadsScreen(
                state = buildDownloadsUiState(emptyList(), DownloadFilter.ALL, "", now, zone),
                onEvent = {}, onOpenDetails = {}, onOpenSettings = {}, onNewDownload = {},
            )
        },
        "details" to { DetailsScreen(state = DetailsUiState.Ready(SampleData.downloads().first().copy(recentSpeeds = List(40) { 6_000_000L + it * 50_000 + (it * 7919L % 13) * 150_000 }), changeLink = null), onEvent = {}, onBack = {}) },
        "failed" to {
            val failed = SampleData.downloads().first { it.status == DownloadStatus.FAILED }
            DetailsScreen(state = DetailsUiState.Ready(failed, changeLink = null), onEvent = {}, onBack = {})
        },
        "torrent" to { DetailsScreen(state = DetailsUiState.Ready(SampleTorrents.downloads().first().copy(recentSpeeds = List(60) { 3_000_000L + (it * 7919L % 13) * 150_000 }), changeLink = null), onEvent = {}, onBack = {}) },
        "files" to {
            FilesScreen(state = buildFilesUiState(SampleData.storage, SampleData.storedFiles(), ""), onQueryChange = {}, actions = FileRowActions())
        },
        "browser" to { BrowserScreen(BrowserUiState(), BrowserActions()) { Box(it) } },
        "browserpage" to { BrowserScreen(openPage, BrowserActions()) { PageStandIn(it) } },
        "browserinsecure" to { BrowserScreen(openPage.copy(url = "http://a-very-long-name-before-it.mirror.example.org/iso", loading = true, failure = PageFailure.NO_ANSWER), BrowserActions()) { PageStandIn(it) } },
        "browserprivate" to { BrowserScreen(openPage.copy(private = true), BrowserActions()) { PageStandIn(it) } },
        "browserprivatestart" to { BrowserScreen(BrowserUiState(tabId = 7, tabCount = 3, private = true), BrowserActions()) { Box(it) } },
        "browserprivateoff" to { PrivateTheme(true) { PrivateOffDialog(tabs = 3, onConfirm = {}, onDismiss = {}) } },
        "browserhistory" to {
            val days = listOf(0L to "Example files", 0L to "Mirror downloads", 1L to "Weather on the ridge", 40L to "Ridge walks in autumn")
            val history = days.mapIndexed { i, (ago, title) -> HistoryEntry("https://site$i.example.com/", title, "site$i.example.com", now.minus(java.time.Duration.ofDays(ago))) }
            BrowserScreen(BrowserUiState(history = history, bookmarks = history.take(1), tabCount = 2), BrowserActions()) { Box(it) }
        },
        "browsertabs" to {
            TabSwitcher(
                listOf(
                    TabInfo(1, "https://www.example.com/files", "Example files", null), TabInfo(2, "https://mirror.example.org/iso", "Mirror downloads", null),
                    TabInfo(3, "https://videos.example.net/watch", "Ridge walks", null, private = true), TabInfo(4, null, null, null, blank = true, private = true),
                ),
                currentId = 1, onSelect = {}, onClose = {}, onNewTab = {}, onCloseAll = {}, onBack = {}, canReopen = true,
            )
        },
        "browserstartmenu" to { Column(Modifier.width(280.dp)) { StartMenuContent(BrowserUiState(tabId = 1, adBlock = true), BrowserActions()) {} } },
        "browsersite" to {
            SiteSettingsDialog(
                site = "example.com", connection = Connection.SECURE, popupsBlocked = true, onPopupsBlocked = {}, adsAllowed = false, onAdsAllowed = {},
                adBlockEnabled = true, onClearData = {}, onDismiss = {},
            )
        },
        "settings" to { SettingsScreen(state = SettingsUiState.Ready(AppSettings()), appInfo = PreviewAppInfo, onEvent = {}, onBack = {}, onPickFolder = {}) },
        "language" to { LanguageDialog(current = null, onSelect = {}, onDismiss = {}) },
        "settingsfind" to {
            // What the search says for a setting: opened, scrolled to and lit up.
            SettingsScreen(
                state = SettingsUiState.Ready(AppSettings()), appInfo = PreviewAppInfo, onEvent = {}, onBack = {}, onPickFolder = {},
                page = SettingsPage.WHEN, sought = stringResource(R.string.settings_start_shared),
            )
        },
        "proxy" to {
            ProxyContent(ProxySettings(type = ProxyType.SOCKS5, host = "proxy.example.net", port = 1080, auth = true), {}, { ProxyCheck.Works(1) }, ProxyCheck.Failed("", wrongLogin = true))
        },
        "backup" to { BackupPasswordContent("") {} },
        "stats" to { StatsScreen(Statistics.of(SampleData.downloads() + SampleTorrents.downloads(), LocalDate.now(), zone), onBack = {}) },
        "new" to {
            NewDownloadContent(NewDownloadUiState(), onEvent = {}, showPasteChip = true, onPasteLink = {}, onPasteHash = {}, onPickFolder = {}, onLater = {})
        },
        "newready" to {
            val file = ProbeResult("https://cdn.example.com/trail.mp4", "mountain-trail-4k.mp4", FileCategory.VIDEO, "video/mp4", 1_218_000_000, true, null, null)
            NewDownloadContent(
                // A checksum that is too short opens the options by itself.
                NewDownloadUiState(link = file.finalUrl, probe = ProbeState.Ready(file), fileName = file.fileName, folder = "Download", verifyExpanded = true, expectedHash = "abc"),
                onEvent = {}, showPasteChip = false, onPasteLink = {}, onPasteHash = {}, onPickFolder = {}, onLater = {}, freeBytes = 45_000_000_000,
            )
        },
        "newvideo" to { PickedVideo(stream(listOf(2160, 1440, 1080, 720, 480, 360), subtitles = true), others = 3, playing = 2) },
        "newvideokinds" to {
            val kinds = listOf(
                Triple(2160, 60.0, "av01.0.13M.08"), Triple(1080, 59.94, "hvc1.1.6.L123.B0"), Triple(1080, 30.0, "avc1.640028"),
                Triple(1080, 30.0, "vp09.00.41.08"), Triple(720, 30.0, "avc1.64001f"), Triple(480, 30.0, "avc1.64001f"),
            ).mapIndexed { i, (height, rate, codecs) ->
                StreamQuality(StreamCodecs.heightLabel(height, rate), "https://cdn.example.com/$i.m3u8", null, 24_000_000L / (i + 1), height * 16 / 9, height, codecs, rate)
            }
            PickedVideo(stream(emptyList()).let { it.copy(info = it.info.copy(qualities = StreamCodecs.distinctLabels(kinds))) }, others = 0, playing = 2)
        },
        "newvideomany" to { PickedVideo(stream(listOf(4320, 2160, 1440, 1080, 720, 480, 360, 240)), others = 0, playing = null) },
        "newvideochecking" to { PickedVideo(ProbeState.Probing, others = 1, playing = null) },
        "newvideoerror" to { PickedVideo(ProbeState.HttpError(403), others = 0, playing = null) },
        "newvideohave" to {
            val saved = SampleData.downloads().first { it.status == DownloadStatus.COMPLETED }.copy(totalBytes = 286_000_000, completedAt = now.minusSeconds(86_400))
            PickedVideo(stream(listOf(1080, 720, 480)), others = 0, playing = 1, existing = saved)
        },
        "refused" to {
            Column {
                RefusedContent(StreamRefusal.LIVE, others = 0, onOthers = {}, onPasteLink = {}, onLookAgain = {})
                RefusedContent(StreamRefusal.PROTECTED, others = 2, onOthers = {}, onPasteLink = {}, onLookAgain = {})
            }
        },
        "signs" to {
            val saves = stringResource(R.string.browser_video_one)
            val running = pluralStringResource(R.plurals.nav_running, 2, 2)
            Column(verticalArrangement = Arrangement.spacedBy(24.dp), modifier = Modifier.padding(24.dp)) {
                listOf(
                    null,
                    NavFabAction(R.drawable.ic_videocam, stringResource(R.string.checking_video), busy = true) {},
                    NavFabAction(R.drawable.ic_download, saves) {},
                    NavFabAction(R.drawable.ic_download, saves, count = 4) {},
                    NavFabAction(R.drawable.ic_download, saves, count = 24) {},
                    NavFabAction(R.drawable.ic_videocam, stringResource(R.string.video_refused), alert = true) {},
                ).forEach { fab ->
                    FloatingNavBar(
                        destinations = listOf(
                            NavDestination(1, R.drawable.ic_download, stringResource(R.string.nav_downloads), count = 2, countLabel = running),
                            NavDestination(2, R.drawable.ic_public, stringResource(R.string.nav_browser)),
                            NavDestination(3, R.drawable.ic_folder, stringResource(R.string.nav_files)),
                        ),
                        selected = 2, onSelect = {}, onNewDownload = {}, fab = fab,
                    )
                }
                val started = object : SnackbarData {
                    override val visuals = StartedVisuals(1, stringResource(R.string.browser_download_started), stringResource(R.string.browser_download_view))
                    override fun performAction() = Unit
                    override fun dismiss() = Unit
                }
                StartedSnackbar(started, null)
                StartedSnackbar(started, SampleData.downloads().first { it.status == DownloadStatus.DOWNLOADING })
                StartedSnackbar(started, SampleData.downloads().first { it.status == DownloadStatus.COMPLETED })
            }
        },
        "newstream" to {
            val stream = stream(listOf(1080, 720, 480))
            NewDownloadContent(
                NewDownloadUiState(link = stream.info.manifestUrl, probe = stream, fileName = "master.mp4", folder = "Download", options = optionsOf(stream)),
                onEvent = {}, showPasteChip = false, onPasteLink = {}, onPasteHash = {}, onPickFolder = {}, onLater = {}, freeBytes = 45_000_000_000,
            )
        },
        "videos" to {
            VideoSheetContent(
                videos = SampleVideos.videos, title = "Example Films", details = SampleVideos.details, playback = Playback(active = SampleVideos.videos[1].id, played = true),
                refreshing = false, loadPicture = { SampleVideos.picture(it) }, onChoose = {}, onRefresh = {},
            )
        },
        "videosselect" to {
            VideoSheetContent(
                videos = SampleVideos.videos, title = "Example Films", details = SampleVideos.details, playback = Playback(), refreshing = false,
                loadPicture = { SampleVideos.picture(it) }, onChoose = {}, onRefresh = {},
                selection = VideoSelection(ids = SampleVideos.videos.take(2).map { it.id }.toSet(), maxHeight = 720, failed = setOf(SampleVideos.videos[0].id)),
                have = setOf(SampleVideos.videos[2].id),
            )
        },
        "suggestions" to {
            val visited = listOf("Ridge walks in autumn" to "https://ridge.example.com/autumn", "Weather on the ridge" to "https://weather.example.org/ridge")
                .map { (title, url) -> HistoryEntry(url, title, url.substringAfter("//").substringBefore('/'), now) }
            Column {
                listOf("ridge", "ridge.example.com", "").forEach { typed ->
                    SuggestionList(
                        AddressSuggestions.of(typed, "https://example.com/", visited.take(1), visited), SearchEngine.DUCKDUCKGO, copiedLink = true,
                        onGo = {}, onOpen = {}, onCopiedLink = {}, onLeave = {}, modifier = Modifier.height(320.dp),
                    )
                }
            }
        },
        "browsermenu" to {
            Column(Modifier.width(280.dp)) {
                BrowserMenuContent(BrowserUiState(url = "https://example.com/", videos = SampleVideos.videos, adBlock = true, adsBlocked = 12, canReopen = true, desktop = true, bookmarked = true), BrowserActions(), {}, {}, {})
            }
        },
        "videoquality" to {
            ChoiceDialog(
                title = stringResource(R.string.settings_video_quality), body = stringResource(R.string.settings_video_quality_body),
                options = VideoQuality.entries, current = VideoQuality.PLAYING, name = { videoQualityName(it) }, onSelect = {}, onDismiss = {},
            )
        },
        "addtorrent" to { AddTorrentContent(AddTorrentUiState(phase = TorrentPhase.Ready(SampleTorrents.meta), name = SampleTorrents.meta.name), onEvent = {}, onPickFolder = {}, onLater = {}) },
        "torrentnames" to {
            // Names as torrents have them: long, without spaces, alike but for a few letters.
            val files = longNames
            AddTorrentContent(
                AddTorrentUiState(
                    phase = TorrentPhase.Ready(SampleTorrents.meta.copy(name = "The Example Show Season 1 (2010) 1080p WEB x264-GROUP", files = files)), name = "The Example Show",
                    priorities = mapOf(1 to FilePriority.HIGH, 2 to FilePriority.SKIP), folder = "Download/Films",
                ),
                onEvent = {}, onPickFolder = {}, onLater = {},
            )
        },
        "torrentnamesdetails" to {
            val files = longNames.mapIndexed { i, f -> f.copy(priority = listOf(FilePriority.NORMAL, FilePriority.HIGH, FilePriority.LOW, FilePriority.SKIP)[i % 4], downloadedBytes = if (i % 4 == 3) 0 else f.sizeBytes / (i % 3 + 1)) }
            val list = rememberTorrentFileList(files, "The Example Show Season 1 (2010) 1080p WEB x264-GROUP", "names").also { l -> LaunchedEffect(Unit) { listOf("Extras", "Extras/Deep").forEach(l::toggle) } }
            val scroll = rememberLazyListState()
            LazyColumn(state = scroll, contentPadding = PaddingValues(horizontal = 16.dp), modifier = Modifier.torrentFilesCard(scroll, 16.dp)) {
                torrentFiles(list, editable = true, onPriority = { _, _ -> }, onFolderPriority = { _, _ -> }, onOpenFile = {}, onAddWebLink = {}, webLinked = setOf(0, 1))
            }
        },
        "mismatch" to { MismatchPanel(HashCheck(expected = "9f86d081884c7d65", computed = "60303ae22b998861"), quarantined = true, onEvent = {}) },
    ) + SettingsPage.entries.associate<SettingsPage, String, @Composable () -> Unit> { page ->
        "settings-${page.name.lowercase()}" to {
            SettingsScreen(state = SettingsUiState.Ready(AppSettings(statsEnabled = true, speedLimitOn = true)), appInfo = PreviewAppInfo, onEvent = {}, onBack = {}, onPickFolder = {}, page = page)
        }
    }

    private val openPage = BrowserUiState(url = "https://www.example.com/downloads/latest", title = "Example downloads", tabId = 1, tabCount = 3, canGoBack = true)

    /** Where the WebView would be. */
    @Composable
    private fun PageStandIn(modifier: Modifier) = Box(modifier.background(Color.White))

    private val longNames = listOf("Earthfall", "The.Man.From.Mars", "Alone_in_the_Night", "War.of.the.World").mapIndexed { i, title ->
        TorrentFile(i, "The.Example.Show.S01E0${i + 1}.$title.1080p.WEB.x264-GROUP.mkv", 1_120_000_000L + i * 30_000_000)
    } + listOf(
        TorrentFile(4, "Extras/Behind the scenes of the example show, part one (2010).mp4", 310_000_000),
        TorrentFile(5, "Extras/Deep/averyveryverylongnamewithoutanyspaceordotthatcannotbreakanywhereatallbutmust.bin", 2_000_000),
        TorrentFile(6, "Extras/Deep/قصة طويلة جدًا عن المريخ.srt", 42_000),
    )

    private fun stream(heights: List<Int>, subtitles: Boolean = false) = ProbeState.Stream(
        StreamInfo(
            manifestUrl = "https://cdn.example.com/video/8f2c1/master.m3u8?token=eyJhbGciOi",
            qualities = heights.map { StreamQuality("${it}p", "https://cdn.example.com/$it.m3u8", null, it * it * 4L, it * 16 / 9, it) },
            durationSec = 754.0, container = StreamContainer.FRAGMENTED_MP4, audioOnly = false, fileName = "master.mp4",
            subtitles = if (subtitles) listOf(SubtitleTrack("English", "en", "https://cdn.example.com/en.vtt", false)) else emptyList(),
        ),
    )

    private fun optionsOf(stream: ProbeState.Stream) =
        VideoOptions.of(listOf(KnownSource(stream.info.manifestUrl, BrowserSession(null, null), ProbeOutcome.Stream(stream.info))))

    @Composable
    private fun PickedVideo(probe: ProbeState, others: Int, playing: Int?, existing: Download? = null) {
        val options = (probe as? ProbeState.Stream)?.let(::optionsOf).orEmpty()
        NewDownloadContent(
            NewDownloadUiState(
                link = "https://cdn.example.com/video/8f2c1/master.m3u8?token=eyJhbGciOi", probe = probe, fileName = "Walking the ridge at sunrise.mp4", folder = "Download",
                video = BrowserSession.VideoCard("Walking the ridge at sunrise", "example.com", null, 754.0), picture = SampleVideos.picture("a"),
                others = others, options = options, playing = playing?.let(options::getOrNull), qualityIndex = playing ?: 0, subtitleIndex = if (others > 1) 0 else -1,
                existing = existing,
            ),
            onEvent = {}, showPasteChip = false, onPasteLink = {}, onPasteHash = {}, onPickFolder = {}, onLater = {}, freeBytes = 45_000_000_000,
        )
    }

    @Test
    fun everyScreenReadsInItsLanguage() {
        val inEnglish = englishOnly()
        var direction = LayoutDirection.Ltr
        compose.setContent {
            direction = LocalLayoutDirection.current
            PreviewTheme { CompositionLocalProvider(LocalThumbnails provides DrawnThumbnails) { key(name) { screens[name]?.invoke() } } }
        }
        val wrong = mutableListOf<String>()
        screens.keys.forEach { screen ->
            name = screen
            compose.waitForIdle()
            val nodes = compose.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes()
            save(screen)
            val said = nodes.flatMap { it.said() }
            assertTrue("$screen shows nothing", said.isNotEmpty())
            wrong += said.filter { it in inEnglish }.map { "$screen, in English: $it" }
            wrong += nodes.filter { it.cutOff() }.map { "$screen, cut off: ${it.said()}" }
        }
        assertEquals(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr, direction)
        assertEquals("", wrong.distinct().joinToString("\n"))
    }

    private fun SemanticsNode.said(): List<String> =
        config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    /** A control's words end in "…" for want of room. Names of files and sites may. */
    private fun SemanticsNode.cutOff(): Boolean {
        val get = config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return false
        val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        get(results)
        val layout = results.firstOrNull() ?: return false
        val control = generateSequence(parent) { it.parent }.take(3).any { SemanticsActions.OnClick in it.config && it.config.getOrNull(SemanticsProperties.Role) != null }
        val short = layout.layoutInput.text.length < 40
        val clipped = layout.lineCount == 1 && layout.multiParagraph.maxIntrinsicWidth > size.width + 1f
        return control && short && (clipped || (0 until layout.lineCount).any(layout::isLineEllipsized))
    }

    /** The English texts that this language says otherwise. */
    private fun englishOnly(): Set<String> {
        val app = RuntimeEnvironment.getApplication()
        val english = app.createConfigurationContext(
            android.content.res.Configuration(app.resources.configuration).apply { setLocale(java.util.Locale.ENGLISH) },
        ).resources
        val pairs = R.string::class.java.fields.map { it.getInt(null) }.map { english.getString(it) to app.getString(it) }
        val theirs = pairs.map { it.second }.toSet()
        return pairs.map { it.first }.filter { it !in theirs && it !in folderNames && '%' !in it }.toSet()
    }

    /** Folders on the phone and in the sample torrent, which are called that in every language. */
    private val folderNames = setOf("Download", "Subtitles")

    private fun save(screen: String) {
        val folder = System.getenv("TAILRACE_SCREENS") ?: return
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        File(folder).mkdirs()
        File(folder, "$language-${fontScale}x-$screen.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    init {
        // Before the rule opens the activity.
        RuntimeEnvironment.setQualifiers("+$language")
        RuntimeEnvironment.setFontScale(fontScale)
        // Settings asks whether every folder can be written to, which needs a storage to ask about.
        ShadowEnvironment.addExternalDir("storage")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, text at {1}")
        fun cases(): List<Array<Any>> = listOf(
            arrayOf("en", 1f),
            arrayOf("ar", 1f),
            arrayOf("de", 1f),
            arrayOf("es", 1f),
            arrayOf("fr", 1f),
            arrayOf("pt-rBR", 1f),
            arrayOf("de", 1.5f),
            arrayOf("ar", 1.5f),
        )
    }
}

/** A picture for every finished photo and video: hills under the sky. */
private object DrawnThumbnails : Thumbnails {
    private val picture = ImageBitmap(96, 96).also {
        val canvas = ComposeCanvas(it)
        canvas.drawRect(0f, 0f, 96f, 96f, Paint().apply { color = Color(0xFF8FC3EE) })
        canvas.drawCircle(Offset(26f, 100f), 46f, Paint().apply { color = Color(0xFF3E6B4F) })
        canvas.drawCircle(Offset(76f, 104f), 38f, Paint().apply { color = Color(0xFF27503A) })
    }

    override fun ready(file: ThumbnailOf, px: Int) = picture

    override suspend fun load(context: Context, file: ThumbnailOf, px: Int) = picture
}
