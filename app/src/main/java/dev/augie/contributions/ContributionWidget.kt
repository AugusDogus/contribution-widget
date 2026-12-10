package dev.augie.contributions

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.RemoteViews
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class ContributionWidget : AppWidgetProvider() {

    override fun onEnabled(context: Context) = Refresh.schedule(context)

    override fun onDisabled(context: Context) = Refresh.cancel(context)

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        Refresh.schedule(context)
        Refresh.now(context)
        render(context, manager, ids, Motion.Still(Scene.Rest))
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        render(context, manager, intArrayOf(id), Motion.Still(Scene.Rest))

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_REFRESH -> {
                val tappedAt = SystemClock.elapsedRealtime()
                val zone = intent.getIntExtra(EXTRA_ZONE, -1)
                val tap = if (zone in TapZones.IDS.indices) TapZones.center(zone) else TapPoint.CENTER
                // A short foreground service, so this broadcast ends now and later taps aren't queued behind it.
                try {
                    context.startForegroundService(TapService.intent(context, tap, tappedAt))
                } catch (e: IllegalStateException) {
                    // Not allowed to start one from here (ForegroundServiceStartNotAllowedException):
                    // run in this broadcast instead, which queues later taps but still animates.
                    val log = AnimationLog(tappedAt)
                    log.mark("foreground service refused (${e.javaClass.simpleName}); running in the broadcast")
                    val pending = goAsync()
                    if (!TapRefresh.start(context.applicationContext, tap, log) { pending.finish() }) pending.finish()
                }
            }
            // "Today" moved: redraw from cache, then catch up.
            Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED -> {
                renderAll(context)
                Refresh.now(context)
            }
            else -> super.onReceive(context, intent)
        }
    }

    /** Updates drawn but not yet sent. */
    class Prepared(
        private val context: Context,
        private val manager: AppWidgetManager,
        private val updates: List<Pair<Int, RemoteViews>>,
    ) {
        /**
         * Sends every update. One over the launcher's bitmap cap comes back as
         * [Published.TooBig], with the real cap learned for next time, rather
         * than crashing the caller.
         */
        fun publish(): Published {
            for ((id, views) in updates) {
                try {
                    manager.updateAppWidget(id, views)
                } catch (e: IllegalArgumentException) {
                    if (!BitmapCap.learn(context, e.message)) throw e
                    return Published.TooBig(e.message.orEmpty())
                }
            }
            return Published.Sent
        }
    }

    sealed interface Published {
        data object Sent : Published
        data class TooBig(val reason: String) : Published
    }

    /** What the graph does in one update. */
    sealed interface Motion {
        data class Still(val scene: Scene) : Motion

        /**
         * A strip of frames the launcher flips through by itself, one per
         * R.integer.frame_ms (the layout's flip interval). A flipper always
         * wraps back to its first frame, so a strip ends with [HOLD_FRAMES]
         * repeats of its last frame: a successor landing late holds the
         * picture still instead of rewinding it.
         */
        data class Strip(val scenes: List<Scene>) : Motion

        /**
         * [base] held still under [sonar] (one whole pulse) looping on its
         * own until the next update. The sonar's frames are alpha masks
         * (Graph.Painter.drawSonar), small enough for a pulse to fit one strip.
         */
        data class Pulse(val base: Scene, val sonar: List<Scene.Waiting>) : Motion
    }

    companion object {
        private const val ACTION_REFRESH = "dev.augie.contributions.REFRESH"
        private const val EXTRA_ZONE = "zone"
        private val STALE_AFTER: Duration = Duration.ofHours(2)

        /**
         * About 400ms of slack at the end of each one-shot strip, for a
         * successor that lands late; past it the strip wraps back to its start.
         * Repeats cost no bitmap memory, but each is a view the launcher builds
         * for every strip, so this stays modest (30 made every strip slower).
         */
        private const val HOLD_FRAMES = 12

        /** Below this the grid would shrink to specks under a header, so stats move beside it. */
        private const val STACK_MIN_HEIGHT_DP = 140

        /** Enough for the longest wipe (36 frames) in one strip; more keeps big bitmaps alive in the launcher. */
        private const val MAX_STRIP_FRAMES = 36

        /** A slow pulse (a far tap on a wide widget) needs about this many; masks are a quarter of a frame. */
        private const val MAX_SONAR_FRAMES = 60

        private enum class Shape { Row, Stacked }

        fun renderAll(context: Context, motion: Motion = Motion.Still(Scene.Rest)) {
            prepareAll(context, motion).publish()
        }

        /** Refreshes as if the widget's center were tapped: the same animated path as a real tap. */
        fun tapCenter(context: Context) {
            context.sendBroadcast(Intent(context, ContributionWidget::class.java).setAction(ACTION_REFRESH))
        }

        /** Draws every widget's update for [motion] without sending it, so drawing can run ahead of when it's due. */
        fun prepareAll(context: Context, motion: Motion): Prepared {
            val manager = AppWidgetManager.getInstance(context)
            return Prepared(context, manager, prepare(context, manager, ids(context, manager), motion))
        }

        /**
         * Distinct frames one strip can carry for every placed widget, within
         * the launcher's bitmap cap (see BitmapCap). A frame is two alpha masks.
         */
        fun stripCapacity(context: Context): Int {
            val manager = AppWidgetManager.getInstance(context)
            val frameBytes = ids(context, manager).maxOfOrNull { id ->
                val box = Box.of(context, manager, id, noticeShown = false)
                2.0 * box.graphWidth * box.graphHeight
            } ?: return MAX_STRIP_FRAMES
            return (BitmapCap.of(context).usable / frameBytes).toInt().coerceIn(1, MAX_STRIP_FRAMES)
        }

        /** Sonar masks a [Motion.Pulse] can carry over its base frame for every placed widget. */
        fun sonarCapacity(context: Context): Int {
            val manager = AppWidgetManager.getInstance(context)
            val maskBytes = ids(context, manager).maxOfOrNull { id ->
                val box = Box.of(context, manager, id, noticeShown = false)
                box.graphWidth.toDouble() * box.graphHeight
            } ?: return MAX_SONAR_FRAMES
            return ((BitmapCap.of(context).usable - 4 * maskBytes) / maskBytes).toInt().coerceIn(1, MAX_SONAR_FRAMES)
        }

        /**
         * How far, in grid pitches, a ring from [tap] travels to the farthest
         * cell, on the widget where that's farthest; null with none placed.
         */
        fun reach(context: Context, tap: TapPoint): Float? {
            val manager = AppWidgetManager.getInstance(context)
            val density = context.resources.displayMetrics.density
            return ids(context, manager).maxOfOrNull { id ->
                val box = Box.of(context, manager, id, noticeShown = false)
                val placement = Graph.Placement(box.widgetWidth, box.widgetHeight, box.graphLeft, box.graphTop)
                Graph.Geometry(box.graphWidth.toInt(), box.graphHeight.toInt(), density).reach(placement.x(tap), placement.y(tap))
            }
        }

        private fun ids(context: Context, manager: AppWidgetManager) =
            manager.getAppWidgetIds(ComponentName(context, ContributionWidget::class.java))

        private fun render(context: Context, manager: AppWidgetManager, ids: IntArray, motion: Motion) {
            Prepared(context, manager, prepare(context, manager, ids, motion)).publish()
        }

        private fun prepare(context: Context, manager: AppWidgetManager, ids: IntArray, motion: Motion): List<Pair<Int, RemoteViews>> {
            if (ids.isEmpty()) return emptyList()
            val store = Store(context)
            val login = store.login()
            val history = store.history()
            val status = store.status()
            val now = ZonedDateTime.now(ZoneId.systemDefault())
            return ids.map { id ->
                id to if (login == null) setupViews(context, manager, id) else views(context, manager, id, login, history, status, now, motion)
            }
        }

        /** Where the graph sits in one widget, in px, from the size the launcher reports. */
        private data class Box(
            val shape: Shape,
            val widgetWidth: Float,
            val widgetHeight: Float,
            val graphLeft: Float,
            val graphTop: Float,
            val padding: Float,
        ) {
            val graphWidth get() = widgetWidth - graphLeft - padding
            val graphHeight get() = widgetHeight - graphTop - padding

            companion object {
                fun of(context: Context, manager: AppWidgetManager, id: Int, noticeShown: Boolean): Box {
                    val res = context.resources
                    val density = res.displayMetrics.density
                    // Portrait size: launchers report min width and max height for it.
                    val options = manager.getAppWidgetOptions(id)
                    val widthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).takeIf { it > 0 } ?: 300
                    val heightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).takeIf { it > 0 } ?: 100
                    val shape = if (heightDp < STACK_MIN_HEIGHT_DP) Shape.Row else Shape.Stacked
                    val padding = res.getDimension(R.dimen.widget_padding)
                    val gap = res.getDimension(R.dimen.graph_gap)
                    return when (shape) {
                        Shape.Row -> Box(
                            shape, widthDp * density, heightDp * density,
                            graphLeft = padding + res.getDimension(R.dimen.row_stats_width) + gap,
                            graphTop = padding,
                            padding = padding,
                        )
                        Shape.Stacked -> Box(
                            shape, widthDp * density, heightDp * density,
                            graphLeft = padding,
                            graphTop = padding + res.getDimension(R.dimen.header_height) + gap +
                                if (noticeShown) res.getDimension(R.dimen.notice_height) else 0f,
                            padding = padding,
                        )
                    }
                }
            }
        }

        /** Before a GitHub user is chosen: a prompt, and every tap opens setup. */
        private fun setupViews(context: Context, manager: AppWidgetManager, id: Int): RemoteViews {
            val box = Box.of(context, manager, id, noticeShown = true)
            val views = RemoteViews(context.packageName, layoutOf(box.shape))
            views.setTextViewText(R.id.streak, muted(context, "Contributions"))
            views.setTextViewText(R.id.today, "")
            views.setViewVisibility(R.id.notice, View.VISIBLE)
            views.setTextViewText(R.id.notice, context.getString(R.string.choose_user))
            views.removeAllViews(R.id.graph_slot)
            val setup = PendingIntent.getActivity(
                context,
                SETUP_REQUEST,
                Intent(context, SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.root, setup)
            TapZones.IDS.forEach { views.setOnClickPendingIntent(it, setup) }
            return views
        }

        private const val SETUP_REQUEST = 1000

        private fun layoutOf(shape: Shape) = when (shape) {
            Shape.Row -> R.layout.widget_row
            Shape.Stacked -> R.layout.widget
        }

        private fun views(
            context: Context,
            manager: AppWidgetManager,
            id: Int,
            login: GitHubLogin,
            history: History,
            status: SyncStatus,
            now: ZonedDateTime,
            motion: Motion,
        ): RemoteViews {
            val density = context.resources.displayMetrics.density
            val today = now.toLocalDate()
            val shape = Box.of(context, manager, id, noticeShown = false).shape
            val views = RemoteViews(context.packageName, layoutOf(shape))

            val notice = notice(status, history, now.toInstant(), shape)
            // A row has no spare line, so with data on screen its notice takes today's second line.
            val foldNotice = shape == Shape.Row && history.earliest != null
            if (history.earliest == null) {
                views.setTextViewText(R.id.streak, muted(context, login.value))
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

            // The slot gets a fresh child every update: a new strip must start flipping from its first frame.
            views.removeAllViews(R.id.graph_slot)
            val box = Box.of(context, manager, id, noticeShown = separateNotice != null)
            // With no data yet the grid still animates (an empty dot track) while the first load runs.
            val animating = motion !is Motion.Still || motion.scene != Scene.Rest
            if ((history.earliest != null || animating) && box.graphWidth >= 1f && box.graphHeight >= 1f) {
                val placement = Graph.Placement(box.widgetWidth, box.widgetHeight, box.graphLeft, box.graphTop)
                val painter = painter(history, today, box.graphWidth.toInt(), box.graphHeight.toInt(), density, placement)
                for (child in graphViews(context, motion, painter)) views.addView(R.id.graph_slot, child)
            }

            // The whole widget refreshes from its center (what TalkBack activates); each tap zone, from itself.
            views.setOnClickPendingIntent(R.id.root, refreshIntent(context, zone = null))
            TapZones.IDS.forEachIndexed { zone, viewId -> views.setOnClickPendingIntent(viewId, refreshIntent(context, zone)) }
            return views
        }

        /** What a [Graph.Painter] is built from: the same inputs give the same painter. */
        private data class PainterKey(
            val history: History,
            val today: LocalDate,
            val width: Int,
            val height: Int,
            val density: Float,
            val placement: Graph.Placement,
        )

        private var lastPainter: Pair<PainterKey, Graph.Painter>? = null

        /**
         * A painter reused while its inputs hold: every strip of an animation
         * draws the same grid, and building one (shading, cells, the glow
         * sprite) cost a phone most of a strip's drawing time.
         */
        @Synchronized
        private fun painter(history: History, today: LocalDate, width: Int, height: Int, density: Float, placement: Graph.Placement): Graph.Painter {
            val key = PainterKey(history, today, width, height, density, placement)
            lastPainter?.let { (seen, painter) -> if (seen == key) return painter }
            return Graph.Painter(history, today, width, height, density, placement).also { lastPainter = key to it }
        }

        /** The graph slot's children, bottom first. */
        private fun graphViews(context: Context, motion: Motion, painter: Graph.Painter): List<RemoteViews> =
            when (motion) {
                is Motion.Still -> listOf(still(context, painter.draw(motion.scene)))
                is Motion.Pulse -> listOf(
                    still(context, painter.draw(motion.base)),
                    // One pulse that wraps on purpose: no held frames.
                    RemoteViews(context.packageName, R.layout.graph_frames).apply {
                        for (mask in FramePool.map(motion.sonar, painter::drawSonar)) {
                            addView(
                                R.id.frames,
                                RemoteViews(context.packageName, R.layout.graph_mask_frame).apply { setImageViewBitmap(R.id.frame, mask) },
                            )
                        }
                    },
                )
                is Motion.Strip -> listOf(
                    RemoteViews(context.packageName, R.layout.graph_frames).apply {
                        // A scene listed more than once is drawn once and its masks reused,
                        // which the update's bitmap cache also stores once.
                        val distinct = motion.scenes.distinct()
                        val drawn = distinct.zip(FramePool.map(distinct, painter::drawMasks)).toMap()
                        // Held repeats reuse the last frame's masks the same way.
                        val shown = motion.scenes + List(HOLD_FRAMES) { motion.scenes.last() }
                        for (scene in shown) addView(R.id.frames, layersFrame(context, painter, scene, drawn.getValue(scene)))
                    },
                )
            }

        /** One frame of a strip: [scene]'s [masks], and today's ring over them when it's settled there. */
        private fun layersFrame(context: Context, painter: Graph.Painter, scene: Scene, masks: Graph.Painter.Masks) =
            RemoteViews(context.packageName, R.layout.graph_layers_frame).apply {
                setImageViewBitmap(R.id.accent, masks.accent)
                setImageViewBitmap(R.id.white, masks.white)
                val ring = painter.todayRing
                if (ring != null && painter.showsTodayRing(scene)) {
                    setImageViewBitmap(R.id.today, ring.bitmap)
                    setViewPadding(
                        R.id.today,
                        ring.left,
                        ring.top,
                        painter.width - ring.left - ring.bitmap.width,
                        painter.height - ring.top - ring.bitmap.height,
                    )
                    setViewVisibility(R.id.today, View.VISIBLE)
                }
            }

        private fun still(context: Context, bitmap: Bitmap) =
            RemoteViews(context.packageName, R.layout.graph_still).apply { setImageViewBitmap(R.id.graph, bitmap) }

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
