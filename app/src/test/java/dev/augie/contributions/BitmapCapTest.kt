package dev.augie.contributions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BitmapCapTest {
    @Test
    fun `reads the cap from the rejection a Pixel 8 Pro actually sent`() {
        val message = "RemoteViews for widget update exceeds maximum bitmap memory usage (used: 17081064, max: 13571712)"
        assertEquals(13_571_712L, BitmapCap.parse(message))
    }

    @Test
    fun `other errors teach nothing`() {
        assertNull(BitmapCap.parse("Unknown widget id 25"))
        assertNull(BitmapCap.parse(null))
    }

    @Test
    fun `a learned cap is used more fully than a guessed one`() {
        assertEquals(0.85 * 1000, BitmapCap.Learned(1000.0).usable, 0.001)
        assertEquals(0.5 * 1000, BitmapCap.Guessed(1000.0).usable, 0.001)
    }
}
