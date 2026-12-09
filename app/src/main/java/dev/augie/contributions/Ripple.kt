package dev.augie.contributions

import kotlin.math.roundToInt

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
    /**
     * [phase] runs 0 until 1 through one sonar pulse: a hot edge like the
     * wipe's with a trail cooling back to track, from the tap to past the
     * farthest cell, so pulses loop without a seam.
     */
    data class Waiting(val tap: TapPoint, val phase: Float) : Scene
    data class Revealing(val tap: TapPoint, val progress: Float) : Scene
}

/** How one cell draws in a [Scene]. */
sealed interface Look {
    /** The resting solid cell. */
    data object Settled : Look

    /** A 4x4 dot dither of the cell at [density], tinted toward white by [heat] (0..1). */
    data class Dithered(val density: Float, val heat: Float) : Look

    /** The empty dot track. */
    data object Track : Look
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

    /** Pitches behind the sonar's hot edge spent cooling back to track. */
    const val SONAR_TRAIL = 5f

    fun ring(scene: Scene, reach: Float): Ring? = when (scene) {
        Scene.Rest -> null
        is Scene.Wiping -> Ring(wipeRadius(scene, reach), Ring.Tint.White, alpha = 0.35f)
        is Scene.Waiting -> Ring(sonarRadius(scene, reach), Ring.Tint.White, alpha = 0.35f)
        is Scene.Revealing -> Ring(revealRadius(scene, reach), Ring.Tint.Accent, alpha = 0.35f)
            .takeIf { scene.progress < 1f }
    }

    fun look(scene: Scene, distance: Float, reach: Float): Look = when (scene) {
        Scene.Rest -> Look.Settled
        is Scene.Wiping -> {
            val passed = wipeRadius(scene, reach) - distance
            when {
                passed > HOT_WIDTH -> Look.Track
                passed > 0f -> Look.Dithered(HOT_DENSITY, heat = 1f)
                else -> Look.Settled
            }
        }
        is Scene.Waiting -> {
            val behind = sonarRadius(scene, reach) - distance
            when {
                behind < 0f -> Look.Track
                behind < HOT_WIDTH -> Look.Dithered(HOT_DENSITY, heat = 1f)
                behind < HOT_WIDTH + SONAR_TRAIL -> {
                    // Thinning and cooling together, down to nothing over the track.
                    val left = 1f - (behind - HOT_WIDTH) / SONAR_TRAIL
                    Look.Dithered(HOT_DENSITY * left, heat = left)
                }
                else -> Look.Track
            }
        }
        is Scene.Revealing -> {
            val behind = revealRadius(scene, reach) - distance
            when {
                behind < 0f -> Look.Track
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

    private fun sonarPhase(scene: Scene.Waiting) = scene.phase.mod(1f)

    /** The sonar eases out like the reveal, so the pulse reads as a lighter reveal, not a flat crawl. */
    private fun sonarRadius(scene: Scene.Waiting, reach: Float) = -0.5f + sonarSpan(reach) * easeOut(sonarPhase(scene))

    /** Pitches a sonar pulse's edge travels, tap to where its trail has cleared the farthest cell. */
    fun sonarSpan(reach: Float) = reach + HOT_WIDTH + SONAR_TRAIL + 1f

    /** Pitches a wipe's ring travels, tap to past the farthest cell (see [wipeRadius]). */
    fun wipeSpan(reach: Float) = reach + HOT_WIDTH + 1f

    /**
     * Frames for a ring crossing [span] pitches at [pitchesPerSecond], kept
     * within [min]..[max]. A ring paced by distance, not a fixed time, moves
     * at the same speed wherever the tap lands: a fixed time made far taps
     * race across the grid and near ones crawl.
     */
    fun frames(span: Float, pitchesPerSecond: Float, frameMs: Long, min: Int, max: Int): Int =
        (span / pitchesPerSecond * 1000f / frameMs).roundToInt().coerceIn(min, max)
}
