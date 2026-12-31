package com.kirora.androidsdk.inapp

import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kirora.androidsdk.KiroraTestBase
import com.kirora.androidsdk.inapp.ui.InboxActions
import com.kirora.androidsdk.inapp.ui.InboxLook
import com.kirora.androidsdk.inapp.ui.InboxPanel
import com.kirora.androidsdk.model.KiroraColorScheme
import com.kirora.androidsdk.model.KiroraInboxTheme
import com.kirora.androidsdk.model.KiroraInboxTheme.Color
import com.kirora.androidsdk.model.KiroraOptions
import com.kirora.androidsdk.ui.InAppInboxUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** `inboxTheme` and `setInboxTheme` (sdk-interface.md, "Styling the inbox in code"). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class InboxThemeTest : KiroraTestBase() {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val warnings = mutableListOf<String>()

    private fun check(theme: KiroraInboxTheme) = CheckedInboxTheme(theme) { warnings.add(it) }

    /** The workspace's inbox settings and theme, as `connected` sends them. */
    private val workspace: JsonObject = JsonParser.parseString(
        """{"settings":{},"theme":{"colors":{
            "background":{"light":"#FFFFFF","dark":"#101010"},"text":{"light":"#111111","dark":"#EEEEEE"},
            "accent":{"light":"#0044CC","dark":"#88AAFF"},"buttonText":{"light":"#FFFFFF","dark":"#000000"}},
            "fontFamily":"serif","baseFontSize":15,"borderRadius":6}}"""
    ).asJsonObject


    @Test
    fun anInvalidValueIsLeftOutWithAWarningAndTheRestApply() {
        val checked = check(
            KiroraInboxTheme(
                colors = mapOf("accent" to Color("#f00"), "Bad" to Color("#000000"), "text" to Color("#12345"), "border" to Color("#11223344", "#55667788")),
                fontFamily = "  ",
                baseFontSize = 21,
                borderRadius = 64
            )
        )
        assertEquals(setOf("accent", "border"), checked.colors.keys)
        assertEquals(0xFFFF0000.toInt(), checked.colors.getValue("accent").light)
        assertEquals(0x44112233, checked.colors.getValue("border").light)
        assertEquals(0x88556677.toInt(), checked.colors.getValue("border").dark)
        assertNull(checked.fontFamily)
        assertNull(checked.baseFontSize)
        assertEquals(64, checked.borderRadius)
        assertEquals(
            listOf("colors.Bad", "colors.text", "fontFamily", "baseFontSize").map { "inboxTheme: $it isn't valid, so it's ignored" },
            warnings
        )
    }

    @Test
    fun whatTheAppSetsWinsAndWhatItLeavesOutKeepsTheWorkspaces() {
        val app = check(KiroraInboxTheme(colors = mapOf("background" to Color("#FAFAFA", "#000000")), baseFontSize = 20, mode = KiroraColorScheme.DARK))
        val look = InboxLook(workspace, app)
        assertEquals(0xFFFAFAFA.toInt(), look.theme.colors.getValue("background").light)
        assertEquals(0xFF000000.toInt(), look.theme.colors.getValue("background").dark)
        assertEquals(0xFF0044CC.toInt(), look.theme.colors.getValue("accent").light)
        assertEquals("serif", look.theme.fontFamily)
        assertEquals(20, look.theme.baseFontSize)
        assertEquals(6, look.theme.borderRadius)
        assertEquals(KiroraColorScheme.DARK, look.mode)
        assertEquals(KiroraInboxTheme.Shadow.LARGE, look.shadow)
        // Without one, the workspace's alone, following the messages' colour scheme.
        val plain = InboxLook(workspace)
        assertEquals(15, plain.theme.baseFontSize)
        assertNull(plain.mode)
        assertTrue(warnings.isEmpty())
    }

    @Test
    fun textHardToReadOnItsBackgroundIsLoggedButNotRefused() {
        val app = check(KiroraInboxTheme(colors = mapOf("text" to Color("#111111", "#333333"))))
        val look = InboxLook(workspace, app)
        assertEquals(0xFF333333.toInt(), look.theme.colors.getValue("text").dark)
        val faint = CheckedInboxTheme.faint(look.theme)
        assertEquals(1, faint.size)
        assertTrue(faint.single(), faint.single().startsWith("inboxTheme: text on the background is 1.") && faint.single().endsWith("in dark mode, below 4.5:1"))
        assertEquals(21.0, CheckedInboxTheme.contrast(0xFF000000.toInt(), 0xFFFFFFFF.toInt()), 0.01)
    }

    @Test
    fun theLanguageOptionAppliesAtStartAndSetLanguageReplacesIt() {
        assertNull(KiroraOptions("kirora_pk_test").language)
        assertEquals("fr", KiroraOptions.Builder("kirora_pk_test").language("fr").build().withClientKey("other").language)
        val kirora = start(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, language = "fr"))
        assertEquals("fr", InAppInboxUi.language.value)
        kirora.setLanguage("pt-BR")
        assertEquals("pt-BR", InAppInboxUi.language.value)
        kirora.setLanguage("not a tag")
        assertNull("an invalid tag counts as none", InAppInboxUi.language.value)
        kirora.setLanguage("fr")
        kirora.destroy()
        ShadowLooper.idleMainLooper()
        assertNull("not kept for the next client", InAppInboxUi.language.value)
    }

    @Test
    fun theOptionAppliesAtStartAndSetInboxThemeReplacesIt() {
        val kirora = start(KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, inboxTheme = KiroraInboxTheme(baseFontSize = 18)))
        assertEquals(18, InAppInboxUi.theme.value?.baseFontSize)
        kirora.setInboxTheme(KiroraInboxTheme.Builder().color("accent", "#00AA00").mode(KiroraColorScheme.LIGHT).build())
        assertNull(InAppInboxUi.theme.value?.baseFontSize)
        assertEquals(KiroraColorScheme.LIGHT, InAppInboxUi.theme.value?.mode)
        kirora.setInboxTheme(null)
        assertNull(InAppInboxUi.theme.value)
        kirora.setInboxTheme(KiroraInboxTheme(borderRadius = 4))
        kirora.destroy()
        ShadowLooper.idleMainLooper()
        assertNull(InAppInboxUi.theme.value)
    }

    @Test
    fun theAppsThemeAppliesBeforeTheWorkspacesLookArrives() {
        val app = CheckedInboxTheme(KiroraInboxTheme(colors = mapOf("background" to KiroraInboxTheme.Color("#102030")))) {}
        val look = InboxLook(null, app)
        assertEquals(0xFF102030.toInt(), look.theme.colors["background"]?.light)
        assertEquals("the SDK's own for the rest", 0xFF15181E.toInt(), look.theme.colors["text"]?.light)
    }

    @Test
    fun aButtonOnScreenBeforeTheClientFollowsItAndTheOneThatReplacesIt() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContentView(com.kirora.androidsdk.ui.KiroraInboxButtonView(activity))
        rule.waitForIdle()
        fun options(size: Int) = KiroraOptions(clientKey = "kirora_pk_test", trackSessions = false, inboxTheme = KiroraInboxTheme(baseFontSize = size))
        fun unread(kirora: com.kirora.androidsdk.Kirora, count: Int) {
            kirora.inApp!!.let { it.inboxNow(InboxView(com.kirora.androidsdk.model.KiroraInboxState(count, emptyList()), null, loaded = true)) }
            ShadowLooper.idleMainLooper()
            rule.waitForIdle()
            rule.onNode(androidx.compose.ui.test.hasContentDescription("$count unread", substring = true)).assertExists()
        }
        unread(start(options(18)), 3)
        val second = start(options(14))
        // What the first posted as it was replaced runs now.
        ShadowLooper.idleMainLooper()
        assertEquals("the new client's theme stays", 14, InAppInboxUi.theme.value?.baseFontSize)
        unread(second, 5)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun thePanelsTextFollowsTheBaseSizeAndRedrawsAtOnce() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        InAppInboxUi.theme.value = check(KiroraInboxTheme(baseFontSize = 12))
        activity.setContentView(ComposeView(activity).apply { setContent { InboxPanel(InboxView.EMPTY, NoActions) } })
        rule.waitForIdle()
        val small = titleHeight()
        InAppInboxUi.theme.value = check(KiroraInboxTheme(baseFontSize = 20))
        rule.waitForIdle()
        val large = titleHeight()
        assertTrue("12 gives $small, 20 gives $large", large > small * 1.4f)
        InAppInboxUi.theme.value = null
    }

    /** The laid-out height of the panel's title, in pixels. */
    private fun titleHeight(): Int {
        val node = rule.onNodeWithText("Inbox", useUnmergedTree = true).fetchSemanticsNode()
        val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single().size.height
    }

    private object NoActions : InboxActions {
        override fun open(messageId: String, button: Int?, onInApp: () -> Unit) = Unit
        override fun setRead(messageId: String, read: Boolean, failed: () -> Unit) = Unit
        override fun readAll(failed: () -> Unit) = Unit
        override fun delete(messageId: String, failed: () -> Unit) = Unit
        override fun close() = Unit
        override fun retry() = Unit
        override fun loadMore(done: (Boolean) -> Unit) = done(true)
    }
}
