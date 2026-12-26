package com.tailrace.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class AppInfoTest {
    private val info = AppInfo(
        versionName = "0.9.0",
        versionCode = 42,
        webViewVersion = "131.0.6778.39",
        webViewPackage = "com.google.android.webview",
        androidRelease = "15",
        sdkInt = 35,
        device = "Google Pixel 8",
    )

    @Test
    fun copiedDetailsNameTheAppAndroidDeviceAndWebView() {
        assertEquals(
            """
            Tailrace 0.9.0 (42)
            Android 15 (API 35)
            Device: Google Pixel 8
            WebView: 131.0.6778.39 (com.google.android.webview)
            """.trimIndent(),
            info.details(),
        )
    }

    @Test
    fun copiedDetailsSayWhenThereIsNoWebView() {
        val details = info.copy(webViewVersion = null, webViewPackage = null).details()
        assertEquals("WebView: not available", details.lines().last())
    }

    @Test
    fun theMakerIsNotRepeatedWhenTheModelAlreadyNamesIt() {
        assertEquals("Google Pixel 8", AppInfo.deviceName("Google", "Pixel 8"))
        assertEquals("samsung SM-S911B", AppInfo.deviceName("samsung", "SM-S911B"))
        assertEquals("OnePlus CPH2449", AppInfo.deviceName("OnePlus", "CPH2449"))
        assertEquals("Google sdk_gphone64_x86_64", AppInfo.deviceName("Google", "sdk_gphone64_x86_64"))
        assertEquals("Google Pixel 8", AppInfo.deviceName("google", "Google Pixel 8"))
    }

    @Test
    fun aHardWrappedLicenseBecomesParagraphsAndKeepsItsHeadings() {
        val text = listOf(
            "------------------------------------------------------------",
            "SIL OPEN FONT LICENSE Version 1.1",
            "------------------------------------------------------------",
            "",
            "PREAMBLE",
            "The goals of the Open Font License (OFL) are to stimulate worldwide",
            "development of collaborative font projects, to support the font creation",
            "with others.",
            "",
            "",
            "   1. Definitions.",
            "",
            "      \"License\" shall mean the terms and conditions for use, reproduction,",
            "      and distribution.",
        ).joinToString("\r\n")
        assertEquals(
            listOf(
                "------------------------------------------------------------",
                "SIL OPEN FONT LICENSE Version 1.1",
                "------------------------------------------------------------",
                "",
                "PREAMBLE",
                "The goals of the Open Font License (OFL) are to stimulate worldwide development of collaborative " +
                    "font projects, to support the font creation with others.",
                "",
                "1. Definitions.",
                "",
                "\"License\" shall mean the terms and conditions for use, reproduction, and distribution.",
            ).joinToString("\n"),
            reflowLicense(text),
        )
    }
}
