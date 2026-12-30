package com.kirora.androidsdk.inapp

import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.ui.platform.ComposeView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kirora.androidsdk.inapp.ui.ModalContent
import com.kirora.androidsdk.inapp.ui.activeColorScheme
import com.kirora.androidsdk.inapp.ui.inAppWindow
import com.kirora.androidsdk.model.KiroraColorScheme
import com.kirora.androidsdk.model.KiroraInAppAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Custom HTML in a real web view, which Robolectric doesn't have (format 6.10). */
@RunWith(AndroidJUnit4::class)
internal class HtmlDeviceTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After
    fun tearDown() {
        scope.cancel()
        activeColorScheme.value = KiroraColorScheme.SYSTEM
    }

    private val opened = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val tracked = java.util.concurrent.CopyOnWriteArrayList<String>()

    private open inner class Hooks : DisplayHooks {
        override fun newReport(type: String) = JsonObject().apply { addProperty("type", type) }
        override fun report(report: JsonObject, own: Boolean) = Unit
        override fun openLink(url: String): Boolean = opened.add(url)
        override fun track(name: String, properties: JsonObject?) {
            tracked.add(name)
        }
        override fun copyText(text: String) = Unit
        override fun requestReview() = Unit
        override suspend fun requestPush(marketingConsent: Boolean) = Unit
        override fun runAction(action: KiroraInAppAction) = true
        override fun fits(stepId: String) = true
        override fun elementPresent(stepId: String) = true
        override val displayedBefore = false
        override fun noteDisplayed() = Unit
        override fun kiroraNow() = System.currentTimeMillis()
        override fun announce(text: String) = Unit
        override fun gone(outcome: InAppPresenter.Shown) = Unit
    }

    private fun delivery(html: String): InAppDelivery {
        val steps = JsonParser.parseString("""[ { "id": "s", "root": { "type": "column", "children": [
            { "type": "html", "id": "h", "title": "Promo" } ] } } ]""") as JsonArray
        steps[0].asJsonObject.getAsJsonObject("root").getAsJsonArray("children")[0].asJsonObject.addProperty("html", html)
        val json = JsonParser.parseString("""{ "format": "1.0", "messageId": "11111111-1111-4111-8111-111111111111",
            "dispatchId": "22222222-2222-4222-8222-222222222222", "revision": 1, "priority": 0, "expiresAt": "2099-01-01T00:00:00.000Z",
            "language": "en", "direction": "ltr", "display": { "mode": "modal" }, "theme": { "colors": {
              "background": { "light": "#FFFFFF", "dark": "#111111" }, "text": { "light": "#111111", "dark": "#FFFFFF" },
              "accent": { "light": "#2E5BDA", "dark": "#8CA8F5" }, "buttonText": { "light": "#FFFFFF", "dark": "#111111" } } } }""").asJsonObject
        json.add("steps", steps)
        return when (val checked = DeliveryCheck.check(json, Allowed(html = true, push = false))) {
            is Checked.Ok -> checked.delivery
            else -> error("not drawable: $checked")
        }
    }

    private fun webView(view: View): WebView? = view as? WebView
        ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { webView(group.getChildAt(it)) } }

    /** The web view's height in dp once it's [wanted], or whatever it is after [LOAD_MS]. */
    private fun heightOf(html: String, wanted: IntRange): Int = ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
        val delivery = delivery(html)
        lateinit var display: MessageDisplay
        scenario.onActivity { activity ->
            display = MessageDisplay(delivery, Hooks(), scope) { android.os.SystemClock.elapsedRealtime() }
            activity.setContentView(ComposeView(activity).apply { setContent { ModalContent(display, MutableTransitionState(true)) } })
        }
        var height = -1
        val until = android.os.SystemClock.elapsedRealtime() + LOAD_MS
        while (height !in wanted && android.os.SystemClock.elapsedRealtime() < until) {
            Thread.sleep(100)
            scenario.onActivity { activity ->
                if (!display.loading) height = webView(activity.window.decorView)?.let { (it.height / it.resources.displayMetrics.density).toInt() } ?: -1
            }
        }
        height
    }

    /** Drawn as [scheme], what the page's `prefers-color-scheme` answers, then again once it's switched to [next]. */
    private fun assertPageFollows(scheme: KiroraColorScheme, next: KiroraColorScheme, inWindow: Boolean) =
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            val delivery = delivery(box)
            activeColorScheme.value = scheme
            lateinit var display: MessageDisplay
            lateinit var root: View
            scenario.onActivity { activity ->
                display = MessageDisplay(delivery, Hooks(), scope) { android.os.SystemClock.elapsedRealtime() }
                if (inWindow) {
                    val window = inAppWindow(activity, "test", {}, {}) { ModalContent(display, MutableTransitionState(true)) }
                    window.show()
                    root = window.window!!.decorView
                } else {
                    activity.setContentView(ComposeView(activity).apply { setContent { ModalContent(display, MutableTransitionState(true)) } })
                    root = activity.window.decorView
                }
            }
            fun assertPage(wanted: String) {
                var answer: String? = null
                val until = android.os.SystemClock.elapsedRealtime() + LOAD_MS
                while (answer != wanted && android.os.SystemClock.elapsedRealtime() < until) {
                    Thread.sleep(100)
                    scenario.onActivity {
                        if (!display.loading) webView(root)?.evaluateJavascript("matchMedia('(prefers-color-scheme: dark)').matches+' '+(window.kept||0)") { answer = it }
                    }
                }
                assertEquals("$scheme to $next, in the SDK's window: $inWindow", wanted, answer)
            }
            fun page(dark: Boolean, kept: Int) = "\"$dark $kept\""
            assertPage(page(scheme == KiroraColorScheme.DARK, 0))
            scenario.onActivity { webView(root)!!.evaluateJavascript("window.kept=1", null) }
            activeColorScheme.value = next
            // The same page, not loaded again.
            assertPage(page(next == KiroraColorScheme.DARK, 1))
        }

    @Test
    fun aPagesOwnDarkStylesFollowTheMessage() {
        for (inWindow in listOf(false, true)) {
            assertPageFollows(KiroraColorScheme.LIGHT, KiroraColorScheme.DARK, inWindow)
            assertPageFollows(KiroraColorScheme.DARK, KiroraColorScheme.LIGHT, inWindow)
        }
    }

    private val box = """<div style="height:120px;background:#e5e9fa">Drawn by a web view</div>"""

    @Test
    fun aDocumentIsAsTallAsItsContent() {
        val height = heightOf("<!doctype html><html><body style=\"margin:0\">$box</body></html>", 118..122)
        assertTrue("was $height", height in 118..122)
    }

    @Test
    fun soIsOneWithoutADoctype() {
        val height = heightOf(box, 118..140)
        assertTrue("was $height", height in 118..140)
    }

    /** Sized by its own view, and a little more: it would grow for ever. */
    @Test
    fun aDocumentAsTallAsItsViewStopsGrowing() {
        // No height ends the wait early, so this is where it settles.
        val height = heightOf("<!doctype html><html><body style=\"min-height:100vh\">$box</body></html>", IntRange.EMPTY)
        assertTrue("was $height", height in 118..250)
    }

    @Test
    fun aClosedSectionTakesNoRoom() {
        val section = """<div style="max-height:0;overflow:hidden"><p style="height:200px">Closed</p></div>"""
        val height = heightOf("<!doctype html><html><body style=\"margin:0\">$box$section</body></html>", 118..122)
        assertTrue("was $height", height in 118..122)
    }

    /** Opened first, as the browser keeps the size its content had. */
    @Test
    fun aDetailsSectionThatClosesTakesNoRoom() {
        val section = """<details id="d" open><summary style="height:20px">More</summary><p style="height:200px;margin:0">Closed</p></details>"""
        val close = "<script>setTimeout(function(){document.getElementById('d').open=false},800)</script>"
        val height = heightOf("<!doctype html><html><body style=\"margin:0\">$box$section$close</body></html>", 138..142)
        assertTrue("was $height", height in 138..142)
    }

    @Test
    fun aDocumentWhosePageFillsItsViewIsAsTallAsItsContent() {
        val height = heightOf("<!doctype html><html><head><style>html,body{height:100%;margin:0}</style></head><body>$box</body></html>", 118..122)
        assertTrue("was $height", height in 118..122)
    }

    /** Its script runs, its bridge is there, and nothing but images and fonts loads. */
    @Test
    fun itsScriptsRunInTheSandbox() {
        val script = "<script>try{localStorage.length;}catch(e){}" +
            "var ok=typeof kirora.perform==='function';" +
            "fetch('https://example.com').then(function(){},function(){if(ok)document.getElementById('b').style.height='77px'})</script>"
        val height = heightOf("<!doctype html><html><body style=\"margin:0\"><div id=\"b\">x</div>$script</body></html>", 76..78)
        assertTrue("was $height", height in 76..78)
    }

    /** Runs [use] on the document's web view once it has loaded, and answers the links it opened. */
    private fun linksAfter(html: String, use: (WebView) -> Boolean): List<String> = ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
        lateinit var display: MessageDisplay
        scenario.onActivity { activity ->
            display = MessageDisplay(delivery(html), Hooks(), scope) { android.os.SystemClock.elapsedRealtime() }
            activity.setContentView(ComposeView(activity).apply { setContent { ModalContent(display, MutableTransitionState(true)) } })
        }
        val until = android.os.SystemClock.elapsedRealtime() + LOAD_MS
        var used = false
        while (!used && android.os.SystemClock.elapsedRealtime() < until) {
            Thread.sleep(200)
            scenario.onActivity { activity -> if (!display.loading && !display.isOpening) used = webView(activity.window.decorView)?.let(use) == true }
        }
        assertTrue("used", used)
        Thread.sleep(1_500)
        opened.toList()
    }

    private val link = "<button id=\"b\" style=\"width:200px;height:80px\" onclick=\"kirora.perform({type:'openUrl',url:'https://example.com/sale'})\">Shop now</button>"

    private val clicksItself = "<script>setInterval(function(){document.getElementById('b').click()},200)</script>"

    @Test
    fun aLinkOpensFromAKeyboard() {
        val links = linksAfter("$link<script>document.getElementById('b').focus()</script>") { view ->
            view.requestFocus()
            view.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER))
            view.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER))
            true
        }
        assertEquals(listOf("https://example.com/sale"), links)
    }

    /**
     * A click from an accessibility service counts as the customer's. The page asks for the link
     * itself, over and over, as the emulator's web view takes such a click but never tells the page.
     */
    @Test
    fun aLinkOpensFromTalkBack() {
        // The page only has nodes for an accessibility service once one is on, as this test's own is.
        val automation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_ENHANCED_WEB_ACCESSIBILITY
        }
        fun button(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? =
            node?.takeIf { it.isClickable && (it.text ?: it.contentDescription)?.contains("Shop now") == true }
                ?: node?.let { n -> (0 until n.childCount).firstNotNullOfOrNull { button(n.getChild(it)) } }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val display = MessageDisplay(delivery(link + clicksItself), Hooks(), scope) { android.os.SystemClock.elapsedRealtime() }
                activity.setContentView(ComposeView(activity).apply { setContent { ModalContent(display, MutableTransitionState(true)) } })
            }
            val until = android.os.SystemClock.elapsedRealtime() + LOAD_MS
            var found: AccessibilityNodeInfo? = null
            while (found == null && android.os.SystemClock.elapsedRealtime() < until) {
                Thread.sleep(300)
                found = button(automation.rootInActiveWindow)
            }
            assertTrue("found", found != null)
            Thread.sleep(1_000)
            assertEquals("not before the click", emptyList<String>(), opened.toList())
            assertTrue("clicked", found!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            Thread.sleep(1_000)
            assertEquals(setOf("https://example.com/sale"), opened.toSet())
        }
    }

    @Test
    fun aLinkNeverOpensFromTheScriptAlone() {
        assertEquals(emptyList<String>(), linksAfter(link + clicksItself) { true })
    }

    /**
     * A document that asks for a link and an event without end, from itself and from a frame inside
     * it, and tries to leave: nothing opens, few events are kept, and the app still answers. Its
     * inline picture is drawn.
     */
    @Test
    fun aHostileDocumentGetsNowhere() {
        val pixel = "data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7"
        val flood = "setInterval(function(){for(var i=0;i<2000;i++){" +
            "KiroraBridge.perform(JSON.stringify({type:'openUrl',url:'https://example.com/sale'}));" +
            "KiroraBridge.perform(JSON.stringify({type:'track',name:'Flood'}));KiroraBridge.height(55)}},50);"
        val frame = "<iframe srcdoc=\"<script>$flood try{top.location='https://example.com'}catch(e){}</script>\"></iframe>"
        val html = "<!doctype html><html><body style='margin:0'><img src='$pixel' width='10' height='10'>$frame<script>$flood</script></body></html>"
        val links = linksAfter(html) { view -> view.url.let { it == null || it.startsWith("about:") || it.startsWith("data:") } }
        assertEquals(emptyList<String>(), links)
        assertTrue("$tracked", tracked.size <= MessageDisplay.HTML_TRACKS)
        // The main thread still runs what it's given.
        val answered = java.util.concurrent.CountDownLatch(1)
        android.os.Handler(android.os.Looper.getMainLooper()).post { answered.countDown() }
        assertTrue(answered.await(5, java.util.concurrent.TimeUnit.SECONDS))
    }

    @Test
    fun itGetsShorterWithItsContent() {
        val shrink = "<script>setTimeout(function(){document.getElementById('b').style.height='40px'},800)</script>"
        val height = heightOf("<!doctype html><html><body style=\"margin:0\"><div id=\"b\" style=\"height:200px\">x</div>$shrink</body></html>", 38..42)
        assertTrue("was $height", height in 38..42)
    }

    private companion object {
        /** Long enough for an emulator that has just started to load its web view. */
        const val LOAD_MS = 30_000L
    }
}
