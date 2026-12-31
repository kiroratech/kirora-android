package com.kirora.androidsdk.inapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** How a message's screen rules match (format 4.4). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class PageRuleTest {

    @Test
    fun anAsteriskIsAnyTextIncludingNone() {
        fun matches(value: String, screen: String) = PageRule("any", value, null).matches(screen) == true
        val right = listOf(
            "Home" to "Home", "*" to "", "*" to "Home", "Shop*" to "Shop", "Shop*" to "Shop/Shoes", "*Shoes" to "Shop/Shoes",
            "Shop*Shoes" to "ShopShoes", "a*b*c" to "a-b-b-c", "*b*" to "abc", "a**c" to "abc"
        )
        val wrong = listOf(
            "Home" to "home", "Home" to "Home2", "Shop*" to "My Shop", "a*a" to "a", "ab*bc" to "abc", "a*b*c" to "a-c", "*bb*b" to "abb", "a.c" to "abc"
        )
        assertEquals(emptyList<Any>(), right.filterNot { matches(it.first, it.second) })
        assertEquals(emptyList<Any>(), wrong.filter { matches(it.first, it.second) })
    }

    @Test
    fun aSlowPatternCantTellAndNeverHoldsTheAppUp() {
        // The group's reference keeps Java from remembering what it tried, so each letter doubles the work.
        val slow = PageRule("any", "", Regex("(a+)+\\1b"))
        val name = "a".repeat(26)
        val start = System.nanoTime()
        assertNull(slow.matches(name))
        assertNull("not waited for again", slow.matches(name))
        assertNull("nor run beside itself", slow.matches("aab"))
        val took = (System.nanoTime() - start) / 1_000_000
        assertTrue("took $took ms", took in 45..1_000)

        val quick = PageRule("any", "", Regex("^Shop/\\d+$"))
        assertEquals(true, quick.matches("Shop/42"))
        assertEquals(false, quick.matches("Shop/shoes"))
    }

    @Test
    fun rulesWithTheSamePatternCheckedAtOnceAllMatch() {
        val rules = List(8) { PageRule("any", "", Regex("^Ho.*e$")) }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        repeat(50) { n ->
            val answers = rules.map { rule -> pool.submit<Boolean?> { rule.matches("Home-$n-e") } }.map { it.get() }
            assertTrue("$answers", answers.all { it == true })
        }
        pool.shutdown()
    }
}
