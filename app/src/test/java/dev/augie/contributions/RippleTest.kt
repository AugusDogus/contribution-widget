package dev.augie.contributions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RippleTest {
    private val tap = TapPoint(0.7f, 0.5f)
    private val reach = 30f
    private val distances = (0..30).map { it.toFloat() }
    private fun looks(scene: Scene) = distances.map { Ripple.look(scene, it, reach) }

    @Test
    fun `a wipe starts settled and ends as empty track everywhere, even the farthest cell`() {
        assertTrue(looks(Scene.Wiping(tap, 0f)).all { it == Look.Settled })
        assertTrue(looks(Scene.Wiping(tap, 1f)).all { it == Look.Track })
    }

    @Test
    fun `a reveal starts as empty track and ends settled everywhere`() {
        assertTrue(looks(Scene.Revealing(tap, 0f)).all { it == Look.Track })
        assertTrue(looks(Scene.Revealing(tap, 1f)).all { it == Look.Settled })
    }

    @Test
    fun `mid-reveal reads settled near the tap, then cooling, then the hot ring, then track`() {
        val rank = looks(Scene.Revealing(tap, 0.4f)).map {
            when (it) {
                Look.Settled -> 0
                is Look.Dithered -> if (it.heat < 1f) 1 else 2
                is Look.Track -> 3
            }
        }
        assertEquals(rank.sorted(), rank)
        assertEquals(setOf(0, 1, 2, 3), rank.toSet())
    }

    @Test
    fun `mid-wipe clears near the tap first`() {
        val rank = looks(Scene.Wiping(tap, 0.3f)).map {
            when (it) {
                is Look.Track -> 0
                is Look.Dithered -> 1
                Look.Settled -> 2
            }
        }
        assertEquals(rank.sorted(), rank)
        assertEquals(setOf(0, 1, 2), rank.toSet())
    }

    @Test
    fun `a pulse is a hot edge with a cooling trail behind it, on plain track`() {
        val scene = Scene.Waiting(tap, 0.5f)
        val ring = Ripple.ring(scene, reach)?.radius ?: error("a pulse in progress draws a ring")
        val looks = looks(scene)
        distances.zip(looks).forEach { (d, look) ->
            val behind = ring - d
            when {
                behind < 0f || behind >= Ripple.HOT_WIDTH + Ripple.SONAR_TRAIL -> assertEquals(Look.Track, look)
                behind < Ripple.HOT_WIDTH -> assertEquals(Look.Dithered(Ripple.HOT_DENSITY, heat = 1f), look)
                else -> assertTrue(look is Look.Dithered && look.heat < 1f)
            }
        }
        // Halfway through, the band is on the grid: track inside, trail, hot edge, track ahead.
        assertTrue(looks.any { it is Look.Dithered && it.heat < 1f })
        assertTrue(looks.any { it is Look.Dithered && it.heat == 1f })
    }

    @Test
    fun `the trail cools steadily away from the edge`() {
        val scene = Scene.Waiting(tap, 0.5f)
        val heats = looks(scene).map { (it as? Look.Dithered)?.heat ?: 0f }
        val ring = Ripple.ring(scene, reach)?.radius ?: error("a pulse in progress draws a ring")
        val trail = distances.zip(heats).filter { (d, _) -> ring - d >= Ripple.HOT_WIDTH && ring - d < Ripple.HOT_WIDTH + Ripple.SONAR_TRAIL }
        assertTrue(trail.size >= 2)
        assertEquals(trail.map { it.second }.sorted(), trail.map { it.second })
    }

    @Test
    fun `a pulse starts and ends as plain track everywhere, so its loop has no seam`() {
        assertTrue(looks(Scene.Waiting(tap, 0f)).all { it == Look.Track })
        assertTrue(looks(Scene.Waiting(tap, 0.9999f)).all { it == Look.Track })
    }

    @Test
    fun `rest draws no ring, nor does a finished reveal`() {
        assertNull(Ripple.ring(Scene.Rest, reach))
        assertNull(Ripple.ring(Scene.Revealing(tap, 1f), reach))
    }

    @Test
    fun `pacing by distance gives a far tap proportionally more frames`() {
        val near = Ripple.frames(span = 19f, pitchesPerSecond = 38f, frameMs = 33, min = 1, max = 100)
        val far = Ripple.frames(span = 38f, pitchesPerSecond = 38f, frameMs = 33, min = 1, max = 100)
        assertEquals(15, near) // half a second
        assertEquals(30, far) // twice the distance, twice the frames: the same speed
    }

    @Test
    fun `pacing stays within its bounds`() {
        assertEquals(10, Ripple.frames(span = 1f, pitchesPerSecond = 38f, frameMs = 33, min = 10, max = 30))
        assertEquals(30, Ripple.frames(span = 500f, pitchesPerSecond = 38f, frameMs = 33, min = 10, max = 30))
    }
}
