package com.kirora.androidsdk.inapp

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.platform.ComposeView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kirora.androidsdk.inapp.ui.BannerContent
import com.kirora.androidsdk.model.KiroraInAppAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A banner swiped with real touches, which move with it as they don't in Robolectric. */
@RunWith(AndroidJUnit4::class)
internal class BannerSwipeDeviceTest {
    private val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After
    fun tearDown() = scope.cancel()

    private val hooks = object : DisplayHooks {
        override fun newReport(type: String) = JsonObject()
        override fun report(report: JsonObject, own: Boolean) = Unit
        override fun openLink(url: String) = true
        override fun track(name: String, properties: JsonObject?) = Unit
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

    private fun banner(): MessageDisplay {
        val json = JsonParser.parseString(
            """
            { "format": "1.0", "messageId": "11111111-1111-4111-8111-111111111111", "dispatchId": "22222222-2222-4222-8222-222222222222",
              "revision": 1, "priority": 200000000000, "expiresAt": "2099-01-01T00:00:00.000Z", "language": "en", "direction": "ltr",
              "display": { "mode": "banner", "position": "top" },
              "theme": { "colors": { "background": { "light": "#FFFFFF", "dark": "#111111" }, "text": { "light": "#111111", "dark": "#FFFFFF" },
                "accent": { "light": "#2E5BDA", "dark": "#8CA8F5" }, "buttonText": { "light": "#FFFFFF", "dark": "#111111" } } },
              "steps": [ { "id": "main", "root": { "type": "column", "padding": 16, "gap": 12, "children": [
                { "type": "text", "text": "Welcome back" }, { "type": "text", "text": "How was your visit today?" },
                { "type": "button", "id": "ok", "text": "OK", "actions": [ { "type": "dismiss" } ] } ] } } ] }
            """
        ).asJsonObject
        val delivery = (DeliveryCheck.check(json, Allowed.NONE) as Checked.Ok).delivery
        return MessageDisplay(delivery, hooks, scope) { SystemClock.elapsedRealtime() }
    }

    private fun touch(downAt: Long, action: Int, y: Float) {
        val event = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, 400f, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        assertTrue(uiAutomation.injectInputEvent(event, true))
        event.recycle()
    }

    /** Slowly, so it's how far it goes that closes the banner, not its speed. */
    private fun swipeUp(from: Float) {
        val downAt = SystemClock.uptimeMillis()
        touch(downAt, MotionEvent.ACTION_DOWN, from)
        for (step in 1..12) {
            Thread.sleep(40)
            touch(downAt, MotionEvent.ACTION_MOVE, from - step * 20f)
        }
        // Still at the end: no speed left.
        repeat(5) {
            Thread.sleep(40)
            touch(downAt, MotionEvent.ACTION_MOVE, from - 240f)
        }
        touch(downAt, MotionEvent.ACTION_UP, from - 240f)
        Thread.sleep(800)
    }

    /** Draws a banner some way down the screen; [act] gets where its words are. */
    private fun withBanner(act: (MessageDisplay, wordsAt: Float) -> Unit) {
        val display = banner()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            Thread.sleep(1_000)
            val at = IntArray(2)
            scenario.onActivity { activity ->
                val frame = FrameLayout(activity)
                activity.setContentView(frame)
                val view = ComposeView(activity).apply { setContent { BannerContent(display, MutableTransitionState(true), PaddingValues()) {} } }
                frame.addView(view, FrameLayout.LayoutParams(-1, -2).apply { topMargin = 700 })
                display.opened()
                frame.getLocationOnScreen(at)
            }
            act(display, at[1] + 800f)
        }
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 5_000
        while (!condition() && SystemClock.elapsedRealtime() < until) Thread.sleep(2)
        assertTrue(what, condition())
    }

    @Test
    fun itFollowsTheFingerAndCloses() = withBanner { display, wordsAt ->
        waitFor("opening") { display.isOpening }
        waitFor("open") { !display.isOpening }
        swipeUp(wordsAt)
        assertTrue(display.isGone)
    }

    @Test
    fun aSwipeThatStartsAsItOpensDoesNotCloseIt() = withBanner { display, wordsAt ->
        waitFor("opening") { display.isOpening }
        swipeUp(wordsAt)
        assertTrue("touched as it opened", display.wasTouchedAsItOpened)
        assertFalse(display.isGone)
        swipeUp(wordsAt)
        assertTrue("a later one closes it", display.isGone)
    }
}
