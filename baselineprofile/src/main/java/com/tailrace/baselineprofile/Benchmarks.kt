package com.tailrace.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * How long the app takes to open and how smoothly it scrolls, on a connected phone:
 * `./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest`. Compare runs on the same
 * phone only. On an emulator add
 * `-Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.suppressErrors=EMULATOR`:
 * its times say nothing about a phone, only which of two versions does more work.
 */
@RunWith(AndroidJUnit4::class)
class Benchmarks {
    @get:Rule
    val rule = MacrobenchmarkRule()

    /** A cold start as the app is right after it is installed: compiled by its baseline profile. */
    @Test
    fun openWithProfile() = open(CompilationMode.Partial(BaselineProfileMode.UseIfAvailable))

    /** A cold start with nothing compiled ahead: what the profile saves. */
    @Test
    fun openWithoutProfile() = open(CompilationMode.None())

    private fun open(mode: CompilationMode) = rule.measureRepeated(
        packageName = PACKAGE,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = mode,
        startupMode = StartupMode.COLD,
        iterations = ITERATIONS,
        setupBlock = { pressHome() },
    ) { startActivityAndWait() }

    /** The Downloads list with downloads running in it. */
    @Test
    fun scrollDownloads() {
        SlowServer().use { server ->
            var added = false
            rule.measureRepeated(
                packageName = PACKAGE,
                metrics = listOf(FrameTimingMetric()),
                iterations = ITERATIONS,
                setupBlock = {
                    if (!added) {
                        openApp()
                        addDownloads(server, DOWNLOADS)
                        added = true
                    }
                    openApp()
                },
            ) { flingList(times = 2) }
        }
    }

    @Test
    fun scrollSettings() = rule.measureRepeated(
        packageName = PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        iterations = ITERATIONS,
        setupBlock = { openApp() },
    ) {
        openSettings()
        flingList()
        device.findObject(By.text("Torrents"))?.click()
        device.waitForIdle()
        flingList()
        device.pressBack()
        device.waitForIdle()
        device.pressBack()
    }

    private companion object {
        const val ITERATIONS = 10
        const val DOWNLOADS = 30
    }
}
