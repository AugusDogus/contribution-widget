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
        assertTrue(looks(Scene.Wiping(tap, 1f)).all { it == Look.Track(lit = 0f) })
    }

    @Test
    fun `a reveal starts as empty track and ends settled everywhere`() {
        assertTrue(looks(Scene.Revealing(tap, 0f)).all { it == Look.Track(lit = 0f) })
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
    fun `sonar lights only cells near its ring`() {
        // Half a period in (an exact number of ms), the ring is halfway out.
        val scene = Scene.Waiting(tap, Ripple.SONAR_PERIOD_MS / 2)
        val lit = looks(scene).map { (it as Look.Track).lit }
        val ring = reach / 2
        distances.zip(lit).forEach { (d, l) ->
            if (kotlin.math.abs(d - ring) >= 1.5f) assertEquals(0f, l) else assertTrue(l > 0f)
        }
        assertEquals(ring, Ripple.ring(scene, reach)?.radius)
    }

    @Test
    fun `rest draws no ring, nor does a finished reveal`() {
        assertNull(Ripple.ring(Scene.Rest, reach))
        assertNull(Ripple.ring(Scene.Revealing(tap, 1f), reach))
    }
}
