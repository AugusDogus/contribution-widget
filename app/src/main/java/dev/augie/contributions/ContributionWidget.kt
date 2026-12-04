package dev.augie.contributions

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.RemoteViews
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class ContributionWidget : AppWidgetProvider() {

    override fun onEnabled(context: Context) = Refresh.schedule(context)

    override fun onDisabled(context: Context) = Refresh.cancel(context)

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        Refresh.schedule(context)
        Refresh.now(context)
        render(context, manager, ids)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        render(context, manager, intArrayOf(id))

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_REFRESH -> {
                val zone = intent.getIntExtra(EXTRA_ZONE, -1)
                Refresh.now(context, if (zone in TapZones.IDS.indices) TapZones.center(zone) else TapPoint.CENTER)
            }
            // "Today" moved: redraw from cache, then catch up.
            Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED -> {
                renderAll(context)
                Refresh.now(context)
            }
            else -> super.onReceive(context, intent)
        }
    }

    companion object {
        private const val ACTION_REFRESH = "dev.augie.contributions.REFRESH"
        private const val EXTRA_ZONE = "zone"
        private val STALE_AFTER: Duration = Duration.ofHours(2)

        /** Below this the grid would shrink to specks under a header, so stats move beside it. */
        private const val STACK_MIN_HEIGHT_DP = 140

        private enum class Shape { Row, Stacked }

        fun renderAll(context: Context, scene: Scene = Scene.Rest) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, ContributionWidget::class.java))
            render(context, manager, ids, scene)
        }

        private fun render(context: Context, manager: AppWidgetManager, ids: IntArray, scene: Scene = Scene.Rest) {
            if (ids.isEmpty()) return
            val store = Store(context)
            val history = store.history()
            val status = store.status()
            val now = ZonedDateTime.now(ZoneId.systemDefault())
            for (id in ids) manager.updateAppWidget(id, views(context, manager, id, history, status, now, scene))
        }

        private fun views(
            context: Context,
            manager: AppWidgetManager,
            id: Int,
            history: History,
            status: SyncStatus,
            now: ZonedDateTime,
            scene: Scene,
        ): RemoteViews {
            val res = context.resources
            val density = res.displayMetrics.density
            val today = now.toLocalDate()

            // Portrait size: launchers report min width and max height for it.
            val options = manager.getAppWidgetOptions(id)
            val widthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).takeIf { it > 0 } ?: 300
            val heightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).takeIf { it > 0 } ?: 100
            val shape = if (heightDp < STACK_MIN_HEIGHT_DP) Shape.Row else Shape.Stacked
            val views = RemoteViews(
                context.packageName,
                when (shape) {
                    Shape.Row -> R.layout.widget_row
                    Shape.Stacked -> R.layout.widget
                },
            )

            val notice = notice(status, history, now.toInstant(), shape)
            // A row has no spare line, so with data on screen its notice takes today's second line.
            val foldNotice = shape == Shape.Row && history.earliest != null
            if (history.earliest == null) {
                views.setTextViewText(R.id.streak, muted(context, "Activity"))
                views.setTextViewText(R.id.today, "")
            } else {
                val progress = history.progress(today)
                views.setTextViewText(R.id.streak, streakText(context, progress.streak, shape))
                views.setTextViewText(
                    R.id.today,
                    todayText(context, progress.today, now, shape, notice.takeIf { foldNotice }),
                )
            }
            val separateNotice = notice.takeUnless { foldNotice }
            views.setViewVisibility(R.id.notice, if (separateNotice == null) View.GONE else View.VISIBLE)
            views.setTextViewText(R.id.notice, separateNotice ?: "")

            val padding = res.getDimension(R.dimen.widget_padding)
            val widgetWidth = widthDp * density
            val widgetHeight = heightDp * density
            val gap = res.getDimension(R.dimen.graph_gap)
            // The graph's box in the widget: its size for the bitmap, its corner to place taps on the grid.
            val graphLeft: Float
            val graphTop: Float
            when (shape) {
                Shape.Row -> {
                    graphLeft = padding + res.getDimension(R.dimen.row_stats_width) + gap
                    graphTop = padding
                }
                Shape.Stacked -> {
                    graphLeft = padding
                    graphTop = padding + res.getDimension(R.dimen.header_height) + gap +
                        if (separateNotice == null) 0f else res.getDimension(R.dimen.notice_height)
                }
            }
            val graphWidth = widgetWidth - padding - graphLeft
            val graphHeight = widgetHeight - padding - graphTop
            if (history.earliest != null && graphWidth >= 1f && graphHeight >= 1f) {
                val placement = Graph.Placement(widgetWidth, widgetHeight, graphLeft, graphTop)
                views.setImageViewBitmap(
                    R.id.graph,
                    Graph.draw(history, today, graphWidth.toInt(), graphHeight.toInt(), density, scene, placement),
                )
            }

            // The whole widget refreshes from its center (what TalkBack activates); each tap zone, from itself.
            views.setOnClickPendingIntent(R.id.root, refreshIntent(context, zone = null))
            TapZones.IDS.forEachIndexed { zone, viewId -> views.setOnClickPendingIntent(viewId, refreshIntent(context, zone)) }
            return views
        }

        /** Distinct request codes keep each zone's intent, and its extra, from overwriting another's. */
        private fun refreshIntent(context: Context, zone: Int?): PendingIntent {
            val intent = Intent(context, ContributionWidget::class.java).setAction(ACTION_REFRESH)
            if (zone != null) intent.putExtra(EXTRA_ZONE, zone)
            return PendingIntent.getBroadcast(
                context,
                if (zone == null) 0 else 1 + zone,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        private fun streakText(context: Context, streak: Int, shape: Shape): CharSequence =
            SpannableStringBuilder().apply {
                styled(number(streak), context.getColor(R.color.fg), 20)
                styled(
                    if (shape == Shape.Row) "\nday streak" else " day streak",
                    context.getColor(R.color.fg_2),
                    13,
                )
            }

        /** [rowNotice] replaces a row's second line, where time left would go. */
        private fun todayText(
            context: Context,
            today: Today,
            now: ZonedDateTime,
            shape: Shape,
            rowNotice: String?,
        ): CharSequence = SpannableStringBuilder().apply {
            when (today) {
                is Today.Contributed -> {
                    styled(number(today.count), context.getColor(R.color.accent), 15)
                    styled(" today", context.getColor(R.color.fg_2), 13)
                }
                Today.Pending -> styled("0 today", context.getColor(R.color.progress), 13)
            }
            val detail = rowNotice ?: timeLeft(now).takeIf { today == Today.Pending }
            if (detail != null) {
                styled((if (shape == Shape.Row) "\n" else "  ") + detail, context.getColor(R.color.fg_3), 11)
            }
        }

        /** Whole hours to midnight, the last hour as "<1h". */
        private fun timeLeft(now: ZonedDateTime): String {
            val midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
            val hours = Duration.between(now, midnight).toHours()
            return if (hours < 1) "<1h left" else "${hours}h left"
        }

        /** Shown only when the numbers may be wrong: nothing loaded yet, or the last good sync is old. */
        private fun notice(status: SyncStatus, history: History, now: Instant, shape: Shape): String? {
            val lastSuccess = when (status) {
                SyncStatus.Never -> null
                is SyncStatus.Synced -> status.at
                is SyncStatus.Failed -> status.lastSuccess
            }
            return when {
                history.earliest == null -> when (status) {
                    is SyncStatus.Failed ->
                        if (shape == Shape.Row) "Couldn't load. Tap to retry." else "${status.reason} Tap to retry."
                    else -> "Loading…"
                }
                lastSuccess == null || Duration.between(lastSuccess, now) > STALE_AFTER -> {
                    val updated = lastSuccess?.let { "Updated ${ago(it, now)}" } ?: "Not updated"
                    if (shape == Shape.Row) updated else "$updated · tap to refresh"
                }
                else -> null
            }
        }

        private fun ago(then: Instant, now: Instant): String {
            val minutes = Duration.between(then, now).toMinutes()
            return when {
                minutes < 60 -> "${minutes}m ago"
                minutes < 48 * 60 -> "${minutes / 60}h ago"
                else -> "${minutes / (24 * 60)}d ago"
            }
        }

        private fun muted(context: Context, text: String): CharSequence =
            SpannableStringBuilder().styled(text, context.getColor(R.color.fg_2), 13)

        private fun number(value: Int) = String.format(Locale.getDefault(), "%,d", value)

        private fun SpannableStringBuilder.styled(text: String, color: Int, sizeSp: Int): SpannableStringBuilder {
            val start = length
            append(text)
            setSpan(ForegroundColorSpan(color), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(AbsoluteSizeSpan(sizeSp, true), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            return this
        }
    }
}
