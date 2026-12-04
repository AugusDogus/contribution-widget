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

    /** Cells [dither] hides draw blank, so the grid keeps its shape mid-animation. */
    fun draw(
        history: History,
        today: LocalDate,
        width: Int,
        height: Int,
        density: Float,
        dither: Dither = Dither.FULL,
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

        val thisSunday = today.minusDays((today.dayOfWeek.value % 7).toLong())
        val firstSunday = thisSunday.minusWeeks((weeks - 1).toLong())
        val shading = Shading((0L until 365L).map { history.count(today.minusDays(it)) ?: 0 })
        val pending = (history.count(today) ?: 0) == 0

        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Palette.ACCENT
            alpha = 128
            maskFilter = BlurMaskFilter(cell * 0.35f, BlurMaskFilter.Blur.NORMAL)
        }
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
                val shade = if (dither.shows(week, weekday)) shading.of(count) else Shade.None
                if (shade == Shade.Fourth) canvas.drawRoundRect(rect, radius, radius, glow)
                fill.color = Palette.cell(shade)
                canvas.drawRoundRect(rect, radius, radius, fill)
                if (date == today && pending) {
                    val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = density
                        color = Palette.PROGRESS
                    }
                    val inset = -density * 0.5f
                    rect.inset(inset, inset)
                    canvas.drawRoundRect(rect, radius + density * 0.5f, radius + density * 0.5f, ring)
                }
            }
        }

        if (band > 0f) drawMonthLabels(canvas, firstSunday, weeks, left, pitch, top - 5f * density, density)
        return bitmap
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
