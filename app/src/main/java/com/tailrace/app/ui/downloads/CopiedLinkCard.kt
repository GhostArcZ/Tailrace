package com.tailrace.app.ui.downloads

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import com.tailrace.app.R
import com.tailrace.app.ui.components.MessageAndButtons
import com.tailrace.app.ui.components.lastShown
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.shape
import com.tailrace.app.util.ClipboardLinks
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A link copied in another app, ready to download. What it is isn't known: it is only read by [onDownload]. */
class CopiedLink(val onDownload: () -> Unit, val onDismiss: () -> Unit)

/**
 * The copied link, while there is one that hasn't been downloaded or put away here. Only the
 * clip's description is looked at; its text is read when the button is tapped, and handed to [onLink].
 */
@Composable
internal fun rememberCopiedLink(onLink: (String) -> Unit): CopiedLink? {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentOnLink by rememberUpdatedState(onLink)
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    // Android shows the clipboard only to the app in front, so it is looked at again each time this one is.
    val inFront = LocalWindowInfo.current.isWindowFocused
    var changes by remember { mutableIntStateOf(0) }
    DisposableEffect(context) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val listener = ClipboardManager.OnPrimaryClipChangedListener { changes++ }
        clipboard?.addPrimaryClipChangedListener(listener)
        onDispose { clipboard?.removePrimaryClipChangedListener(listener) }
    }
    var copiedAt by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(inFront, changes) {
        // Behind a sheet or the notifications it stays as it was, instead of coming and going.
        if (!inFront) return@LaunchedEffect
        // Android looks into a fresh copy in the background: its answer may come a moment later.
        repeat(LOOKS) {
            copiedAt = ClipboardLinks.copiedLinkAt(context)?.takeIf { it != prefs.getLong(DONE_WITH, 0) }
            if (copiedAt != null) return@LaunchedEffect
            delay(LOOK_AGAIN_MS)
        }
    }
    val at = copiedAt ?: return null

    fun done() {
        prefs.edit { putLong(DONE_WITH, at) }
        copiedAt = null
    }
    return remember(at) {
        CopiedLink(
            onDownload = {
                scope.launch {
                    val text = ClipboardLinks.readText(context)
                    done()
                    text?.let { currentOnLink(it) }
                }
            },
            onDismiss = ::done,
        )
    }
}

private const val PREFS = "copied_link"
private const val DONE_WITH = "done_with"
private const val LOOKS = 3

/** The buttons may take this much of the card before they go under its words. */
private const val BUTTONS_SHARE = 0.65f
private const val LOOK_AGAIN_MS = 600L

/** "Copied link", with the button that downloads it. */
@Composable
internal fun CopiedLinkCard(link: CopiedLink?, modifier: Modifier = Modifier) {
    // Keeps showing while it animates out.
    val last = lastShown(link)
    AnimatedVisibility(
        visible = link != null,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier,
    ) {
        val shown = last ?: return@AnimatedVisibility
        val scheme = MaterialTheme.colorScheme
        Surface(
            shape = GroupPosition.Single.shape(),
            color = scheme.secondaryContainer,
            contentColor = scheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = Dimens.ScreenGutter).padding(top = Spacing.m),
        ) {
            MessageAndButtons(
                modifier = Modifier.fillMaxWidth().padding(start = Spacing.l, end = Spacing.s, top = Spacing.s, bottom = Spacing.s),
                share = BUTTONS_SHARE,
                message = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        Icon(painterResource(R.drawable.ic_link), contentDescription = null)
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.copied_link), style = MaterialTheme.typography.titleSmallEmphasized)
                            Text(stringResource(R.string.copied_link_body), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                },
            ) {
                IconButton(onClick = shown.onDismiss) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.copied_link_dismiss)) }
                Button(onClick = shown.onDownload) { Text(stringResource(R.string.copied_link_download), maxLines = 1, softWrap = false) }
            }
        }
    }
}
