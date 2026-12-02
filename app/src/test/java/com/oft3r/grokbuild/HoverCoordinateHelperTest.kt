package com.oft3r.grokbuild

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HoverCoordinateHelperTest {

    @Test
    fun `toNormalizedPoint accounts for window top caption offset and bounds`() {
        val pt = HoverCoordinateHelper.toNormalizedPoint(
            windowX = 500f,
            windowY = 140f,
            viewLeftInWindow = 0,
            viewTopInWindow = 40,
            viewWidth = 1000,
            viewHeight = 500
        )
        assertNotNull(pt)
        assertEquals(0.5f, pt!!.x, 0.0001f)
        assertEquals(0.2f, pt.y, 0.0001f)

        // Point inside caption bar above WebView must return null
        assertNull(
            HoverCoordinateHelper.toNormalizedPoint(
                windowX = 500f,
                windowY = 20f,
                viewLeftInWindow = 0,
                viewTopInWindow = 40,
                viewWidth = 1000,
                viewHeight = 500
            )
        )

        // Zero-sized view must return null
        assertNull(
            HoverCoordinateHelper.toNormalizedPoint(
                windowX = 10f,
                windowY = 10f,
                viewLeftInWindow = 0,
                viewTopInWindow = 0,
                viewWidth = 0,
                viewHeight = 500
            )
        )
    }

    @Test
    fun `isSignificantMove deduplicates micro-jitter and passes meaningful motion`() {
        val start = NormalizedPoint(0.25f, 0.50f)
        assertTrue(HoverCoordinateHelper.isSignificantMove(null, start))
        assertFalse(HoverCoordinateHelper.isSignificantMove(start, NormalizedPoint(0.2501f, 0.5001f)))
        assertTrue(HoverCoordinateHelper.isSignificantMove(start, NormalizedPoint(0.26f, 0.50f)))
    }

    @Test
    fun `formatJsHoverCall always uses dot decimal separator even under Spanish locale`() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("es-ES"))
            val js = HoverCoordinateHelper.formatJsHoverCall(NormalizedPoint(0.125f, 0.75f))
            assertEquals(
                "window.__androidHoverMove && window.__androidHoverMove(0.12500,0.75000)",
                js
            )
        } finally {
            Locale.setDefault(previous)
        }
    }
}
