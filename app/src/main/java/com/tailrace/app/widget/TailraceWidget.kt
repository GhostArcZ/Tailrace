package com.tailrace.app.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.tailrace.app.MainActivity
import com.tailrace.app.R
import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.engine.DownloadEngine
import com.tailrace.app.engine.DownloadStore
import com.tailrace.app.ui.navigation.StartAction
import com.tailrace.app.util.Formatters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import java.util.Locale

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetEntryPoint {
    fun store(): DownloadStore

    fun engine(): DownloadEngine

    fun settings(): SettingsRepository
}

private fun Context.widgetEntry() = EntryPointAccessors.fromApplication(applicationContext, WidgetEntryPoint::class.java)

/** One running download as the widget shows it. */
data class WidgetRow(val name: String, val progress: Float?, val detail: String)

/** What the widget shows: up to [TailraceWidget.MAX_ROWS] running downloads, plus waiting, seeding and paused counts. */
data class WidgetContent(val rows: List<WidgetRow>, val totalRunning: Int, val waiting: Int, val seeding: Int = 0, val paused: Int = 0) {
    val active: Boolean get() = rows.isNotEmpty()
}

/**
 * The home-screen widget: the downloads running now with their progress, "Pause all" and
 * "Resume all", a + for a new download, and a tap anywhere else opens the list. The app refreshes
 * it as progress moves ([WidgetUpdater]); in between it shows the last state.
 */
class TailraceWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val loadedAt = refreshes.value
        val first = load(context)
        provideContent {
            // Glance keeps this running for a while after each update, and doesn't start over for the
            // next one: what is shown has to be read again in here, or it would stay at [first].
            val asked by refreshes.collectAsState()
            val content by produceState(first, asked) { if (asked != loadedAt) value = load(context) }
            GlanceTheme { WidgetBody(context, content) }
        }
    }

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        val sample = WidgetContent(
            rows = listOf(
                WidgetRow("ubuntu-26.04-desktop.iso", 0.64f, "64% · 18.4 MB/s"),
                WidgetRow("mountain-trail-4k.mp4", 0.28f, "28% · 6.2 MB/s"),
            ),
            totalRunning = 2,
            waiting = 1,
        )
        provideContent {
            GlanceTheme { WidgetBody(context, sample) }
        }
    }

    private suspend fun load(context: Context): WidgetContent {
        val entry = context.widgetEntry()
        val list = entry.store().all()
        val live = entry.engine().live.value
        val speedFormat = entry.settings().settings.first().speedFormat
        val locale = context.resources.configuration.locales.get(0) ?: Locale.getDefault()
        val running = list.filter { it.status.isTransferring }
        val rows = running.take(MAX_ROWS).map { d ->
            val stats = live[d.id]
            val done = maxOf(d.downloadedBytes, stats?.downloadedBytes ?: 0)
            val total = stats?.totalBytes ?: d.totalBytes
            val speed = stats?.bytesPerSecond ?: 0
            val ratio = total?.takeIf { it > 0 }?.let { (done.toFloat() / it).coerceIn(0f, 1f) }
            WidgetRow(
                name = d.fileName,
                progress = ratio,
                detail = listOfNotNull(
                    ratio?.let { "${Formatters.percent(it)}%" },
                    speed.takeIf { it > 0 }?.let { Formatters.speed(it, locale = locale, format = speedFormat) },
                ).joinToString(" · "),
            )
        }
        val waiting = list.count { it.status == DownloadStatus.QUEUED || it.status.isWaitingForCondition }
        val seeding = list.count { it.status == DownloadStatus.SEEDING }
        return WidgetContent(rows, running.size, waiting, seeding, paused = pausedIn(list))
    }

    companion object {
        const val MAX_ROWS = 3

        /** Counts the times the widgets were to show what changed. */
        private val refreshes = MutableStateFlow(0)

        /** What "Resume all" would start (see [DownloadEngine.resumeAll]). */
        fun pausedIn(list: List<DownloadEntity>): Int = list.count { it.status == DownloadStatus.PAUSED && !it.hasOnlySharingLeft }

        /** Whether one is on a home screen; null until asked. Kept in step by [TailraceWidgetReceiver]. */
        @Volatile
        internal var placed: Boolean? = null

        /** Asks the system once: each question goes to another process, and the answer rarely changes. */
        fun isPlaced(context: Context): Boolean = placed ?: runCatching {
            AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, TailraceWidgetReceiver::class.java)).isNotEmpty()
        }.getOrDefault(true).also { placed = it }

        /** Redraws every placed widget. A failure (no widget host, a launcher that went away) is not the caller's problem. */
        suspend fun refresh(context: Context) {
            refreshes.update { it + 1 }
            try {
                TailraceWidget().updateAll(context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Nothing to do: the next change tries again.
            }
        }

        /** Registers generated Glance previews for the Android 15+ widget picker. */
        suspend fun publishPreviews(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
            try {
                GlanceAppWidgetManager(context).setWidgetPreviews(TailraceWidgetReceiver::class)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Non-critical: launchers fall back to the static preview layout.
            }
        }
    }
}

@Composable
private fun WidgetBody(context: Context, content: WidgetContent) {
    val size = LocalSize.current
    val visibleLimit = when {
        size.height < 170.dp -> 1
        size.height < 230.dp -> 2
        else -> TailraceWidget.MAX_ROWS
    }
    val visibleRows = content.rows.take(visibleLimit)
    val overflow = (content.totalRunning - visibleRows.size).coerceAtLeast(0)
    val open = actionStartActivity(Intent(context, MainActivity::class.java).setAction(StartAction.DOWNLOADS.action))
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(24.dp)
            .padding(14.dp)
            .clickable(open),
    ) {
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                context.getString(R.string.app_name),
                style = TextStyle(fontWeight = FontWeight.Bold, fontSize = 16.sp, color = GlanceTheme.colors.onSurface),
                modifier = GlanceModifier.defaultWeight(),
            )
            Box(
                modifier = GlanceModifier
                    .size(44.dp)
                    .background(GlanceTheme.colors.primary)
                    .cornerRadius(22.dp)
                    .clickable(actionStartActivity(Intent(context, MainActivity::class.java).setAction(StartAction.NEW_DOWNLOAD.action))),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    ImageProvider(R.drawable.ic_add),
                    contentDescription = context.getString(R.string.shortcut_new_download),
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.onPrimary),
                    modifier = GlanceModifier.size(22.dp),
                )
            }
        }
        Spacer(GlanceModifier.height(6.dp))
        if (!content.active) {
            Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        content.waiting > 0 -> context.resources.getQuantityString(R.plurals.widget_waiting, content.waiting, content.waiting)
                        content.paused > 0 -> context.resources.getQuantityString(R.plurals.widget_paused, content.paused, content.paused)
                        content.seeding > 0 -> context.resources.getQuantityString(R.plurals.widget_seeding, content.seeding, content.seeding)
                        else -> context.getString(R.string.widget_idle)
                    },
                    style = TextStyle(fontSize = 14.sp, color = GlanceTheme.colors.onSurfaceVariant),
                    modifier = GlanceModifier.defaultWeight(),
                )
                if (content.paused > 0) {
                    WidgetButton(context.getString(R.string.resume_all), actionRunCallback<ResumeAllAction>())
                }
            }
            return@Column
        }
        visibleRows.forEach { row ->
            Text(row.name, maxLines = 1, style = TextStyle(fontSize = 14.sp, color = GlanceTheme.colors.onSurface))
            Spacer(GlanceModifier.height(4.dp))
            if (row.progress != null) {
                LinearProgressIndicator(
                    progress = row.progress,
                    modifier = GlanceModifier.fillMaxWidth().height(6.dp),
                    color = GlanceTheme.colors.primary,
                    backgroundColor = GlanceTheme.colors.secondaryContainer,
                )
            } else {
                LinearProgressIndicator(
                    modifier = GlanceModifier.fillMaxWidth().height(6.dp),
                    color = GlanceTheme.colors.primary,
                    backgroundColor = GlanceTheme.colors.secondaryContainer,
                )
            }
            if (row.detail.isNotEmpty()) {
                Text(row.detail, style = TextStyle(fontSize = 12.sp, color = GlanceTheme.colors.onSurfaceVariant))
            }
            Spacer(GlanceModifier.height(6.dp))
        }
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (overflow > 0) {
                Text(
                    context.resources.getQuantityString(R.plurals.widget_more, overflow, overflow),
                    style = TextStyle(fontSize = 12.sp, color = GlanceTheme.colors.onSurfaceVariant),
                    modifier = GlanceModifier.defaultWeight(),
                )
            } else {
                Spacer(GlanceModifier.defaultWeight())
            }
            // Beside "Pause all" only where both fit.
            if (content.paused > 0 && size.width >= BOTH_BUTTONS_WIDTH) {
                WidgetButton(context.getString(R.string.resume_all), actionRunCallback<ResumeAllAction>())
            }
            WidgetButton(context.getString(R.string.pause_all), actionRunCallback<PauseAllAction>())
        }
    }
}

private val BOTH_BUTTONS_WIDTH = 270.dp

@Composable
private fun WidgetButton(label: String, action: Action) {
    Box(
        modifier = GlanceModifier
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .cornerRadius(16.dp)
            .clickable(action),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp, color = GlanceTheme.colors.primary))
    }
}

/** "Pause all": every download that is running or about to. */
class PauseAllAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        context.widgetEntry().engine().pauseAll()
        TailraceWidget.refresh(context)
    }
}

/** "Resume all": every paused download goes on, first in line first. */
class ResumeAllAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        context.widgetEntry().engine().resumeAll()
        TailraceWidget.refresh(context)
    }
}

class TailraceWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TailraceWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        TailraceWidget.placed = true
        super.onUpdate(context, appWidgetManager, appWidgetIds)
    }

    /** The last one was taken off. */
    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        TailraceWidget.placed = false
    }
}

