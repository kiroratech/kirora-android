package com.kirora.androidsdk.inapp

import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kirora.androidsdk.inapp.ui.MessageFrame
import com.kirora.androidsdk.model.KiroraInAppAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What a screen reader is told of a text field: what was typed, with the field's name beside it. */
@RunWith(AndroidJUnit4::class)
internal class FieldDeviceTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun aFieldReadsWhatWasTypedAndItsName() {
        val json = JsonParser.parseString("""{ "format": "1.0", "messageId": "11111111-1111-4111-8111-111111111111",
            "dispatchId": "22222222-2222-4222-8222-222222222222", "revision": 1, "priority": 0, "expiresAt": "2099-01-01T00:00:00.000Z",
            "language": "en", "direction": "ltr", "display": { "mode": "modal" }, "theme": { "colors": {
              "background": { "light": "#FFFFFF", "dark": "#111111" }, "text": { "light": "#111111", "dark": "#FFFFFF" },
              "accent": { "light": "#2E5BDA", "dark": "#8CA8F5" }, "buttonText": { "light": "#FFFFFF", "dark": "#111111" } } },
            "steps": [ { "id": "s", "root": { "type": "textField", "questionId": "email", "label": "Your email", "inputType": "email" } } ] }""").asJsonObject
        val delivery = (DeliveryCheck.check(json, Allowed(html = false, push = false)) as Checked.Ok).delivery
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun all(node: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> =
            if (node == null) emptyList() else listOf(node) + (0 until node.childCount).flatMap { all(node.getChild(it)) }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val display = MessageDisplay(delivery, Hooks, scope) { android.os.SystemClock.elapsedRealtime() }
                display.enter("email", "ada@example.com")
                activity.setContentView(ComposeView(activity).apply { setContent { MessageFrame(display) } })
            }
            val until = android.os.SystemClock.elapsedRealtime() + 15_000
            var field: AccessibilityNodeInfo? = null
            while (field == null && android.os.SystemClock.elapsedRealtime() < until) {
                Thread.sleep(300)
                field = all(automation.rootInActiveWindow).firstOrNull { it.isEditable }
            }
            assertEquals("ada@example.com", field?.text?.toString())
            assertNull("read instead of what was typed", field!!.contentDescription)
            val inside = all(field).drop(1).map { it.text?.toString() }
            assertTrue("its name: $inside", "Your email" in inside)
        }
    }

    private object Hooks : DisplayHooks {
        override fun newReport(type: String) = JsonObject().apply { addProperty("type", type) }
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
}
