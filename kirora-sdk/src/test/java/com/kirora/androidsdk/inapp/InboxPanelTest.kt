package com.kirora.androidsdk.inapp

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kirora.androidsdk.inapp.ui.InboxActions
import com.kirora.androidsdk.inapp.ui.InboxPanel
import com.kirora.androidsdk.model.KiroraInboxState
import com.kirora.androidsdk.ui.InAppInboxUi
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
    private val opened = mutableListOf<String>()

    private val actions = object : InboxActions {
        override fun open(messageId: String, button: Int?, onInApp: () -> Unit) { opened += messageId }
        override fun setRead(messageId: String, read: Boolean, failed: () -> Unit) = Unit
        override fun readAll(failed: () -> Unit) = Unit
        override fun delete(messageId: String, failed: () -> Unit) = Unit
        override fun close() = Unit
        override fun retry() { retries++ }
        // As a page that fails: nothing is added.
        override fun loadMore(done: (Boolean) -> Unit) { loads++; done(works) }
    }

    private fun view(count: Int, hasMore: Boolean, offline: Boolean = false, direction: String = "ltr", body: String? = "Body", buttonTitle: String? = null, look: JsonObject? = null): InboxView {
        val bodyField = body?.let { """"body":"$it",""" }.orEmpty()
        val buttonsField = buttonTitle?.let { """"buttons":[{"title":"$it","url":"https://example.com"}],""" }.orEmpty()
        val messages = (1..count).map { n ->
            val id = "10000000-0000-4000-8000-" + n.toString().padStart(12, '0')
            val json = """{"delivery":{"format":"1.0","messageId":"$id","dispatchId":"88888888-8888-4888-8888-888888888888","revision":1,
                "priority":0,"expiresAt":"2099-01-01T00:00:00.000Z","language":"en","direction":"$direction",
                "display":{"mode":"inbox","title":"Message $n",$bodyField$buttonsField"sentAt":"2026-12-20T09:00:00.000Z"}},"read":true,"deletable":true}"""
            InboxView.message(InboxEntry.of(JsonParser.parseString(json).asJsonObject)!!)!!
        }
        return InboxView(KiroraInboxState(0, messages, hasMore), look, loaded = true, offline = offline)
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
    fun eachMessageIsLaidOutInItsOwnDirection() {
        val messages = listOf("ltr", "rtl").map { direction ->
            view(if (direction == "rtl") 2 else 1, hasMore = false, direction = direction).state.messages.last()
        }
        show(InboxView(KiroraInboxState(0, messages, false), null, loaded = true))
        val leftToRight = rule.onNodeWithContentDescription("Options for Message 1").getBoundsInRoot()
        val rightToLeft = rule.onNodeWithContentDescription("Options for Message 2").getBoundsInRoot()
        assertTrue("at the right: $leftToRight", leftToRight.left > 180.dp)
        assertTrue("at the left: $rightToLeft", rightToLeft.right < 180.dp)
    }

    @Test
    fun onlyTheTitleMakesRoomForTheOptionsButton() {
        val shown = show(view(1, hasMore = false))
        for (direction in listOf("ltr", "rtl")) {
            opened.clear()
            val body = "The body of a message that is long enough to fill several lines of its row. ".repeat(3).trim()
            val inbox = view(1, hasMore = false, direction = direction, body = body)
            shown.value = inbox
            rule.waitForIdle()
            val options = rule.onNodeWithContentDescription("Options for Message 1").getBoundsInRoot()
            val text = rule.onNodeWithText(body, useUnmergedTree = true)
            val bounds = text.getBoundsInRoot()
            assertEquals("the tap area", 48f, (options.right - options.left).value, 0.5f)
            assertEquals("the tap area", 48f, (options.bottom - options.top).value, 0.5f)
            val isRightToLeft = direction == "rtl"
            assertEquals("to 16 from the edge", if (isRightToLeft) 16f else 344f, (if (isRightToLeft) bounds.left else bounds.right).value, 0.5f)
            // The middle of the body's first line, right under the button.
            text.performTouchInput { click(Offset(if (isRightToLeft) 12.dp.toPx() else width - 12.dp.toPx(), 11.dp.toPx())) }
            rule.waitForIdle()
            assertEquals("the message opens: $direction", listOf(inbox.state.messages.single().messageId), opened)
        }
    }

    @Test
    fun withNoBodyAButtonStartsBelowTheOptionsButton() {
        val title = "A button with a title long enough to fill the whole width of its message"
        show(view(1, hasMore = false, body = null, buttonTitle = title))
        val options = rule.onNodeWithContentDescription("Options for Message 1").getBoundsInRoot()
        val button = rule.onNodeWithText(title).getBoundsInRoot()
        assertTrue("under it: $button $options", button.right > options.left)
        assertTrue("clear of it: $button $options", button.top.value >= options.bottom.value - 0.5f)
    }

    @Test
    fun setLanguageChangesAnOpenInboxAtOnce() {
        val labels = """{"settings":{"labels":{"title":{"en":"Inbox","fr":"Boîte de réception","pt":"Caixa de entrada"}}}}"""
        try {
            show(view(1, hasMore = false, look = JsonParser.parseString(labels).asJsonObject))
            rule.onNodeWithText("Inbox").assertExists()
            for ((language, title) in listOf("pt-BR" to "Caixa de entrada", "fr" to "Boîte de réception", "ja" to "Inbox")) {
                InAppInboxUi.language.value = language
                rule.waitForIdle()
                rule.onNodeWithText(title).assertExists()
            }
        } finally {
            InAppInboxUi.language.value = null
        }
    }

    @Test
    fun pullingDownWhileCurrentAsksForNothing() {
        show(view(40, hasMore = false))
        list.performTouchInput { swipeDown(startY = top + 10f, endY = bottom - 10f, durationMillis = 400) }
        rule.waitForIdle()
        assertEquals(0, retries)
    }
}
