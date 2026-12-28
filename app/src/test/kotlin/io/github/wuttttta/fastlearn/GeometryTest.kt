package io.github.wuttttta.fastlearn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryTest {
    @Test
    fun `a box maps one to one when the view covers the screen`() {
        val map = ScreenMap(1080, 2400, 1080, 2400, 0, 0)
        assertEquals(Box(100, 200, 300, 500), map.toImage(100f, 200f, 300f, 500f))
        assertEquals("any drag direction", Box(100, 200, 300, 500), map.toImage(300f, 500f, 100f, 200f))
    }

    @Test
    fun `an offset view and a scaled image are accounted for`() {
        val map = ScreenMap(2400, 1080, 1200, 540, 50, 10)
        assertEquals(Box(100, 20, 300, 220), map.toImage(0f, 0f, 100f, 100f))
        assertEquals(listOf(-50f, -10f, 1150f, 530f), map.imageInView().toList())
    }

    @Test
    fun `boxes stay inside the image and are never empty`() {
        val map = ScreenMap(1080, 2400, 1080, 2400, 0, 0)
        assertEquals(Box(0, 0, 1080, 2400), map.toImage(-20f, -5f, 2000f, 9000f))
        val corner = map.toImage(5000f, 5000f, 5000f, 5000f)
        assertEquals(1, corner.width)
        assertEquals(1, corner.height)
    }

    @Test
    fun `the panel goes to the side away from the mark`() {
        assertTrue(panelGoesOnTop(Box(0, 1500, 10, 2300), 2400))
        assertFalse(panelGoesOnTop(Box(0, 100, 10, 900), 2400))
        assertFalse(panelGoesOnTop(null, 2400))
    }

    @Test
    fun `detail keeps full resolution within the model's limits`() {
        assertEquals(900 to 600, ImageSize.detail(900, 600))
        assertEquals(1080 to 2400, ImageSize.detail(1080, 2400))
        for ((w, h) in listOf(1344 to 2992, 2992 to 1344, 2000 to 2000, 5000 to 300)) {
            val (sw, sh) = ImageSize.detail(w, h)
            assertTrue("$sw x $sh", maxOf(sw, sh) <= 2576 && ImageSize.tokens(sw, sh) <= 4784)
            assertTrue("not shrunk more than needed: $sw x $sh", maxOf(sw, sh) >= 1900)
            assertEquals(w.toFloat() / h, sw.toFloat() / sh, 0.3f)
        }
    }

    @Test
    fun `tiny marks are enlarged`() {
        assertEquals(900 to 200, ImageSize.detail(450, 100))
        assertEquals(150 to 90, ImageSize.detail(50, 30))
        assertEquals(450 to 1000, ImageSize.overview(1080, 2400))
    }

    @Test
    fun `the bubble rests outside the panel`() {
        assertEquals("no panel", 800, clearOf(null, 800, 100, 0, 2000))
        assertEquals("not touched", 1200, clearOf(0..1000, 1200, 100, 0, 2000))
        assertEquals("below a top panel", 1001, clearOf(0..1000, 800, 100, 0, 2000))
        assertEquals("above a bottom panel", 900, clearOf(1000..2000, 950, 100, 0, 2000))
        assertEquals("no room: stays on screen", 1900, clearOf(0..1990, 800, 100, 0, 2000))
    }

    @Test
    fun `the microphone switch stays next to the bubble`() {
        assertEquals("below", 905, beside(800, 100, 80, 5, null, 0, 2000))
        assertEquals("above at the bottom edge", 1815, beside(1900, 100, 80, 5, null, 0, 2000))
        assertEquals("above a panel", 815, beside(900, 100, 80, 5, 1000..2000, 0, 2000))
        assertEquals("below a panel", 1106, beside(1001, 100, 80, 5, 0..1000, 0, 2000))
        assertEquals("room nowhere", null, beside(0, 100, 80, 5, 100..2000, 0, 2000))
    }

    @Test
    fun `only pure black counts as blocked`() {
        val black = 0xFF000000.toInt()
        assertTrue(isAllBlack(sequenceOf(IntArray(1000) { black }, IntArray(1000) { black })))
        assertFalse("a dark theme", isAllBlack(sequenceOf(IntArray(1000) { 0xFF010101.toInt() })))
        assertFalse("white text on black", isAllBlack(sequenceOf(IntArray(1000) { if (it % 50 == 0) -1 else black })))
        assertFalse(isAllBlack(emptySequence()))
    }
}
