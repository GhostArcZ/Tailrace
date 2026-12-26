package com.tailrace.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * What a user does first, recorded as the app's baseline profile. The code these run is compiled
 * ahead of time when the app is installed, instead of interpreted on the first runs. Record it
 * again whenever these screens change: `./gradlew :app:generateReleaseBaselineProfile` with one
 * device connected. A step that isn't found fails the recording, so that no screen quietly goes missing.
 */
// Opening first, while there are no downloads.
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    /** Opening alone: also laid out at the front of the app's code (the startup profile). */
    @Test
    fun firstOpen() = rule.collect(packageName = PACKAGE, maxIterations = ROUNDS, stableIterations = SAME_ROUNDS, includeInStartupProfile = true) {
        pressHome()
        openApp()
    }

    /** Downloads running in the list, Details, New download, Files, the Browser and Settings. */
    @Test
    fun lookAround() = SlowServer(bytesPerSecond = TRICKLE).use { server ->
        // Once: the walk passes every screen, and nothing on the way repeats.
        rule.collect(packageName = PACKAGE, maxIterations = 1, stableIterations = 1) {
            pressHome()
            openApp()
            addDownloads(server, DOWNLOADS)
            flingList()
            tap(By.textStartsWith("file-"))
            waitFor(By.text("Speed, last minute"))
            flingList()
            device.pressBack()
            tap(By.desc("New download"))
            waitFor(By.text("Link"))
            device.pressBack()
            device.waitForIdle()
            // The keyboard went first.
            if (device.hasObject(By.text("Link"))) device.pressBack()
            tap(By.desc("Files"))
            tap(By.desc("Browser"))
            tap(By.desc("Downloads"))
            waitFor(By.desc("More options"))
            openSettings()
            flingList()
            tap(By.text("Speed and connections"))
            flingList()
            device.pressBack()
            device.waitForIdle()
            device.pressBack()
            waitFor(By.desc("More options"))
        }
    }

    private companion object {
        const val DOWNLOADS = 3

        /** For each connection: what is recorded is the drawing, and an emulator's one core must keep up with it. */
        const val TRICKLE = 8 shl 10

        /** Each round compiles the whole app first, minutes on an emulator without hardware help. */
        const val ROUNDS = 3
        const val SAME_ROUNDS = 2
    }
}
