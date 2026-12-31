package com.kirora.androidsdk.inapp

import com.kirora.androidsdk.inapp.ui.tooltipSide
import org.junit.Assert.assertEquals
import org.junit.Test

/** Correction 19: the side asked for while it fits, with a 14 gap and a 12 edge margin; otherwise the side with most room. */
internal class TooltipSideTest {
    private fun room(top: Int, bottom: Int, start: Int, end: Int) = linkedMapOf("top" to top, "bottom" to bottom, "start" to start, "end" to end)

    @Test
    fun aSideIsKeptOnlyWhenTheTooltipGapAndMarginFit() {
        // A 120-high tooltip fits above with exactly 146 of room, but not with 145.
        assertEquals("top", tooltipSide("top", room(146, 400, 0, 0), 200, 120, 14 + 12))
        assertEquals("bottom", tooltipSide("top", room(145, 400, 0, 0), 200, 120, 14 + 12))
        // Start and end compare the tooltip's width.
        assertEquals("end", tooltipSide("end", room(0, 0, 0, 226), 200, 120, 26))
        assertEquals("top", tooltipSide("end", room(300, 100, 0, 225), 200, 120, 26))
    }

    @Test
    fun aSideIsAlwaysGivenEvenWithNoRoomKnown() {
        assertEquals("bottom", tooltipSide("auto", emptyMap(), 200, 120, 26))
    }

    @Test
    fun autoTakesTheSideWithMostRoomAndTiesGoTopBottomStartEnd() {
        assertEquals("start", tooltipSide("auto", room(10, 20, 300, 40), 200, 120, 26))
        assertEquals("top", tooltipSide("auto", room(200, 200, 200, 200), 200, 120, 26))
        assertEquals("bottom", tooltipSide("auto", room(100, 200, 200, 200), 200, 120, 26))
        assertEquals("start", tooltipSide("auto", room(100, 100, 200, 200), 200, 120, 26))
    }
}
