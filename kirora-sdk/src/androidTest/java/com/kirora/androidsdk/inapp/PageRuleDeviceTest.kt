package com.kirora.androidsdk.inapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Screen rules with Android's own regular expressions, which aren't the ones unit tests run with. */
@RunWith(AndroidJUnit4::class)
internal class PageRuleDeviceTest {

    @Test
    fun aSlowPatternNeverHoldsTheAppUp() {
        val slow = PageRule("any", "", Regex("(a+)+b"))
        val start = System.nanoTime()
        assertNull(slow.matches("a".repeat(26)))
        val took = (System.nanoTime() - start) / 1_000_000
        // Under 45 ms, the pattern wasn't slow here and nothing was tested.
        assertTrue("took $took ms", took in 45..1_000)
        assertEquals(true, PageRule("any", "", Regex("^Shop/\\d+$")).matches("Shop/42"))
    }
}
