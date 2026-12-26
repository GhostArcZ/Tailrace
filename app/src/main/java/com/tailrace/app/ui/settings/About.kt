package com.tailrace.app.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.annotation.RawRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.tailrace.app.BuildConfig
import com.tailrace.app.R
import com.tailrace.app.ui.components.AdaptiveSheet
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.components.ScreenPreviews
import com.tailrace.app.ui.components.SectionHeader
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.groupPosition
import com.tailrace.app.ui.theme.Spacing

/** What the About section shows and copies. Read once in [SettingsRoute]; previews pass their own. */
@Immutable
data class AppInfo(
    val versionName: String,
    val versionCode: Long,
    /** Null when no WebView provider is installed and enabled: the Browser tab can't work then. */
    val webViewVersion: String?,
    val webViewPackage: String?,
    val androidRelease: String,
    val sdkInt: Int,
    val device: String,
) {
    /** The text "Copy" puts on the clipboard, for a bug report. English on purpose: it is read by the developer. */
    fun details(): String = buildString {
        appendLine("Tailrace $versionName ($versionCode)")
        appendLine("Android $androidRelease (API $sdkInt)")
        appendLine("Device: $device")
        append("WebView: ").append(webViewVersion?.let { "$it ($webViewPackage)" } ?: "not available")
    }

    companion object {
        fun current(): AppInfo {
            // Throws on some devices while the provider is being updated; no version is shown then.
            val webView = runCatching { WebView.getCurrentWebViewPackage() }.getOrNull()
            return AppInfo(
                versionName = BuildConfig.VERSION_NAME,
                versionCode = BuildConfig.VERSION_CODE.toLong(),
                webViewVersion = webView?.versionName,
                webViewPackage = webView?.packageName,
                androidRelease = Build.VERSION.RELEASE,
                sdkInt = Build.VERSION.SDK_INT,
                device = deviceName(Build.MANUFACTURER, Build.MODEL),
            )
        }

        /** "Google Pixel 8", not "Google Google Pixel 8": many models already start with the maker. */
        fun deviceName(manufacturer: String, model: String): String =
            if (model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer $model".trim()
    }
}

@Composable
internal fun AboutSection(info: AppInfo, onCopyDetails: () -> Unit) {
    val context = LocalContext.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var showLicenses by rememberSaveable { mutableStateOf(false) }

    SectionHeader(stringResource(R.string.settings_section_about))
    GroupedColumn(Modifier.padding(horizontal = Dimens.ScreenGutter)) {
        GroupedItem(GroupPosition.First, onClick = onCopyDetails) {
            AboutRow(
                // Laid out as wide as the other rows' icons, so all titles line up; drawn larger.
                leading = {
                    Box(Modifier.size(Dimens.Icon), contentAlignment = Alignment.Center) {
                        AppIcon(Modifier.requiredSize(AppIconSize))
                    }
                },
                title = stringResource(R.string.app_name),
                body = stringResource(R.string.settings_about_version, info.versionName, info.versionCode.toString()),
                trailing = {
                    Icon(
                        painterResource(R.drawable.ic_content_copy),
                        contentDescription = stringResource(R.string.settings_about_copy),
                        tint = muted,
                    )
                },
            )
        }
        val webViewPackage = info.webViewPackage
        GroupedItem(
            GroupPosition.Middle,
            onClick = webViewPackage?.let { pkg -> { openStorePage(context, pkg) } },
        ) {
            AboutRow(
                leading = { Icon(painterResource(R.drawable.ic_public), contentDescription = null, tint = muted) },
                title = stringResource(R.string.settings_about_webview),
                body = info.webViewVersion?.let { stringResource(R.string.settings_about_webview_body, it) }
                    ?: stringResource(R.string.settings_about_webview_missing),
                trailing = if (webViewPackage != null) {
                    { Icon(painterResource(R.drawable.ic_open_in_new), contentDescription = null, tint = muted) }
                } else {
                    null
                },
            )
        }
        GroupedItem(GroupPosition.Last, onClick = { showLicenses = true }) {
            AboutRow(
                leading = { Icon(painterResource(R.drawable.ic_description), contentDescription = null, tint = muted) },
                title = stringResource(R.string.settings_about_licenses),
                body = stringResource(R.string.settings_about_licenses_body),
                trailing = { Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = muted) },
            )
        }
    }
    Text(
        stringResource(R.string.settings_about_copyright),
        style = MaterialTheme.typography.bodySmall,
        color = muted,
        modifier = Modifier.padding(horizontal = Spacing.xxl, vertical = Spacing.l),
    )

    if (showLicenses) LicensesSheet(onDismiss = { showLicenses = false })
}

@Composable
private fun AboutRow(
    leading: @Composable () -> Unit,
    title: String,
    body: String,
    trailing: (@Composable () -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(Spacing.l),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
        leading()
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing?.invoke()
    }
}

private val AppIconSize = 40.dp

/**
 * The launcher icon, drawn from its parts: painterResource can't load an adaptive icon. A launcher
 * shows only the middle 72 of the foreground's 108 dp, so the foreground is drawn 1.5 times larger
 * than the circle and clipped by it.
 */
@Composable
private fun AppIcon(modifier: Modifier = Modifier) {
    Box(modifier.clip(CircleShape), contentAlignment = Alignment.Center) {
        for (layer in listOf(R.drawable.ic_launcher_background, R.drawable.ic_launcher_foreground)) {
            Image(
                painterResource(layer),
                contentDescription = null,
                modifier = Modifier.requiredSize(AppIconSize * 1.5f),
            )
        }
    }
}

/** The WebView provider's store page, where it can be updated; the web page when there is no store app. */
private fun openStorePage(context: Context, packageName: String) {
    val links = listOf("market://details?id=$packageName", "https://play.google.com/store/apps/details?id=$packageName")
    for (link in links) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, link.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: ActivityNotFoundException) {
            // Try the next one.
        }
    }
}

// region Open-source licenses

internal enum class License(val title: String, @RawRes val text: Int) {
    APACHE_2_0("Apache License 2.0", R.raw.license_apache_2_0),
    MIT_BOUNCY_CASTLE("MIT License", R.raw.license_bouncy_castle),
    MIT_LIBTORRENT4J("MIT License", R.raw.license_libtorrent4j),
    BSD_LIBTORRENT("BSD 3-Clause License", R.raw.license_libtorrent),
    OFL_GOOGLE_SANS_FLEX("SIL Open Font License 1.1", R.raw.license_ofl_google_sans_flex),
    OFL_ROBOTO_MONO("SIL Open Font License 1.1", R.raw.license_ofl_roboto_mono),
    MPL_2_0_PUBLIC_SUFFIX("Mozilla Public License 2.0", R.raw.notice_public_suffix_list),
}

internal data class OpenSourceComponent(val name: String, val authors: String, val license: License)

/**
 * Everything in the release build that isn't Tailrace's own, grouped by project. Checked against
 * `./gradlew :app:dependencies --configuration releaseRuntimeClasspath`: keep it in step when a
 * dependency is added. Library names stay in English, as their projects name them.
 */
internal val OpenSourceComponents = listOf(
    OpenSourceComponent("AndroidX and Jetpack Compose", "The Android Open Source Project", License.APACHE_2_0),
    OpenSourceComponent("Material Components for Android", "Google LLC", License.APACHE_2_0),
    OpenSourceComponent("Dagger and Hilt", "The Dagger Authors", License.APACHE_2_0),
    OpenSourceComponent("Kotlin and kotlinx", "JetBrains s.r.o. and Kotlin contributors", License.APACHE_2_0),
    OpenSourceComponent("OkHttp and Okio", "Square, Inc.", License.APACHE_2_0),
    OpenSourceComponent("Public Suffix List (bundled with OkHttp)", "The Public Suffix List contributors", License.MPL_2_0_PUBLIC_SUFFIX),
    OpenSourceComponent("Bouncy Castle", "The Legion of the Bouncy Castle Inc.", License.MIT_BOUNCY_CASTLE),
    OpenSourceComponent("libtorrent4j", "FrostWire and contributors", License.MIT_LIBTORRENT4J),
    OpenSourceComponent("libtorrent (Rasterbar)", "Arvid Norberg and contributors", License.BSD_LIBTORRENT),
    // Guava ListenableFuture, Error Prone annotations, JSR 305, JSpecify, JetBrains annotations, javax.inject, Jakarta Inject.
    OpenSourceComponent("Annotation libraries", "Guava, Error Prone, JSR 305, JSpecify, JetBrains and others", License.APACHE_2_0),
    OpenSourceComponent("Google Sans Flex", "The Google Sans Flex Authors", License.OFL_GOOGLE_SANS_FLEX),
    OpenSourceComponent("Roboto Mono", "The Roboto Mono Project Authors", License.OFL_ROBOTO_MONO),
    OpenSourceComponent("Material Symbols", "Google LLC", License.APACHE_2_0),
)

@Composable
private fun LicensesSheet(onDismiss: () -> Unit) {
    AdaptiveSheet(onDismissRequest = onDismiss) {
        LicensesContent()
    }
}

/** The list of components; tapping one shows its license text in place, and Back returns to the list. */
@Composable
internal fun LicensesContent(modifier: Modifier = Modifier) {
    var openIndex by rememberSaveable { mutableIntStateOf(-1) }
    val open = OpenSourceComponents.getOrNull(openIndex)
    BackHandler(enabled = open != null) { openIndex = -1 }

    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + Spacing.xxl
    if (open == null) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = bottom),
        ) {
            Text(
                stringResource(R.string.licenses_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier
                    .padding(horizontal = Spacing.xxl)
                    .semantics { heading() },
            )
            Text(
                stringResource(R.string.licenses_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = Spacing.xxl, end = Spacing.xxl, top = Spacing.s, bottom = Spacing.l),
            )
            GroupedColumn(Modifier.padding(horizontal = Dimens.ScreenGutter)) {
                OpenSourceComponents.forEachIndexed { index, component ->
                    GroupedItem(groupPosition(index, OpenSourceComponents.size), onClick = { openIndex = index }) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(Spacing.l),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.l),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(component.name, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "${component.authors} · ${component.license.title}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(
                                painterResource(R.drawable.ic_chevron_right),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    } else {
        LicenseText(open, onBack = { openIndex = -1 }, bottom = bottom, modifier = modifier)
    }
}

@Composable
private fun LicenseText(component: OpenSourceComponent, onBack: () -> Unit, bottom: Dp, modifier: Modifier) {
    val resources = LocalResources.current
    val text by produceState<String?>(initialValue = null, key1 = component.license) {
        value = withContext(Dispatchers.IO) {
            reflowLicense(resources.openRawResource(component.license.text).bufferedReader().use { it.readText() })
        }
    }
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.action_back))
            }
            Column(Modifier.padding(end = Spacing.l)) {
                Text(
                    component.name,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Text(component.license.title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val body = text
        if (body == null) {
            Box(Modifier.fillMaxWidth().padding(Spacing.xxl), contentAlignment = Alignment.Center) {
                com.tailrace.app.ui.components.AppLoadingIndicator()
            }
        } else {
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(start = Spacing.xxl, end = Spacing.xxl, top = Spacing.m, bottom = bottom),
            )
        }
    }
}

/**
 * License files are hard-wrapped near 80 columns, which a phone wraps again mid-line. A line that
 * runs close to the file's usual width was wrapped, so it is joined with the next one; a shorter line
 * (a heading, the end of a paragraph) keeps its break, and so does a separator of dashes, which
 * can be as long as a wrapped line. Blank lines stay.
 */
internal fun reflowLicense(text: String): String {
    val lines = text.lines().map { it.trim() }
    val lengths = lines.filter { it.isNotEmpty() }.map { it.length }.sorted()
    if (lengths.isEmpty()) return ""
    val usual = lengths[(lengths.size * 9 / 10).coerceAtMost(lengths.size - 1)]
    val wrapped = usual * 4 / 5
    val out = StringBuilder()
    var previous = ""
    for (line in lines) {
        when {
            line.isEmpty() -> if (previous.isNotEmpty()) out.append("\n\n")
            previous.isEmpty() -> out.append(line)
            previous.length >= wrapped && previous.isProse() && line.isProse() -> out.append(' ').append(line)
            else -> out.append('\n').append(line)
        }
        previous = line
    }
    return out.toString().trim()
}

private fun String.isProse() = any { it.isLetterOrDigit() }

// endregion

internal val PreviewAppInfo = AppInfo(
    versionName = "0.9.0",
    versionCode = 42,
    webViewVersion = "131.0.6778.39",
    webViewPackage = "com.google.android.webview",
    androidRelease = "15",
    sdkInt = 35,
    device = "Google Pixel 8",
)

@ScreenPreviews
@Composable
private fun LicensesPreview() {
    PreviewTheme {
        Box(Modifier.background(MaterialTheme.colorScheme.surface)) { LicensesContent() }
    }
}
