package com.kirora.androidsdk.inapp

import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.google.gson.JsonParser
import com.kirora.androidsdk.inapp.ui.InboxActions
import com.kirora.androidsdk.inapp.ui.MenuPosition
import com.kirora.androidsdk.inapp.ui.closingOnLinks
import com.kirora.androidsdk.model.KiroraInboxState
import com.kirora.androidsdk.ui.InAppInboxUi
import com.kirora.androidsdk.ui.KiroraInbox
import com.kirora.androidsdk.ui.KiroraInboxView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The inbox list an app places in its own screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class PlacedInboxTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val calls = ArrayList<String>()
    private var failing = false
    private var more: ((Boolean) -> Unit) -> Unit = { it(true) }
    private val activity by lazy { Robolectric.buildActivity(ComponentActivity::class.java).setup().get() }

    @Before
    fun setUp() {
        org.robolectric.shadows.ShadowLog.stream = System.out
        val actions = object : InboxActions {
            override fun open(messageId: String, button: Int?, onInApp: () -> Unit) { calls += "open" }
            override fun setRead(messageId: String, read: Boolean, failed: () -> Unit) { calls += "read $read" }
            override fun readAll(failed: () -> Unit) { calls += "readAll" }
            override fun delete(messageId: String, failed: () -> Unit) { calls += "delete"; if (failing) failed() }
            override fun close() { calls += "close" }
            override fun retry() { calls += "retry" }
            override fun loadMore(done: (Boolean) -> Unit) { calls += "more"; more(done) }
        }
        InAppInboxUi.actions = { actions }
    }

    @After
    fun tearDown() {
        InAppInboxUi.actions = null
        InAppInboxUi.view.value = InboxView.EMPTY
    }

    private fun view(count: Int, hasMore: Boolean = false, loaded: Boolean = true, offline: Boolean = false, from: Int = 1, read: Boolean = false): InboxView {
        val messages = (from until from + count).map { n ->
            val id = "10000000-0000-4000-8000-" + n.toString().padStart(12, '0')
            InboxView.message(InboxEntry.of(JsonParser.parseString("""{"delivery":{"format":"1.0","messageId":"$id","dispatchId":"88888888-8888-4888-8888-888888888888","revision":1,
                "priority":0,"expiresAt":"2099-01-01T00:00:00.000Z","language":"en","direction":"ltr",
                "display":{"mode":"inbox","title":"Message $n","sentAt":"2026-12-20T09:00:00.000Z"}},"read":$read,"deletable":true}""").asJsonObject)!!)!!
        }
        return InboxView(KiroraInboxState(count, messages, hasMore), null, loaded = loaded, offline = offline)
    }

    private fun show(view: InboxView, content: @Composable () -> Unit = { KiroraInbox() }) {
        InAppInboxUi.view.value = view
        activity.setContentView(ComposeView(activity).apply { setContent(content) })
        rule.waitForIdle()
    }

    private fun set(view: InboxView) {
        InAppInboxUi.view.value = view
        rule.waitForIdle()
    }

    private fun hasPane(title: String) =
        androidx.compose.ui.test.SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.PaneTitle, title)

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Measures text as a device does.
    fun theOptionsButtonIsLevelWithTheTitle() = optionsLevelWithTitle()

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theOptionsButtonIsLevelWithTheTitleInLargeText() {
        org.robolectric.RuntimeEnvironment.setFontScale(2f)
        optionsLevelWithTitle()
    }

    private fun optionsLevelWithTitle() {
        show(view(1))
        val title = rule.onNodeWithText("Message 1", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val options = rule.onNodeWithContentDescription("Options for", substring = true).fetchSemanticsNode().boundsInRoot
        // Within 2dp of the middle of its line.
        assertEquals("$title $options", title.center.y, options.center.y, 2 * activity.resources.displayMetrics.density)
    }

    @Test
    fun withOnlyOlderMessagesLeftItLoadsThemInsteadOfSayingThereAreNone() {
        val asked = ArrayList<(Boolean) -> Unit>()
        more = { asked += it }
        show(view(0, hasMore = true))
        rule.onNodeWithText("No messages yet").assertDoesNotExist()
        assertEquals(1, asked.size)

        asked[0](false)
        rule.waitForIdle()
        rule.onNodeWithText("Try again").performClick()
        rule.waitForIdle()
        assertEquals("asked again", 2, asked.size)

        // A page with nothing to show, and more after it.
        asked[1](true)
        set(view(0, hasMore = true))
        assertEquals("the page after it", 3, asked.size)

        asked[2](true)
        set(view(2))
        rule.onNodeWithText("Message 1").assertExists()
        assertEquals(3, asked.size)

        set(view(0))
        rule.onNodeWithText("No messages yet").assertExists()
    }

    @Test
    fun anEmptyPanelOpensToo() {
        show(InboxView.EMPTY) { com.kirora.androidsdk.inapp.ui.InboxPanel(view(0), InAppInboxUi.actions!!()) }
        rule.onNodeWithText("No messages yet").assertExists()
        rule.onNodeWithText("Inbox").assertExists()
    }

    @Test
    fun itsWordsComeFromKiroraInTheNearestLanguage() {
        val labels = JsonParser.parseString("""{
            "title": { "en": "Inbox", "de": "Postfach" }, "markAllAsRead": { "en": "Clear all", "pt": "Marcar todas" },
            "unreadCount": { "en": "{count} new" }, "messageOptions": { "en": "More for {title}" }, "delete": { "fr": "Supprimer" }, "close": 5 }""").asJsonObject
        fun words(vararg languages: String) = InboxWords(labels, InAppWords.of("en"), languages.toList())
        assertEquals("Postfach", words("de-AT", "pt-BR").title)
        assertEquals("the next language before English", "Marcar todas", words("de-AT", "pt-BR").markAllAsRead)
        assertEquals("Clear all", words("ja").markAllAsRead)
        assertEquals("3 new", words("en-GB").unreadCount(3))
        assertEquals("More for {count} \$1", words("en").messageOptions("{count} \$1"))
        assertEquals("the SDK's own", "Delete", words("en").delete)
        assertEquals("Close", words("en").close)
        assertEquals("Unread: Sale", words("en").unreadMessage("Sale"))
        assertEquals("de", words("de-AT", "pt-BR").language)
        assertEquals("en", words("ja").language)
        val now = java.util.Calendar.getInstance().apply { set(2026, 11, 21, 15, 0) }.timeInMillis
        assertEquals("now", com.kirora.androidsdk.inapp.ui.sentWhen(now - 20_000, "en", now).lowercase())
        assertEquals("5 min. ago", com.kirora.androidsdk.inapp.ui.sentWhen(now - 5 * 60_000, "en", now))
        assertEquals("Yesterday", com.kirora.androidsdk.inapp.ui.sentWhen(now - 24 * 3_600_000L, "en", now))
        assertEquals("Fri", com.kirora.androidsdk.inapp.ui.sentWhen(now - 3 * 24 * 3_600_000L, "en", now))
        assertEquals("Nov 21", com.kirora.androidsdk.inapp.ui.sentWhen(now - 30 * 24 * 3_600_000L, "en", now))
        assertEquals("Nov 21, 2025", com.kirora.androidsdk.inapp.ui.sentWhen(now - 395 * 24 * 3_600_000L, "en", now))
        assertEquals("Vor 5 Min.", com.kirora.androidsdk.inapp.ui.sentWhen(now - 5 * 60_000, "de", now))
        assertEquals("Gestern", com.kirora.androidsdk.inapp.ui.sentWhen(now - 24 * 3_600_000L, "de", now))
        val look = com.google.gson.JsonObject().apply { add("settings", com.google.gson.JsonObject().apply { add("labels", labels) }) }
        val first = view(1)
        show(InboxView(first.state, look, loaded = true))
        rule.onNodeWithText("Clear all").assertExists()
        rule.onNodeWithContentDescription("More for Message 1").assertExists()
        rule.onNodeWithContentDescription("Unread: Message 1", substring = true).assertExists()
    }

    @Test
    fun aChangeThatFailsIsToldAtTheTopOfThatListForFiveSeconds() {
        failing = true
        show(view(3)) {
            Column {
                KiroraInbox(Modifier.weight(1f))
                KiroraInbox(Modifier.weight(1f))
            }
        }
        rule.onAllNodesWithContentDescription("Options for Message 1")[1].performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Delete").performClick()
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        val notes = rule.onAllNodesWithText("Couldn’t save that change. Try again.")
        notes.assertCountEquals(1)
        val note = notes[0].fetchSemanticsNode()
        assertEquals("an alert", androidx.compose.ui.semantics.LiveRegionMode.Assertive, note.config[androidx.compose.ui.semantics.SemanticsProperties.LiveRegion])
        assertTrue("in the second list", note.positionInWindow.y > activity.window.decorView.height / 2f)
        rule.mainClock.advanceTimeBy(4_800)
        rule.onAllNodesWithText("Couldn’t save that change. Try again.").assertCountEquals(1)
        rule.mainClock.advanceTimeBy(400)
        rule.onAllNodesWithText("Couldn’t save that change. Try again.").assertCountEquals(0)
    }

    @Test
    fun anErrorWhileDrawingRemovesOnlyThatPartAndTheAppGoesOn() {
        val failures = ArrayList<String>()
        fun guarded(name: String, content: @Composable () -> Unit) = com.kirora.androidsdk.ui.GuardedComposeView(activity, name, { failures += name }, timing = {
            // Robolectric gives each test a new Choreographer, which Compose's main-thread clock misses.
            kotlinx.coroutines.Dispatchers.Main + object : androidx.compose.runtime.MonotonicFrameClock {
                override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = onFrame(System.nanoTime())
            }
        }, content = content)
        val broken: Map<String, @Composable () -> Unit> = mapOf(
            "measuring" to { androidx.compose.foundation.layout.Box(Modifier.layout { _, _ -> error("measuring") }) },
            "drawing" to { androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().drawBehind { error("drawing") }) },
            "an effect" to { androidx.compose.runtime.LaunchedEffect(Unit) { error("an effect") } },
            "composing" to { error("composing") }
        )
        activity.setContentView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            broken.forEach { (name, content) -> addView(guarded(name, content), LinearLayout.LayoutParams(-1, 100)) }
            addView(ComposeView(activity).apply { setContent { androidx.compose.foundation.text.BasicText("The app's own") } })
        })
        repeat(5) { org.robolectric.Shadows.shadowOf(activity.mainLooper).idleFor(java.time.Duration.ofMillis(100)) }
        // Robolectric draws nothing itself.
        val root = activity.findViewById<android.view.View>(android.R.id.content)
        root.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)))
        // An effect runs at a frame of its own.
        repeat(50) { if (failures.size < broken.size) org.robolectric.Shadows.shadowOf(activity.mainLooper).idleFor(java.time.Duration.ofMillis(100)) }
        rule.onNodeWithText("The app's own").assertExists()
        assertEquals(broken.keys, failures.toSet())
    }

    @Test
    fun yesterdayIsYesterdayWhenTheClocksGoForward() {
        val zone = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Berlin"))
            // 29 March 2026 has 23 hours there.
            fun at(day: Int, hour: Int) = java.util.Calendar.getInstance().apply { clear(); set(2026, 2, day, hour, 0) }.timeInMillis
            assertEquals("Yesterday", com.kirora.androidsdk.inapp.ui.sentWhen(at(29, 12), "en", at(30, 9)))
        } finally {
            java.util.TimeZone.setDefault(zone)
        }
    }

    @Test
    fun theButtonDrawsNothingWithoutAnInbox() {
        show(InboxView.EMPTY) { com.kirora.androidsdk.ui.KiroraInboxButton() }
        rule.onAllNodesWithContentDescription("Inbox", substring = true).assertCountEquals(0)
        set(view(1))
        rule.onNodeWithContentDescription("Inbox", substring = true).assertExists()
    }

    @Test
    fun itDrawsThePanelsListWithNothingToClose() {
        show(view(3))
        rule.onNodeWithText("Message 1", substring = true, useUnmergedTree = true).assertExists()
        // No title of its own, though TalkBack hears it.
        rule.onAllNodesWithText("Inbox").assertCountEquals(0)
        rule.onNode(hasPane("Inbox")).assertExists()
        rule.onAllNodesWithContentDescription("Close").assertCountEquals(0)
        rule.onAllNodesWithContentDescription("Back to the app").assertCountEquals(0)
        rule.onNodeWithText("Mark all as read").performClick()
        rule.onNodeWithContentDescription("Options for Message 2").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Delete").performClick()
        assertEquals(listOf("readAll", "delete"), calls)
    }

    @Test
    fun itHasThePanelsStatesAndDrawsNothingWithNobodySignedIn() {
        show(InboxView.EMPTY)
        rule.onAllNodes(hasPane("Inbox")).assertCountEquals(0)
        set(view(0, loaded = false))
        rule.onNodeWithContentDescription("Loading messages").assertExists()
        set(view(0, loaded = false, offline = true))
        rule.onNodeWithText("Try again").performClick()
        assertEquals(listOf("retry"), calls)
        set(view(0))
        rule.onNodeWithText("No messages yet").assertExists()
        rule.onAllNodesWithText("Try again").assertCountEquals(0)
        set(InboxView.EMPTY)
        rule.onAllNodesWithText("No messages yet").assertCountEquals(0)
    }

    @Test
    fun theOptionsMenuGoesWithItsMessage() {
        show(view(3))
        rule.onNodeWithContentDescription("Options for Message 1").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Delete").assertExists()
        rule.onAllNodesWithText("Cancel").assertCountEquals(0)
        // Someone else's inbox now.
        set(view(3, from = 10))
        rule.onAllNodesWithText("Delete").assertCountEquals(0)
    }

    @Test
    fun aSecondTapWhileTheOptionsMenuClosesDoesNothing() {
        show(view(3))
        rule.onNodeWithContentDescription("Options for Message 1").performClick()
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText("Mark as read").performClick()
        // Read now, as the menu fades.
        InAppInboxUi.view.value = view(3, read = true)
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeByFrame()
        rule.onAllNodesWithText("Mark as unread").assertCountEquals(0)
        rule.onNodeWithText("Mark as read").performClick()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals(listOf("read true"), calls)
        rule.onAllNodesWithText("Mark as read").assertCountEquals(0)
    }

    @Test
    fun theOptionsMenuOpensBesideItsButtonAndStaysInTheWindow() {
        val position = MenuPosition(screenMargin = 8)
        val menu = IntSize(160, 100)
        fun at(button: IntRect, direction: LayoutDirection) = position.calculatePosition(button, IntSize(360, 640), direction, menu)
        assertEquals("below, level with its end", IntOffset(192, 148), at(IntRect(304, 100, 352, 148), LayoutDirection.Ltr))
        assertEquals("right to left", IntOffset(8, 148), at(IntRect(8, 100, 56, 148), LayoutDirection.Rtl))
        assertEquals("above near the bottom", IntOffset(192, 460), at(IntRect(304, 560, 352, 608), LayoutDirection.Ltr))
        assertEquals("8 from the side", IntOffset(192, 148), at(IntRect(308, 100, 356, 148), LayoutDirection.Ltr))
    }

    @Test
    fun severalShareTheInboxAndEachLoadsOlderMessagesAtItsOwnEnd() {
        show(view(40, hasMore = true)) {
            Column {
                KiroraInbox(Modifier.weight(1f))
                KiroraInbox(Modifier.weight(1f))
            }
        }
        rule.onAllNodesWithText("Mark all as read").assertCountEquals(2)
        assertTrue("$calls", calls.isEmpty())
        rule.onAllNodes(hasScrollToIndexAction())[1].performScrollToIndex(40)
        rule.waitForIdle()
        assertTrue("$calls", calls.isNotEmpty() && calls.all { it == "more" })
    }

    @Test
    fun aParentThatScrollsOrAsksItsSizeNeverCrashesTheAppsScreen() {
        show(view(40)) { Column(Modifier.verticalScroll(rememberScrollState())) { KiroraInbox() } }
        rule.onNodeWithText("Mark all as read").assertExists()
        show(view(40)) { Row(Modifier.height(IntrinsicSize.Min)) { KiroraInbox(Modifier.fillMaxHeight()) } }
        InAppInboxUi.view.value = view(40)
        activity.setContentView(ScrollView(activity).apply {
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(KiroraInboxView(activity), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            })
        })
        rule.waitForIdle()
        rule.onNodeWithText("Mark all as read").assertExists()
    }

    @Test
    fun thePanelClosesWhenTheAppTakesALinkAndTheListDoesnt() {
        val order = mutableListOf<String>()
        val linked = object : InboxActions by InAppInboxUi.actions!!() {
            override fun open(messageId: String, button: Int?, onInApp: () -> Unit) {
                onInApp()
                order += "link"
            }
        }
        val panel = with(linked) { closingOnLinks { order += "close" } }
        panel.open("m", null)
        assertEquals(listOf("close", "link"), order)
        order.clear()
        linked.open("m", null)
        assertEquals(listOf("link"), order)
    }
}
