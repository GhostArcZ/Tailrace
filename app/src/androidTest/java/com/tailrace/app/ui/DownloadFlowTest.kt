package com.tailrace.app.ui

import android.Manifest
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.tailrace.app.MainActivity
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import javax.inject.Inject

/** Adding, pausing and resuming a download through the real screens, against fake data. */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
class DownloadFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    // Otherwise the first download stops for the notification explanation.
    @get:Rule(order = 1)
    val notifications: GrantPermissionRule = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    } else {
        GrantPermissionRule.grant()
    }

    @get:Rule(order = 2)
    val compose = createAndroidComposeRule<MainActivity>()

    @Inject lateinit var repository: FakeDownloadRepository

    @Before
    fun setUp() {
        hilt.inject()
    }

    @Test
    fun addingALinkStartsADownload() {
        compose.onNodeWithContentDescription("New download").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("https://example.com/files/photos-2026.zip")

        // The link is checked after a short pause in typing; then the file name appears.
        compose.waitUntilExactlyOneExists(hasText("photos-2026.zip"), TIMEOUT_MS)
        compose.waitUntilExactlyOneExists(hasText("Download now") and isEnabled(), TIMEOUT_MS)
        // The action bar stays pinned at the bottom of the sheet even while the keyboard is up.
        compose.onNodeWithText("Download now").performClick()

        compose.waitUntilExactlyOneExists(hasContentDescription("Pause photos-2026.zip"), TIMEOUT_MS)
        val added = repository.downloads.value.single()
        assertEquals("photos-2026.zip", added.fileName)
        assertEquals(DownloadStatus.DOWNLOADING, added.status)
    }

    @Test
    fun aWebPageIsSaidToBeOneAndOpensInTheBrowser() {
        compose.onNodeWithContentDescription("New download").performClick()
        // Nothing answers on this port: the Browser has only the address to show.
        compose.onNode(hasSetTextAction()).performTextInput("http://127.0.0.1:1/watch.html")

        compose.waitUntilExactlyOneExists(hasText("This is a web page, not a file.", substring = true), TIMEOUT_MS)
        compose.onNodeWithText("Open in Browser").performScrollTo().performClick()

        compose.waitUntilDoesNotExist(hasText("Open in Browser"), TIMEOUT_MS)
        compose.waitUntilAtLeastOneExists(hasText("127.0.0.1", substring = true), TIMEOUT_MS)
        assertEquals("nothing is downloaded", 0, repository.downloads.value.size)
    }

    @Test
    fun pauseAndResumeFromTheList() {
        repository.add(running(id = 7, name = "dataset.tar"))

        compose.waitUntilExactlyOneExists(hasContentDescription("Pause dataset.tar"), TIMEOUT_MS)
        compose.onNodeWithContentDescription("Pause dataset.tar").performClick()
        compose.waitUntilExactlyOneExists(hasContentDescription("Resume dataset.tar"), TIMEOUT_MS)
        assertEquals(DownloadStatus.PAUSED, repository.status(7))

        compose.onNodeWithContentDescription("Resume dataset.tar").performClick()
        compose.waitUntilExactlyOneExists(hasContentDescription("Pause dataset.tar"), TIMEOUT_MS)
        assertEquals(DownloadStatus.DOWNLOADING, repository.status(7))
    }

    @Test
    fun pauseAndResumeFromDetails() {
        repository.add(running(id = 9, name = "ubuntu.iso"))

        compose.waitUntilExactlyOneExists(hasText("ubuntu.iso"), TIMEOUT_MS)
        compose.onNodeWithText("ubuntu.iso").performClick()

        compose.waitUntilExactlyOneExists(hasText("Pause"), TIMEOUT_MS)
        compose.onNodeWithText("Pause").performClick()
        compose.waitUntilExactlyOneExists(hasText("Resume"), TIMEOUT_MS)
        assertEquals(DownloadStatus.PAUSED, repository.status(9))

        compose.onNodeWithText("Resume").performClick()
        compose.waitUntilExactlyOneExists(hasText("Pause"), TIMEOUT_MS)
        assertEquals(DownloadStatus.DOWNLOADING, repository.status(9))
    }

    private val inDialog = hasAnyAncestor(isDialog())

    @Test
    fun swipingARowAsksBeforeDeletingAndCancelKeepsIt() {
        repository.add(running(id = 4, name = "notes.pdf"))
        compose.waitUntilExactlyOneExists(hasText("notes.pdf"), TIMEOUT_MS)

        // Twice: a swiped row must come back every time, not stay swiped away.
        repeat(2) {
            compose.onNodeWithText("notes.pdf").performTouchInput { swipeLeft() }
            compose.waitUntilExactlyOneExists(hasText("Delete download?"), TIMEOUT_MS)
            assertEquals("nothing is deleted before the answer", DownloadStatus.DOWNLOADING, repository.status(4))

            compose.onNode(hasText("Cancel") and inDialog).performClick()
            compose.waitUntilDoesNotExist(hasText("Delete download?"), TIMEOUT_MS)
            compose.onNodeWithText("notes.pdf").assertExists()
            assertEquals(DownloadStatus.DOWNLOADING, repository.status(4))
        }
    }

    @Test
    fun confirmingTheSwipeDeletesTheDownload() {
        repository.add(running(id = 4, name = "notes.pdf"))
        compose.waitUntilExactlyOneExists(hasText("notes.pdf"), TIMEOUT_MS)

        compose.onNodeWithText("notes.pdf").performTouchInput { swipeLeft() }
        compose.waitUntilExactlyOneExists(hasText("Delete download?"), TIMEOUT_MS)
        // Unfinished: no saved file, so nothing to keep.
        compose.onNodeWithText("Keep the", substring = true).assertDoesNotExist()
        compose.onNode(hasText("Delete") and inDialog and hasClickAction()).performClick()

        compose.waitUntil(TIMEOUT_MS) { repository.status(4) == null }
        compose.waitUntilExactlyOneExists(hasText("Deleted 1 download"), TIMEOUT_MS)
        assertEquals(false, repository.lastDeleteKeptFiles)
    }

    @Test
    fun swipingAFinishedRowDeletesItsFileUnlessKeepIsTicked() {
        repository.add(finished(id = 5, name = "keep.pdf"))
        repository.add(finished(id = 6, name = "gone.pdf"))
        compose.waitUntilExactlyOneExists(hasText("gone.pdf"), TIMEOUT_MS)

        compose.onNodeWithText("keep.pdf").performTouchInput { swipeLeft() }
        compose.waitUntilExactlyOneExists(hasText("Delete download?"), TIMEOUT_MS)
        compose.onNodeWithText("Keep the file on my device").performClick()
        compose.onNode(hasText("Delete") and inDialog and hasClickAction()).performClick()
        compose.waitUntil(TIMEOUT_MS) { repository.status(5) == null }
        assertEquals("ticked: the file stays", true, repository.lastDeleteKeptFiles)

        compose.onNodeWithText("gone.pdf").performTouchInput { swipeLeft() }
        compose.waitUntilExactlyOneExists(hasText("Delete download?"), TIMEOUT_MS)
        compose.onNode(hasText("Delete") and inDialog and hasClickAction()).performClick()
        compose.waitUntil(TIMEOUT_MS) { repository.status(6) == null }
        assertEquals("not ticked: the file goes too", false, repository.lastDeleteKeptFiles)
    }

    @Test
    fun aScheduledDownloadCanBeStartedNow() {
        repository.add(running(id = 5, name = "later.iso").copy(status = DownloadStatus.SCHEDULED, scheduledAt = Instant.now().plusSeconds(3600)))

        compose.waitUntilExactlyOneExists(hasContentDescription("Start later.iso now"), TIMEOUT_MS)
        compose.onNodeWithContentDescription("Start later.iso now").performClick()
        compose.waitUntilExactlyOneExists(hasContentDescription("Pause later.iso"), TIMEOUT_MS)
        assertEquals(DownloadStatus.DOWNLOADING, repository.status(5))
    }

    @Test
    fun cancelAsksFirst() {
        repository.add(running(id = 3, name = "big.iso"))
        compose.waitUntilExactlyOneExists(hasText("big.iso"), TIMEOUT_MS)
        compose.onNodeWithText("big.iso").performClick()

        compose.waitUntilExactlyOneExists(hasText("Cancel"), TIMEOUT_MS)
        compose.onNodeWithText("Cancel").performClick()
        compose.waitUntilExactlyOneExists(hasText("Cancel this download?"), TIMEOUT_MS)
        compose.onNodeWithText("Keep download").performClick()
        compose.waitUntilDoesNotExist(hasText("Cancel this download?"), TIMEOUT_MS)
        assertEquals(DownloadStatus.DOWNLOADING, repository.status(3))

        compose.onNodeWithText("Cancel").performClick()
        compose.waitUntilExactlyOneExists(hasText("Cancel download"), TIMEOUT_MS)
        compose.onNodeWithText("Cancel download").performClick()
        compose.waitUntil(TIMEOUT_MS) { repository.status(3) == null }
    }

    @Test
    fun longPressingTheSourceLinkCopiesIt() {
        val download = running(id = 6, name = "done.zip").copy(status = DownloadStatus.COMPLETED)
        repository.add(download)
        compose.waitUntilExactlyOneExists(hasText("done.zip"), TIMEOUT_MS)
        compose.onNodeWithText("done.zip").performClick()

        // The whole link shows once its row is opened.
        compose.waitUntilExactlyOneExists(hasText("Link"), TIMEOUT_MS)
        compose.onNodeWithText("Link").performScrollTo().performClick()
        compose.waitUntilExactlyOneExists(hasText(download.url), TIMEOUT_MS)
        compose.onNodeWithText(download.url).performScrollTo().performTouchInput { longClick() }
        val clipboard = compose.activity.getSystemService(ClipboardManager::class.java)
        // Android 13+ shows its own "copied" overlay, which takes focus, and an app without
        // focus may not read the clipboard. Read it with the shell's permission instead.
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.adoptShellPermissionIdentity()
        try {
            compose.waitUntil(TIMEOUT_MS) {
                clipboard.primaryClip?.getItemAt(0)?.text?.toString() == download.url
            }
        } finally {
            automation.dropShellPermissionIdentity()
        }
    }

    @Test
    fun selectSeveralAndDeleteThemAtOnce() {
        repository.add(running(id = 11, name = "a.zip"))
        repository.add(running(id = 12, name = "b.zip"))
        repository.add(running(id = 13, name = "c.zip"))
        compose.waitUntilExactlyOneExists(hasText("c.zip"), TIMEOUT_MS)

        // Long press starts selecting; a tap adds another row.
        compose.onNodeWithText("a.zip").performTouchInput { longClick() }
        compose.waitUntilExactlyOneExists(hasText("1 selected"), TIMEOUT_MS)
        compose.onNodeWithText("b.zip").performClick()
        compose.waitUntilExactlyOneExists(hasText("2 selected"), TIMEOUT_MS)

        // Back leaves selecting without deleting anything.
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntilDoesNotExist(hasText("2 selected"), TIMEOUT_MS)
        assertEquals(3, repository.downloads.value.size)

        compose.onNodeWithText("a.zip").performTouchInput { longClick() }
        compose.waitUntilExactlyOneExists(hasText("1 selected"), TIMEOUT_MS)
        compose.onNodeWithContentDescription("Select all").performClick()
        compose.waitUntilExactlyOneExists(hasText("3 selected"), TIMEOUT_MS)
        compose.onNodeWithContentDescription("Delete selected").performClick()
        compose.waitUntilExactlyOneExists(hasText("Delete 3 downloads?"), TIMEOUT_MS)
        compose.onNodeWithText("Delete").performClick()

        compose.waitUntil(TIMEOUT_MS) { repository.downloads.value.isEmpty() }
        compose.waitUntilExactlyOneExists(hasText("Deleted 3 downloads"), TIMEOUT_MS)
    }

    /** What tapping Cancel in a download's notification delivers to the app. */
    private fun cancelFromNotification(id: Long) {
        compose.activityRule.scenario.onActivity { activity ->
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(
                activity,
                Intent(activity, MainActivity::class.java)
                    .setAction(MainActivity.ACTION_CONFIRM_CANCEL)
                    .putExtra(MainActivity.EXTRA_DOWNLOAD_ID, id),
            )
        }
    }

    @Test
    fun cancelFromTheNotificationAsksInTheApp() {
        repository.add(running(id = 21, name = "movie.mkv"))
        compose.waitUntilExactlyOneExists(hasText("movie.mkv"), TIMEOUT_MS)

        cancelFromNotification(21)
        compose.waitUntilExactlyOneExists(hasText("Cancel this download?"), TIMEOUT_MS)
        compose.onNodeWithText("Keep download").performClick()
        compose.waitUntilDoesNotExist(hasText("Cancel this download?"), TIMEOUT_MS)
        assertEquals(DownloadStatus.DOWNLOADING, repository.status(21))

        cancelFromNotification(21)
        compose.waitUntilExactlyOneExists(hasText("Cancel download"), TIMEOUT_MS)
        compose.onNodeWithText("Cancel download").performClick()
        compose.waitUntil(TIMEOUT_MS) { repository.status(21) == null }
    }

    @Test
    fun aStaleCancelNotificationNeverTouchesAFinishedFile() {
        repository.add(running(id = 22, name = "done.mkv").copy(status = DownloadStatus.COMPLETED))
        compose.waitUntilExactlyOneExists(hasText("done.mkv"), TIMEOUT_MS)

        cancelFromNotification(22)
        compose.waitForIdle()
        compose.onNodeWithText("Cancel this download?").assertDoesNotExist()
        assertEquals(DownloadStatus.COMPLETED, repository.status(22))
    }

    @Test
    fun selectSeveralFilesInTheFilesTabAndDeleteThem() {
        listOf(31L to "one.pdf", 32L to "two.pdf", 33L to "three.pdf").forEach { (id, name) ->
            repository.add(running(id, name).copy(status = DownloadStatus.COMPLETED, completedAt = Instant.now()))
        }
        compose.onNodeWithContentDescription("Files").performClick()
        compose.waitUntilExactlyOneExists(hasText("three.pdf"), TIMEOUT_MS)

        // To the end of the list, where the bottom padding lifts the last row clear of the floating
        // navigation: scrolling "into view" would leave it under the bar, where a press hits the bar.
        compose.onNodeWithText("three.pdf").performTouchInput { swipeUp() }
        compose.waitForIdle()
        compose.onNodeWithText("one.pdf").performTouchInput { longClick() }
        compose.waitUntilExactlyOneExists(hasText("1 selected"), TIMEOUT_MS)
        compose.onNodeWithText("two.pdf").performClick()
        compose.waitUntilExactlyOneExists(hasText("2 selected"), TIMEOUT_MS)

        // Back leaves selecting, and stays on Files.
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntilDoesNotExist(hasText("2 selected"), TIMEOUT_MS)
        compose.onNodeWithText("three.pdf").assertExists()
        assertEquals(3, repository.downloads.value.size)

        compose.onNodeWithText("one.pdf").performTouchInput { longClick() }
        compose.waitUntilExactlyOneExists(hasText("1 selected"), TIMEOUT_MS)
        compose.onNodeWithContentDescription("Select all").performClick()
        compose.waitUntilExactlyOneExists(hasText("3 selected"), TIMEOUT_MS)
        compose.onNodeWithContentDescription("Delete selected").performClick()
        compose.waitUntilExactlyOneExists(hasText("Delete 3 downloads?"), TIMEOUT_MS)
        // The saved files are deleted unless "Keep" is ticked.
        compose.onNodeWithText("Delete").performClick()

        compose.waitUntil(TIMEOUT_MS) { repository.downloads.value.isEmpty() }
        compose.waitUntilExactlyOneExists(hasText("Deleted 3 downloads"), TIMEOUT_MS)
    }

    @Test
    fun keepingFilesFromTheFilesTabLeavesThemOnTheDevice() {
        listOf(41L to "keep1.pdf", 42L to "keep2.pdf").forEach { (id, name) ->
            repository.add(running(id, name).copy(status = DownloadStatus.COMPLETED, completedAt = Instant.now()))
        }
        compose.onNodeWithContentDescription("Files").performClick()
        compose.waitUntilExactlyOneExists(hasText("keep2.pdf"), TIMEOUT_MS)
        compose.onNodeWithText("keep1.pdf").performTouchInput { longClick() }
        compose.waitUntilExactlyOneExists(hasText("1 selected"), TIMEOUT_MS)
        compose.onNodeWithContentDescription("Select all").performClick()
        compose.waitUntilExactlyOneExists(hasText("2 selected"), TIMEOUT_MS)
        compose.onNodeWithContentDescription("Delete selected").performClick()
        compose.waitUntilExactlyOneExists(hasText("Delete 2 downloads?"), TIMEOUT_MS)
        // Ticked: the downloads go from Tailrace, the files stay.
        compose.onNodeWithText("Keep the saved files on my device").performClick()
        compose.onNodeWithText("Delete").performClick()

        compose.waitUntil(TIMEOUT_MS) { repository.downloads.value.isEmpty() }
        compose.waitUntilExactlyOneExists(hasText("Removed 2 downloads"), TIMEOUT_MS)
        assertEquals(true, repository.lastDeleteKeptFiles)
    }

    private fun finished(id: Long, name: String) =
        running(id, name).copy(status = DownloadStatus.COMPLETED, completedAt = Instant.now(), fileLocation = "content://downloads/saved/$id")

    private fun running(id: Long, name: String) = Download(
        id = id,
        url = "https://example.com/$name",
        fileName = name,
        category = FileCategory.ARCHIVE,
        status = DownloadStatus.DOWNLOADING,
        totalBytes = 100_000_000,
        downloadedBytes = 40_000_000,
        bytesPerSecond = 2_000_000,
        etaSeconds = 30,
        connections = 4,
        resumable = true,
        createdAt = Instant.now(),
        startedAt = Instant.now(),
    )

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
