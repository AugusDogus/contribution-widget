package dev.augie.contributions

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.min

/**
 * The contribution grid, drawn to fill a widget-sized bitmap. Weeks are
 * columns (Sunday on top) ending with this week, as many as fit the width.
 */
object Graph {
    /** Gap as a share of the pitch, from augie.gg's 8px cells on a 10.5px pitch. */
    private const val GAP_RATIO = 2.5f / 10.5f
    private const val MAX_PITCH_DP = 11f
    private const val LABEL_BAND_DP = 15f
    private const val MIN_HEIGHT_FOR_LABELS_DP = 64f

    /** Room past the outermost cells for today's ring, which sits 1dp outside its cell. */
    private const val EDGE_DP = 1.5f

    /** Dots per cell side when a cell draws as dither. */
    private const val DOTS = 4

    /** [scene] is a frame of the tap ripple, placed by [placement]; [Scene.Rest] draws the plain grid. */
    fun draw(
        history: History,
        today: LocalDate,
        width: Int,
        height: Int,
        density: Float,
        scene: Scene = Scene.Rest,
        placement: Placement? = null,
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val edge = EDGE_DP * density
        val innerWidth = width - 2 * edge
        val innerHeight = height - 2 * edge
        val band = if (height >= MIN_HEIGHT_FOR_LABELS_DP * density) LABEL_BAND_DP * density else 0f
        // Seven rows span six pitches plus one cell.
        val pitch = min((innerHeight - band) / (7 - GAP_RATIO), MAX_PITCH_DP * density)
        val gap = pitch * GAP_RATIO
        val cell = pitch - gap
        val weeks = floor((innerWidth + gap) / pitch).toInt().coerceAtLeast(1)
        val gridWidth = weeks * pitch - gap
        val left = (width - gridWidth) / 2f
        // Labels and cells stay together, centered in whatever height is left over.
        val top = band + (height - band - (7 * pitch - gap)) / 2f
        val gridHeight = 7 * pitch - gap

        val thisSunday = today.minusDays((today.dayOfWeek.value % 7).toLong())
        val firstSunday = thisSunday.minusWeeks((weeks - 1).toLong())
        val shading = Shading((0L until 365L).map { history.count(today.minusDays(it)) ?: 0 })
        val pending = (history.count(today) ?: 0) == 0

        // The tap in this bitmap's pixels. It can sit outside the bitmap (a tap on the stats).
        val tap = scene.tap
        val originX = if (tap != null && placement != null) placement.x(tap) else width / 2f
        val originY = if (tap != null && placement != null) placement.y(tap) else height / 2f
        val reach = listOf(left to top, left + gridWidth to top, left to top + gridHeight, left + gridWidth to top + gridHeight)
            .maxOf { (x, y) -> hypot(x - originX, y - originY) } / pitch

        val ring = Ripple.ring(scene, reach)
        if (ring != null) drawRing(canvas, ring, originX, originY, pitch)
        if (scene is Scene.Wiping && scene.progress < TAP_FLASH) drawTapFlash(canvas, scene.progress, originX, originY, density)

        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Palette.ACCENT
            alpha = 128
            maskFilter = BlurMaskFilter(cell * 0.35f, BlurMaskFilter.Blur.NORMAL)
        }
        val dots = Paint()
        val radius = cell * 0.25f
        val rect = RectF()

        for (week in 0 until weeks) {
            for (weekday in 0 until 7) {
                val date = firstSunday.plusDays(week * 7L + weekday)
                if (date.isAfter(today)) continue
                val count = history.count(date) ?: continue
                val x = left + week * pitch
                val y = top + weekday * pitch
                rect.set(x, y, x + cell, y + cell)
                val shade = shading.of(count)
                val distance = hypot(x + cell / 2 - originX, y + cell / 2 - originY) / pitch
                when (val look = Ripple.look(scene, distance, reach)) {
                    Look.Settled -> {
                        if (shade == Shade.Fourth) canvas.drawRoundRect(rect, radius, radius, glow)
                        fill.color = Palette.cell(shade)
                        canvas.drawRoundRect(rect, radius, radius, fill)
                        if (date == today && pending) drawTodayRing(canvas, rect, radius, density)
                    }
                    is Look.Dithered -> {
                        // Sparse dots read fainter than a filled cell, so keep enough alpha to show the shade.
                        val base = if (shade == Shade.None) Palette.TRACK_DOT else Palette.atLeastAlpha(Palette.cell(shade), 0.6f)
                        dots.color = Palette.mix(base, Palette.HOT, look.heat)
                        // Per-dot noise, not a 4x4 Bayer tile: a tile repeats per cell and reads as glyphs.
                        drawDots(canvas, x, y, cell, week, weekday, dots) { gx, gy -> noise(gx * 92821 + gy, 5) < look.density }
                    }
                    is Look.Track -> {
                        dots.color = Palette.mix(Palette.TRACK_DOT, Palette.SONAR_DOT, look.lit)
                        val track = Dither(TRACK_DENSITY + TRACK_DENSITY * look.lit, shift = 0)
                        drawDots(canvas, x, y, cell, week, weekday, dots, track::shows)
                    }
                }
            }
        }

        if (band > 0f) drawMonthLabels(canvas, firstSunday, weeks, left, pitch, top - 5f * density, density)
        return bitmap
    }

    /** Where the graph bitmap sits in the widget, in px, so a [TapPoint] can be placed relative to the grid. */
    data class Placement(val widgetWidth: Float, val widgetHeight: Float, val left: Float, val top: Float) {
        fun x(tap: TapPoint) = tap.x * widgetWidth - left
        fun y(tap: TapPoint) = tap.y * widgetHeight - top
    }

    private const val TRACK_DENSITY = 0.25f

    /** Share of the wipe during which a soft flash marks the tap. */
    private const val TAP_FLASH = 0.3f

    private val Scene.tap: TapPoint?
        get() = when (this) {
            Scene.Rest -> null
            is Scene.Wiping -> tap
            is Scene.Waiting -> tap
            is Scene.Revealing -> tap
        }

    private fun drawTodayRing(canvas: Canvas, cell: RectF, radius: Float, density: Float) {
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = density
            color = Palette.PROGRESS
        }
        val outset = density * 0.5f
        cell.inset(-outset, -outset)
        canvas.drawRoundRect(cell, radius + outset, radius + outset, ring)
    }

    /** A cell as a [DOTS]x[DOTS] grid of square dots; [shows] takes grid-wide dot coordinates so patterns join up. */
    private fun drawDots(
        canvas: Canvas,
        x: Float,
        y: Float,
        cell: Float,
        week: Int,
        weekday: Int,
        paint: Paint,
        shows: (Int, Int) -> Boolean,
    ) {
        val step = cell / DOTS
        val dot = step * 0.72f
        val inset = (step - dot) / 2
        for (i in 0 until DOTS) for (j in 0 until DOTS) {
            if (!shows(week * DOTS + i, weekday * DOTS + j)) continue
            val dx = x + i * step + inset
            val dy = y + j * step + inset
            canvas.drawRect(dx, dy, dx + dot, dy + dot, paint)
        }
    }

    /** A soft glowing ring around the tap, under the cells. */
    private fun drawRing(canvas: Canvas, ring: Ring, x: Float, y: Float, pitch: Float) {
        if (ring.radius <= 0f) return
        val tint = when (ring.tint) {
            Ring.Tint.White -> Palette.HOT
            Ring.Tint.Accent -> Palette.ACCENT
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = pitch * 1.2f
            color = Palette.withAlpha(tint, ring.alpha)
            maskFilter = BlurMaskFilter(pitch * 0.9f, BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawCircle(x, y, ring.radius * pitch, paint)
    }

    /** A brief soft dot where the finger landed, swelling and fading over the wipe's first moments. */
    private fun drawTapFlash(canvas: Canvas, progress: Float, x: Float, y: Float, density: Float) {
        val t = progress / TAP_FLASH
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Palette.withAlpha(Palette.HOT, 0.5f * (1f - t))
            maskFilter = BlurMaskFilter(4f * density, BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawCircle(x, y, (5f + 12f * t) * density, paint)
    }

    /** A stable pseudo-random 0..1 for [seed], so dither textures don't jump between frames. */
    private fun noise(seed: Int, salt: Int): Float {
        var h = seed * 374761393 + salt * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        return ((h xor (h ushr 16)) and 0xFFFF) / 65535f
    }

    /** A label over each week that opens a month, dropped where it would crowd the next or overflow. */
    private fun drawMonthLabels(
        canvas: Canvas,
        firstSunday: LocalDate,
        weeks: Int,
        left: Float,
        pitch: Float,
        baseline: Float,
        density: Float,
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Palette.FG_3
            textSize = 10.5f * density
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        val starts = (0 until weeks).filter { week ->
            val sunday = firstSunday.plusWeeks(week.toLong())
            week == 0 || sunday.month != sunday.minusWeeks(1).month
        }
        val minWeeksApart = (paint.measureText("Mmm") / pitch).toInt() + 1
        starts.forEachIndexed { i, week ->
            val next = starts.getOrNull(i + 1) ?: Int.MAX_VALUE
            if (next - week < minWeeksApart || week + minWeeksApart > weeks) return@forEachIndexed
            val label = firstSunday.plusWeeks(week.toLong()).month.getDisplayName(TextStyle.SHORT, Locale.getDefault())
            canvas.drawText(label, left + week * pitch, baseline, paint)
        }
    }
}
