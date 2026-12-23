package com.kirora.androidsdk.inapp

import com.kirora.androidsdk.inapp.ui.sandboxed
import org.junit.Assert.assertTrue
import org.junit.Test

/** Custom HTML's content policy comes before anything of the document's own (format 17.4). */
internal class HtmlPolicyTest {
    private val policy = "<meta http-equiv=\"Content-Security-Policy\""

    @Test
    fun thePolicyComesFirstEvenBeforeAHeaderOrAScript() {
        for (document in listOf(
            "<body><header>Hi</header><script>new WebSocket('wss://x')</script></body>",
            "<script>fetch('https://x')</script><head></head><body></body>",
            "<html><head><title>T</title></head><body></body></html>"
        )) {
            val sandboxed = sandboxed(document)
            // After the doctype it lacks, and before anything of its own.
            assertTrue(sandboxed, sandboxed.startsWith("<!doctype html>$policy"))
            assertTrue(sandboxed.endsWith(document))
        }
    }

    @Test
    fun aDoctypeStaysFirst() {
        val sandboxed = sandboxed("<!DOCTYPE html><header>Hi</header>")
        assertTrue(sandboxed, sandboxed.startsWith("<!DOCTYPE html>$policy"))
    }
}
