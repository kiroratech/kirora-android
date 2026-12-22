package com.kirora.androidsdk.inapp

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import com.google.gson.JsonParser
import com.kirora.androidsdk.inapp.ui.InboxActions
import com.kirora.androidsdk.inapp.ui.InboxPanel
import com.kirora.androidsdk.model.KiroraInboxState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The panel's list: older pages at its end, and pulling down to refresh. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class InboxPanelTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private var loads = 0
    private var retries = 0
    private var works = true

    private val actions = object : InboxActions {
        override fun open(messageId: String, button: Int?, onInApp: () -> Unit) = Unit
        override fun setRead(messageId: String, read: Boolean, failed: () -> Unit) = Unit
        override fun readAll(failed: () -> Unit) = Unit
        override fun delete(messageId: String, failed: () -> Unit) = Unit
        override fun close() = Unit
        override fun retry() { retries++ }
        // As a page that fails: nothing is added.
        override fun loadMore(done: (Boolean) -> Unit) { loads++; done(works) }
    }

    private fun view(count: Int, hasMore: Boolean, offline: Boolean = false): InboxView {
        val messages = (1..count).map { n ->
            val id = "10000000-0000-4000-8000-" + n.toString().padStart(12, '0')
            val json = """{"delivery":{"format":"1.0","messageId":"$id","dispatchId":"88888888-8888-4888-8888-888888888888","revision":1,
                "priority":0,"expiresAt":"2099-01-01T00:00:00.000Z","language":"en","direction":"ltr",
                "display":{"mode":"inbox","title":"Message $n","sentAt":"2026-12-20T09:00:00.000Z"}},"read":true,"deletable":true}"""
            InboxView.message(InboxEntry.of(JsonParser.parseString(json).asJsonObject)!!)!!
        }
        return InboxView(KiroraInboxState(0, messages, hasMore), null, loaded = true, offline = offline)
    }

    private fun show(view: InboxView) = mutableStateOf(view).also { state ->
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContentView(ComposeView(activity).apply { setContent { InboxPanel(state.value, actions) } })
        rule.waitForIdle()
    }

    private val list get() = rule.onNode(hasScrollToIndexAction(), useUnmergedTree = true)

    @Test
    fun olderMessagesLoadNearTheEndAndAFailedPageAgainOnTheNextScroll() {
        show(view(40, hasMore = true))
        assertEquals("not at the top", 0, loads)
        list.performScrollToIndex(40)
        rule.waitForIdle()
        val first = loads
        assertTrue("asked for at the end: $first", first >= 1)
        list.performTouchInput { swipeDown(startY = centerY, endY = centerY + 40f) }
        list.performTouchInput { swipeUp(startY = centerY, endY = centerY - 40f) }
        rule.waitForIdle()
        assertTrue("again on the next scroll: $loads", loads > first)
    }

    @Test
    fun nothingLoadsAtTheEndOfAWholeInbox() {
        show(view(40, hasMore = false))
        list.performScrollToIndex(39)
        rule.waitForIdle()
        assertEquals(0, loads)
    }

    @Test
    fun aShortListLoadsOlderMessagesAtOnce() {
        show(view(2, hasMore = true))
        assertTrue("$loads", loads >= 1)
    }

    @Test
    fun aPageThatFailsInAShortListOffersToTryAgain() {
        works = false
        show(view(2, hasMore = true))
        rule.waitForIdle()
        assertEquals("not over and over", 1, loads)
        works = true
        rule.onNodeWithText("Try again").performClick()
        rule.waitForIdle()
        assertEquals(2, loads)
    }

    @Test
    fun pullingDownReconnectsWhileOffline() {
        val state = show(view(40, hasMore = false, offline = true))
        list.performTouchInput { swipeDown(startY = top + 10f, endY = bottom - 10f, durationMillis = 400) }
        rule.waitUntil(5_000) { retries == 1 }
        state.value = view(40, hasMore = false)
        rule.waitForIdle()
    }

    @Test
    fun pullingDownWhileCurrentAsksForNothing() {
        show(view(40, hasMore = false))
        list.performTouchInput { swipeDown(startY = top + 10f, endY = bottom - 10f, durationMillis = 400) }
        rule.waitForIdle()
        assertEquals(0, retries)
    }
}
