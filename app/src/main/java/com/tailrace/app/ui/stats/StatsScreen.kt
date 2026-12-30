package com.tailrace.app.ui.stats

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tailrace.app.R
import com.tailrace.app.ui.components.AppLoadingIndicator
import com.tailrace.app.ui.components.AppSnackbar
import com.tailrace.app.ui.components.EmptyState
import com.tailrace.app.ui.components.SectionHeader
import com.tailrace.app.ui.components.currentLocale
import com.tailrace.app.ui.components.inLanguage
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch

@Composable
fun StatsRoute(onBack: () -> Unit, viewModel: StatsViewModel = hiltViewModel()) {
    val stats by viewModel.state.collectAsStateWithLifecycle()
    StatsScreen(stats, onBack, onDelete = viewModel::delete, onUndoDelete = viewModel::undoDelete)
}

/** What was downloaded: in all, its standouts, week by week, and from which sites. */
@Composable
fun StatsScreen(stats: Statistics?, onBack: () -> Unit, onDelete: () -> Unit = {}, onUndoDelete: () -> Unit = {}) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var confirming by rememberSaveable { mutableStateOf(false) }
    val deletedMessage = stringResource(R.string.stats_deleted)
    val undoLabel = stringResource(R.string.action_undo)
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbar) { AppSnackbar(it) } },
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.stats_title), modifier = Modifier.semantics { heading() }) },
                subtitle = { Text(if (stats != null) sinceText(stats.since) else "") },
                navigationIcon = {
                    IconButton(onClick = onBack, shapes = IconButtonDefaults.shapes()) {
                        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.action_back))
                    }
                },
                actions = {
                    if (stats != null && !stats.isEmpty) {
                        IconButton(onClick = { confirming = true }, shapes = IconButtonDefaults.shapes()) {
                            Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.stats_delete))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()), contentAlignment = Alignment.TopCenter) {
            when {
                stats == null -> {
                    val loading = stringResource(R.string.loading)
                    AppLoadingIndicator(
                        modifier = Modifier.padding(Spacing.xxl * 2).semantics { contentDescription = loading },
                    )
                }
                stats.isEmpty -> EmptyState(
                    icon = R.drawable.ic_speed,
                    title = stringResource(if (stats.since != null) R.string.stats_empty_since_title else R.string.stats_empty_title),
                    body = if (stats.since != null) {
                        stringResource(R.string.stats_empty_since_body, dateText(stats.since))
                    } else {
                        stringResource(R.string.stats_empty_body)
                    },
                )
                else -> StatsContent(stats)
            }
        }
    }
    if (confirming) {
        DeleteStatsDialog(
            onConfirm = {
                confirming = false
                onDelete()
                scope.launch {
                    if (snackbar.showSnackbar(deletedMessage, undoLabel, withDismissAction = true) == SnackbarResult.ActionPerformed) onUndoDelete()
                }
            },
            onDismiss = { confirming = false },
        )
    }
}

@Composable
private fun sinceText(since: Instant?): String =
    if (since == null) stringResource(R.string.stats_all_time) else stringResource(R.string.stats_since, dateText(since))

@Composable
private fun dateText(at: Instant): String =
    at.atZone(ZoneId.systemDefault()).toLocalDate().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).inLanguage(currentLocale()))

/** "Delete statistics?": what goes (the numbers) and what stays (every download and file). */
@Composable
private fun DeleteStatsDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null) },
        title = { Text(stringResource(R.string.stats_delete_title)) },
        text = { Text(stringResource(R.string.stats_delete_body)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                shapes = ButtonDefaults.shapes(),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.stats_delete_confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun StatsContent(stats: Statistics) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = Dimens.MaxContentWidth)
            .verticalScroll(rememberScrollState())
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(bottom = Spacing.xxl * 2)
            .testTag(STATS_TAG),
        verticalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        SummaryCard(stats, Modifier.padding(horizontal = Dimens.ScreenGutter))
        if (stats.adsBlocked > 0L) {
            AdsBlockedCard(stats.adsBlocked, Modifier.padding(horizontal = Dimens.ScreenGutter))
        }
        StandoutTiles(stats, Modifier.padding(horizontal = Dimens.ScreenGutter))
        SectionHeader(stringResource(R.string.stats_weeks))
        WeeklyChart(stats.weeks, Modifier.padding(horizontal = Dimens.ScreenGutter))
        if (stats.sites.isNotEmpty()) {
            SectionHeader(stringResource(R.string.stats_sites))
            SiteList(stats.sites, Modifier.padding(horizontal = Dimens.ScreenGutter))
        }
    }
}

internal const val STATS_TAG = "stats"
