package com.tailrace.app.ui.settings

import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import com.tailrace.app.R
import com.tailrace.app.engine.android.AllFilesAccess
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.groupPosition
import kotlinx.coroutines.delay

/** A setting the search finds, by its title or by what is said about it; [page] null: the proxy's sheet. */
internal data class FoundSetting(@param:StringRes val title: Int, @param:StringRes val body: Int?, val page: SettingsPage?)

/** Every setting there is to find. One that only shows while another is on isn't listed: that other one is. */
internal val SearchableSettings: List<FoundSetting> = buildList {
    fun page(page: SettingsPage, vararg settings: Pair<Int, Int?>) = settings.forEach { (title, body) -> add(FoundSetting(title, body, page)) }
    page(
        SettingsPage.SAVING,
        R.string.settings_default_folder to null,
        R.string.settings_organize to R.string.settings_organize_body,
        R.string.settings_open_when_done to R.string.settings_open_when_done_body,
        R.string.settings_extract_zips to R.string.settings_extract_zips_body,
        R.string.settings_auto_verify to R.string.settings_auto_verify_body,
    )
    page(
        SettingsPage.SPEED,
        R.string.settings_max_simultaneous to null,
        R.string.settings_default_connections to null,
        R.string.settings_speed_format to R.string.settings_speed_format_body,
        R.string.settings_speed_limit to R.string.settings_speed_limit_off_body,
    )
    page(
        SettingsPage.WHEN,
        R.string.settings_download_hours to R.string.settings_download_hours_off_body,
        R.string.settings_wifi_only to R.string.settings_wifi_only_body,
        R.string.settings_charging_only to R.string.settings_charging_only_body,
        R.string.settings_min_battery to R.string.settings_min_battery_body,
        R.string.settings_start_shared to R.string.settings_start_shared_body,
    )
    page(
        SettingsPage.BROWSER,
        R.string.settings_video_quality to R.string.settings_video_quality_body,
        R.string.settings_adblock to R.string.settings_adblock_body,
        R.string.settings_adblock_server to null,
        R.string.settings_search_engine to null,
    )
    if (AllFilesAccess.applies) page(SettingsPage.TORRENTS, R.string.settings_all_files to R.string.settings_all_files_off)
    page(
        SettingsPage.TORRENTS,
        R.string.settings_vpn_only to R.string.settings_vpn_only_body,
        R.string.settings_seed to R.string.settings_seed_body,
        R.string.settings_upload_limit to R.string.settings_upload_limit_body,
        R.string.settings_encryption to R.string.settings_encryption_body,
    )
    add(FoundSetting(R.string.settings_proxy, R.string.proxy_off_body, page = null))
    page(
        SettingsPage.LOOK,
        R.string.settings_wallpaper_colors to R.string.settings_wallpaper_colors_body,
        R.string.settings_theme to null,
        R.string.settings_language to null,
    )
    page(
        SettingsPage.DATA,
        R.string.stats_title to R.string.settings_stats_body,
        R.string.backup_export to R.string.backup_export_body,
        R.string.auto_backup to null,
        R.string.backup_import to R.string.backup_import_body,
    )
}

@Composable
internal fun SettingsSearchField(query: TextFieldState, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    TextField(
        state = query,
        modifier = modifier.fillMaxWidth(),
        placeholder = { Text(stringResource(R.string.settings_search), maxLines = 1) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
        trailingIcon = if (query.text.isNotEmpty()) {
            { IconButton(onClick = { query.clearText() }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.settings_search_clear)) } }
        } else {
            null
        },
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = scheme.surfaceContainerHigh,
            unfocusedContainerColor = scheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
internal fun SearchResults(asked: String, modifier: Modifier, onOpen: (FoundSetting) -> Unit) {
    // Each word on its own, so "wifi only" and "only wi-fi" both find it; hyphens and accents aside.
    val words = asked.split(' ').map(::searchable).filter { it.isNotEmpty() }
    val found = SearchableSettings.filter { setting ->
        val text = searchable(
            listOfNotNull(stringResource(setting.title), setting.body?.let { stringResource(it) }, setting.page?.let { stringResource(it.title) }).joinToString(" "),
        )
        words.isNotEmpty() && words.all { it in text }
    }
    if (found.isEmpty()) {
        Text(
            stringResource(R.string.settings_search_none, asked),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.padding(Spacing.l),
        )
        return
    }
    GroupedColumn(modifier) {
        found.forEachIndexed { index, setting ->
            GroupedItem(groupPosition(index, found.size), onClick = { onOpen(setting) }) {
                LinkSetting(setting.page?.icon ?: R.drawable.ic_proxy, stringResource(setting.title), setting.page?.let { stringResource(it.title) })
            }
        }
    }
}

/** [text] as the search compares it: no capitals, accents, hyphens or spaces between words that belong together. */
internal fun searchable(text: String): String =
    java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD).lowercase().filter { it.isLetterOrDigit() || it == ' ' }

/** The title of the setting the search found, on the page it opened; null otherwise. */
internal val LocalSoughtSetting = compositionLocalOf<String?> { null }

/** Scrolls the row of the setting that was searched for into view, and lights it up for a moment. */
internal fun Modifier.litWhenSought(title: String): Modifier = composed {
    if (LocalSoughtSetting.current != title) return@composed this
    val inView = remember { BringIntoViewRequester() }
    val light = remember { Animatable(0f) }
    // Once: not again when coming back to the page or turning the phone.
    var shown by rememberSaveable { mutableStateOf(false) }
    val color = MaterialTheme.colorScheme.primary
    LaunchedEffect(Unit) {
        if (shown) return@LaunchedEffect
        inView.bringIntoView()
        light.animateTo(SOUGHT_ALPHA, tween(SOUGHT_FADE_MS))
        delay(SOUGHT_STAY_MS)
        light.animateTo(0f, tween(SOUGHT_FADE_MS))
        shown = true
    }
    bringIntoViewRequester(inView).drawBehind { drawRect(color, alpha = light.value) }
}

private const val SOUGHT_ALPHA = 0.16f
private const val SOUGHT_FADE_MS = 300
private const val SOUGHT_STAY_MS = 1_200L
