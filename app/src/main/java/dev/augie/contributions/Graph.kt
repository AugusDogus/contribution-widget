package dev.augie.contributions

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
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
 *
 * A [Painter] holds everything that's the same from frame to frame, so an
 * animation strip pays for layout, shading and glow once and each frame only
 * draws. Painters are immutable; frames can be drawn on several threads.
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

    private const val TRACK_DENSITY = 0.25f

    /** Share of the wipe during which a soft flash marks the tap. */
    private const val TAP_FLASH = 0.3f

    /** Where the graph bitmap sits in the widget, in px, so a [TapPoint] can be placed relative to the grid. */
    data class Placement(val widgetWidth: Float, val widgetHeight: Float, val left: Float, val top: Float) {
        fun x(tap: TapPoint) = tap.x * widgetWidth - left
        fun y(tap: TapPoint) = tap.y * widgetHeight - top
    }

    /** One drawable day. [shade] is null for a date with no data yet, which only ever draws as empty track. */
    private class Cell(val x: Float, val y: Float, val week: Int, val weekday: Int, val shade: Shade?, val isToday: Boolean)

    private class Label(val text: String, val x: Float)

    /** Where the grid's cells sit in a graph bitmap of this size. */
    class Geometry(width: Int, height: Int, density: Float) {
        val band = if (height >= MIN_HEIGHT_FOR_LABELS_DP * density) LABEL_BAND_DP * density else 0f
        val pitch: Float
        val cell: Float
        val weeks: Int
        val gridWidth: Float
        val gridHeight: Float
        val left: Float
        val top: Float

        init {
            val edge = EDGE_DP * density
            // Seven rows span six pitches plus one cell.
            pitch = min((height - 2 * edge - band) / (7 - GAP_RATIO), MAX_PITCH_DP * density)
            val gap = pitch * GAP_RATIO
            cell = pitch - gap
            weeks = floor((width - 2 * edge + gap) / pitch).toInt().coerceAtLeast(1)
            gridWidth = weeks * pitch - gap
            gridHeight = 7 * pitch - gap
            left = (width - gridWidth) / 2f
            // Labels and cells stay together, centered in whatever height is left over.
            top = band + (height - band - gridHeight) / 2f
        }

        /** Grid pitches from ([x], [y]) in bitmap pixels to the grid's farthest corner: how far a ring has to go. */
        fun reach(x: Float, y: Float): Float =
            listOf(left to top, left + gridWidth to top, left to top + gridHeight, left + gridWidth to top + gridHeight)
                .maxOf { (cx, cy) -> hypot(cx - x, cy - y) } / pitch
    }

    class Painter(
        history: History,
        today: LocalDate,
        val width: Int,
        val height: Int,
        private val density: Float,
        private val placement: Placement?,
    ) {
        private val geometry = Geometry(width, height, density)
        private val pitch = geometry.pitch
        private val cell = geometry.cell
        private val left = geometry.left
        private val top = geometry.top
        private val cells: List<Cell>
        private val labels: List<Label>
        private val labelBaseline: Float
        private val pending = (history.count(today) ?: 0) == 0

        /** The busiest cells' glow, blurred once here rather than per cell per frame. */
        private val glow: Bitmap
        private val glowInset: Float

        init {
            val weeks = geometry.weeks
            val thisSunday = today.minusDays((today.dayOfWeek.value % 7).toLong())
            val firstSunday = thisSunday.minusWeeks((weeks - 1).toLong())
            val shading = Shading((0L until 365L).map { history.count(today.minusDays(it)) ?: 0 })
            cells = buildList {
                for (week in 0 until weeks) for (weekday in 0 until 7) {
                    val date = firstSunday.plusDays(week * 7L + weekday)
                    if (date.isAfter(today)) continue
                    val shade = history.count(date)?.let(shading::of)
                    add(Cell(left + week * pitch, top + weekday * pitch, week, weekday, shade, date == today))
                }
            }
            labelBaseline = top - 5f * density
            labels = if (geometry.band > 0f) monthLabels(firstSunday, weeks) else emptyList()

            val blur = cell * 0.35f
            glowInset = blur * 2
            val side = (cell + 2 * glowInset).toInt().coerceAtLeast(1)
            glow = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            Canvas(glow).drawRoundRect(
                RectF(glowInset, glowInset, glowInset + cell, glowInset + cell),
                cell * 0.25f,
                cell * 0.25f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Palette.ACCENT
                    alpha = 128
                    maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
                },
            )
        }

        /** [scene] is a frame of the tap ripple; [Scene.Rest] draws the plain grid. */
        fun draw(scene: Scene = Scene.Rest): Bitmap {
            val bitmap = blank(Bitmap.Config.ARGB_8888)
            paint(scene, Pen.Full(Canvas(bitmap)), withTodayRing = true)
            return bitmap
        }

        /** A frame as two alpha masks for the launcher to tint (see [Pen]). */
        class Masks(val accent: Bitmap, val white: Bitmap)

        /**
         * [scene] as masks. Today's ring is yellow, neither tint, so it's
         * left out; [todayRing] lays it over frames where [showsTodayRing].
         */
        fun drawMasks(scene: Scene): Masks {
            val accent = blank(Bitmap.Config.ALPHA_8)
            val white = blank(Bitmap.Config.ALPHA_8)
            paint(scene, Pen.Masks(Canvas(accent), Canvas(white)), withTodayRing = false)
            return Masks(accent, white)
        }

        /** Today's ring as a small bitmap whose top left goes at ([left], [top]) in the graph. */
        class TodayRing(val bitmap: Bitmap, val left: Int, val top: Int)

        /** Null once today has a contribution, when the ring isn't drawn. */
        val todayRing: TodayRing? by lazy {
            val today = cells.find { it.isToday } ?: return@lazy null
            if (!pending) return@lazy null
            val margin = kotlin.math.ceil(density * 1.5f).toInt()
            val left = floor(today.x).toInt() - margin
            val top = floor(today.y).toInt() - margin
            val side = kotlin.math.ceil(cell).toInt() + 2 * margin + 1
            val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            val rect = RectF(today.x - left, today.y - top, today.x - left + cell, today.y - top + cell)
            drawTodayRing(Pen.Full(Canvas(bitmap)), rect, cell * 0.25f)
            TodayRing(bitmap, left, top)
        }

        /** Whether today's cell is settled in [scene], so its ring belongs on that frame. */
        fun showsTodayRing(scene: Scene): Boolean {
            val today = cells.find { it.isToday } ?: return false
            val (originX, originY) = origin(scene)
            val distance = hypot(today.x + cell / 2 - originX, today.y + cell / 2 - originY) / pitch
            return Ripple.look(scene, distance, geometry.reach(originX, originY)) == Look.Settled
        }

        private fun blank(config: Bitmap.Config) = Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), config)

        /** The tap in this bitmap's pixels. It can sit outside the bitmap (a tap on the stats). */
        private fun origin(scene: Scene): Pair<Float, Float> {
            val tap = scene.tap
            return if (tap != null && placement != null) placement.x(tap) to placement.y(tap) else width / 2f to height / 2f
        }

        private fun paint(scene: Scene, pen: Pen, withTodayRing: Boolean) {
            val (originX, originY) = origin(scene)
            val reach = geometry.reach(originX, originY)

            Ripple.ring(scene, reach)?.let { drawRing(pen, it, originX, originY) }
            if (scene is Scene.Wiping && scene.progress < TAP_FLASH) drawTapFlash(pen, scene.progress, originX, originY)

            val radius = cell * 0.25f
            val rect = RectF()
            for (c in cells) {
                val distance = hypot(c.x + cell / 2 - originX, c.y + cell / 2 - originY) / pitch
                val look = Ripple.look(scene, distance, reach)
                val shade = c.shade
                when {
                    // No data for this date yet: only the empty track, and only while animating.
                    shade == null -> if (scene != Scene.Rest) drawTrack(pen, c)
                    look == Look.Settled -> {
                        rect.set(c.x, c.y, c.x + cell, c.y + cell)
                        if (shade == Shade.Fourth) {
                            pen.draw(Palette.ACCENT) { canvas, paint -> canvas.drawBitmap(glow, c.x - glowInset, c.y - glowInset, paint) }
                        }
                        pen.draw(Palette.cell(shade)) { canvas, paint ->
                            paint.isAntiAlias = true
                            canvas.drawRoundRect(rect, radius, radius, paint)
                        }
                        if (withTodayRing && c.isToday && pending) drawTodayRing(pen, rect, radius)
                    }
                    look is Look.Dithered -> {
                        // Sparse dots read fainter than a filled cell, so keep enough alpha to show the shade.
                        val base = if (shade == Shade.None) Palette.TRACK_DOT else Palette.atLeastAlpha(Palette.cell(shade), 0.6f)
                        pen.draw(Palette.mix(base, Palette.HOT, look.heat)) { canvas, paint ->
                            // Per-dot noise, not a 4x4 Bayer tile: a tile repeats per cell and reads as glyphs.
                            drawDots(canvas, c, paint) { gx, gy -> noise(gx * 92821 + gy, 5) < look.density }
                        }
                    }
                    look == Look.Track -> drawTrack(pen, c)
                }
            }

            pen.draw(Palette.FG_3) { canvas, paint ->
                paint.isAntiAlias = true
                paint.textSize = 10.5f * density
                paint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                for (label in labels) canvas.drawText(label.text, label.x, labelBaseline, paint)
            }
        }

        /**
         * The sonar's light alone for [scene]: its glow and its hot dithered
         * band, as an alpha mask the launcher tints white and lays over a
         * cleared grid. A mask is a quarter of a full frame's bytes, so a whole
         * pulse fits in one looping strip, which the launcher replays with no
         * further updates (and so none of their hitches).
         */
        fun drawSonar(scene: Scene.Waiting): Bitmap {
            val bitmap = blank(Bitmap.Config.ALPHA_8)
            // On an alpha-only canvas a full pen keeps just each color's alpha.
            val pen = Pen.Full(Canvas(bitmap))
            val (originX, originY) = origin(scene)
            val reach = geometry.reach(originX, originY)
            Ripple.ring(scene, reach)?.let { drawRing(pen, it, originX, originY) }
            for (c in cells) {
                val distance = hypot(c.x + cell / 2 - originX, c.y + cell / 2 - originY) / pitch
                val look = Ripple.look(scene, distance, reach) as? Look.Dithered ?: continue
                pen.draw(Palette.withAlpha(Palette.HOT, look.heat)) { canvas, paint ->
                    // The same per-dot noise as a wipe's or reveal's hot band, so the three read alike.
                    drawDots(canvas, c, paint) { gx, gy -> noise(gx * 92821 + gy, 5) < look.density }
                }
            }
            return bitmap
        }

        private fun drawTrack(pen: Pen, c: Cell) {
            pen.draw(Palette.TRACK_DOT) { canvas, paint -> drawDots(canvas, c, paint, Dither(TRACK_DENSITY, shift = 0)::shows) }
        }

        private fun drawTodayRing(pen: Pen, cell: RectF, radius: Float) {
            val outset = density * 0.5f
            val ring = RectF(cell).apply { inset(-outset, -outset) }
            pen.draw(Palette.PROGRESS) { canvas, paint ->
                paint.isAntiAlias = true
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = density
                canvas.drawRoundRect(ring, radius + outset, radius + outset, paint)
            }
        }

        /** A cell as a [DOTS]x[DOTS] grid of square dots; [shows] takes grid-wide dot coordinates so patterns join up. */
        private fun drawDots(canvas: Canvas, c: Cell, paint: Paint, shows: (Int, Int) -> Boolean) {
            val step = cell / DOTS
            val dot = step * 0.72f
            val inset = (step - dot) / 2
            for (i in 0 until DOTS) for (j in 0 until DOTS) {
                if (!shows(c.week * DOTS + i, c.weekday * DOTS + j)) continue
                val dx = c.x + i * step + inset
                val dy = c.y + j * step + inset
                canvas.drawRect(dx, dy, dx + dot, dy + dot, paint)
            }
        }

        /**
         * A soft glowing ring around the tap, under the cells: one radial
         * gradient that peaks at the radius, far cheaper than blurring a stroke.
         */
        private fun drawRing(pen: Pen, ring: Ring, x: Float, y: Float) {
            if (ring.radius <= 0f) return
            val tint = when (ring.tint) {
                Ring.Tint.White -> Palette.HOT
                Ring.Tint.Accent -> Palette.ACCENT
            }
            val radius = ring.radius * pitch
            val halfWidth = pitch * 1.3f
            val outer = radius + halfWidth
            val inner = ((radius - halfWidth) / outer).coerceAtLeast(0f)
            val peak = radius / outer
            val color = Palette.withAlpha(tint, ring.alpha * 1.6f)
            val clear = Palette.withAlpha(tint, 0f)
            pen.draw(tint) { canvas, paint ->
                paint.isAntiAlias = true
                paint.shader = RadialGradient(x, y, outer, intArrayOf(clear, clear, color, clear), floatArrayOf(0f, inner, peak, 1f), Shader.TileMode.CLAMP)
                canvas.drawCircle(x, y, outer, paint)
            }
        }

        /** A brief soft dot where the finger landed, swelling and fading over the wipe's first moments. */
        private fun drawTapFlash(pen: Pen, progress: Float, x: Float, y: Float) {
            val t = progress / TAP_FLASH
            val radius = (9f + 12f * t) * density
            pen.draw(Palette.HOT) { canvas, paint ->
                paint.isAntiAlias = true
                paint.shader = RadialGradient(
                    x, y, radius,
                    Palette.withAlpha(Palette.HOT, 0.5f * (1f - t)),
                    Palette.withAlpha(Palette.HOT, 0f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(x, y, radius, paint)
            }
        }

        /** A label over each week that opens a month, dropped where it would crowd the next or overflow. */
        private fun monthLabels(firstSunday: LocalDate, weeks: Int): List<Label> {
            val paint = Paint().apply { textSize = 10.5f * density }
            val starts = (0 until weeks).filter { week ->
                val sunday = firstSunday.plusWeeks(week.toLong())
                week == 0 || sunday.month != sunday.minusWeeks(1).month
            }
            val minWeeksApart = (paint.measureText("Mmm") / pitch).toInt() + 1
            return starts.filterIndexed { i, week ->
                val next = starts.getOrNull(i + 1) ?: Int.MAX_VALUE
                next - week >= minWeeksApart && week + minWeeksApart <= weeks
            }.map { week ->
                Label(firstSunday.plusWeeks(week.toLong()).month.getDisplayName(TextStyle.SHORT, Locale.getDefault()), left + week * pitch)
            }
        }
    }

    private val Scene.tap: TapPoint?
        get() = when (this) {
            Scene.Rest -> null
            is Scene.Wiping -> tap
            is Scene.Waiting -> tap
            is Scene.Revealing -> tap
        }

    /** A stable pseudo-random 0..1 for [seed], so dither textures don't jump between frames. */
    private fun noise(seed: Int, salt: Int): Float {
        var h = seed * 374761393 + salt * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        return ((h xor (h ushr 16)) and 0xFFFF) / 65535f
    }
}
