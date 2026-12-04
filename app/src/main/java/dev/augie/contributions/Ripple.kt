package dev.augie.contributions

/** Where a finger landed, as fractions (0..1) of the widget's width and height. */
data class TapPoint(val x: Float, val y: Float) {
    companion object {
        /** For refreshes with no tap position, like TalkBack activating the whole widget. */
        val CENTER = TapPoint(0.5f, 0.5f)
    }
}

/**
 * One frame of tap-to-refresh: a white ring spreads from the tap and wipes
 * the grid to an empty dot track, sonar rings pulse from the tap while GitHub
 * answers, then a glowing ring writes the new grid outward from the tap.
 */
sealed interface Scene {
    data object Rest : Scene
    data class Wiping(val tap: TapPoint, val progress: Float) : Scene
    data class Waiting(val tap: TapPoint, val elapsedMs: Long) : Scene
    data class Revealing(val tap: TapPoint, val progress: Float) : Scene
}

/** How one cell draws in a [Scene]. */
sealed interface Look {
    /** The resting solid cell. */
    data object Settled : Look

    /** A 4x4 dot dither of the cell at [density], tinted toward white by [heat] (0..1). */
    data class Dithered(val density: Float, val heat: Float) : Look

    /** The empty dot track, brightened by [lit] (0..1) where a sonar ring passes. */
    data class Track(val lit: Float) : Look
}

/** A ring to draw around the tap, [radius] in grid pitches. */
data class Ring(val radius: Float, val tint: Tint, val alpha: Float) {
    enum class Tint { White, Accent }
}

/**
 * Distances are in grid pitches from the tap to a cell's center; `reach` is
 * the distance to the farthest cell, so every ring finishes on time whatever
 * the tap position.
 */
object Ripple {
    /** Pitches at a ring's edge drawn hot and dense. */
    const val HOT_WIDTH = 1.5f

    /** Pitches behind the reveal ring spent cooling from hot dither to solid. */
    const val SETTLE_WIDTH = 4f

    const val HOT_DENSITY = 0.7f

    const val SONAR_PERIOD_MS = 550L

    /** Pitches either side of a sonar ring that it lights. */
    private const val SONAR_WIDTH = 1.5f

    fun ring(scene: Scene, reach: Float): Ring? = when (scene) {
        Scene.Rest -> null
        is Scene.Wiping -> Ring(wipeRadius(scene, reach), Ring.Tint.White, alpha = 0.35f)
        is Scene.Waiting -> {
            val phase = sonarPhase(scene)
            Ring(phase * reach, Ring.Tint.Accent, alpha = 0.32f * (1f - phase))
        }
        is Scene.Revealing -> Ring(revealRadius(scene, reach), Ring.Tint.Accent, alpha = 0.35f)
            .takeIf { scene.progress < 1f }
    }

    fun look(scene: Scene, distance: Float, reach: Float): Look = when (scene) {
        Scene.Rest -> Look.Settled
        is Scene.Wiping -> {
            val passed = wipeRadius(scene, reach) - distance
            when {
                passed > HOT_WIDTH -> Look.Track(lit = 0f)
                passed > 0f -> Look.Dithered(HOT_DENSITY, heat = 1f)
                else -> Look.Settled
            }
        }
        is Scene.Waiting -> {
            val phase = sonarPhase(scene)
            val near = 1f - kotlin.math.abs(distance - phase * reach) / SONAR_WIDTH
            Look.Track(lit = if (near > 0f) near * (1f - phase) else 0f)
        }
        is Scene.Revealing -> {
            val behind = revealRadius(scene, reach) - distance
            when {
                behind < 0f -> Look.Track(lit = 0f)
                behind < HOT_WIDTH -> Look.Dithered(HOT_DENSITY, heat = 1f)
                behind < HOT_WIDTH + SETTLE_WIDTH -> {
                    val cooled = (behind - HOT_WIDTH) / SETTLE_WIDTH
                    Look.Dithered(HOT_DENSITY + (1f - HOT_DENSITY) * cooled, heat = 1f - cooled)
                }
                else -> Look.Settled
            }
        }
    }

    /**
     * Fast then slower, like a ripple on water, but never to a stop: a pure
     * ease-out leaves the last frames nearly identical, which reads as a stall.
     */
    private fun easeOut(t: Float) = 0.4f * t + 0.6f * (1f - (1f - t) * (1f - t))

    // Both rings start just short of the tap and end just past the farthest cell, so no frame is spent idle.
    private fun wipeRadius(scene: Scene.Wiping, reach: Float) =
        -0.5f + (reach + HOT_WIDTH + 1f) * easeOut(scene.progress.coerceIn(0f, 1f))

    private fun revealRadius(scene: Scene.Revealing, reach: Float) =
        -0.5f + (reach + HOT_WIDTH + SETTLE_WIDTH + 0.5f) * easeOut(scene.progress.coerceIn(0f, 1f))

    private fun sonarPhase(scene: Scene.Waiting) = (scene.elapsedMs % SONAR_PERIOD_MS) / SONAR_PERIOD_MS.toFloat()
}
