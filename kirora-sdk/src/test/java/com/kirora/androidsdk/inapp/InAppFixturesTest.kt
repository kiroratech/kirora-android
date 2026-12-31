package com.kirora.androidsdk.inapp

import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonArray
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * The backend's shared fixtures, copied from its `test/fixtures` into `src/test/resources/in-app`:
 * every conformance case is read and drawn, every format example is accepted, and every refused
 * delivery is refused.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
internal class InAppFixturesTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After
    fun tearDown() = scope.cancel()

    private val allowed = Allowed(html = true, push = true)

    private fun folder(name: String): List<Pair<String, String>> {
        val names = javaClass.classLoader!!.getResource("in-app/$name")!!.let { java.io.File(it.toURI()) }
            .listFiles()!!.filter { it.name.endsWith(".json") }.sortedBy { it.name }
        assertTrue("no fixtures in $name", names.isNotEmpty())
        return names.map { it.name to it.readText() }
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

    @Test
    fun everyPhoneNumberIsReadAsEverySdkDoes() {
        for ((_, text) in folder("in-app-phone-numbers")) for (case in JsonParser.parseString(text).asJsonArray.map { it.asJsonObject }) {
            fun of(name: String) = case.get(name).asString
            assertEquals("$case", of("answer"), Questions.phoneNumber(of("typed"), of("country") to of("code")))
        }
    }

    @Test
    fun everyLinkCarriesItsAnswersAsEverySdkWritesThem() {
        for ((_, text) in folder("in-app-answer-links")) for (case in JsonParser.parseString(text).asJsonArray.map { it.asJsonObject }) {
            val answers = case.getAsJsonObject("answers")
            val parameters = case.getAsJsonArray("answerParameters").map { it.asJsonObject }.mapNotNull { parameter ->
                answers.get(parameter.get("questionId").asString)?.let { parameter.get("name").asString to it.asString }
            }
            assertEquals(case.get("case").asString, case.get("opens").asString, Questions.link(case.get("url").asString, parameters))
        }
    }

    @Test
    fun everyConformanceCaseIsReadAndDrawn() {
        val failed = ArrayList<String>()
        var drawn = 0
        for ((file, text) in folder("in-app-conformance")) {
            for (case in JsonParser.parseString(text).asJsonArray.map { it.asJsonObject }) {
                val name = "$file ${case.get("case").asString}"
                val json = deliveryJson {
                    add("steps", JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty("id", "main")
                            add("root", case.get("component"))
                        })
                    })
                }
                val checked = DeliveryCheck.check(json, allowed)
                if (checked !is Checked.Ok) {
                    failed.add("$name: ${if (checked is Checked.Unsupported) "unsupported ${checked.feature}" else "invalid"}")
                    continue
                }
                try {
                    val message = MessageDisplay(checked.delivery, Hooks, scope) { android.os.SystemClock.elapsedRealtime() }
                    val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
                    activity.setContentView(ComposeView(activity).apply { setContent { MessageFrame(message) } })
                    rule.waitForIdle()
                    drawn++
                } catch (e: Throwable) {
                    failed.add("$name: drawing failed: $e")
                }
            }
        }
        assertEquals(failed.joinToString("\n"), 0, failed.size)
        assertTrue(drawn > 0)
    }

    /** Examples that use what Android doesn't draw, each refused as unsupported (format 13.3). */
    private val unsupportedOnAndroid = mapOf(
        "branching-survey.json" to "cornerBanner",
        "inbox-message.json" to "inbox",
        "tooltip-video.json" to "scrollPercent"
    )

    @Test
    fun everyFormatExampleIsAcceptedUnlessItIsForTheWeb() {
        val failed = folder("in-app-format").mapNotNull { (file, text) ->
            val expected = unsupportedOnAndroid[file]
            when (val checked = DeliveryCheck.check(text, allowed)) {
                is Checked.Ok -> if (expected == null) null else "$file: accepted, but uses $expected"
                is Checked.Unsupported -> if (checked.feature == expected) null else "$file: unsupported ${checked.feature}"
                Checked.Invalid -> "$file: invalid"
            }
        }
        assertEquals(failed.joinToString("\n"), 0, failed.size)
    }

    @Test
    fun aValueFromALaterFormatIsNeverInvalid() {
        val failed = folder("in-app-unknown-values").flatMap { (_, text) -> JsonParser.parseString(text).asJsonArray.map { it.asJsonObject } }.mapNotNull { case ->
            val name = case.get("case").asString
            val checked = DeliveryCheck.check(case.getAsJsonObject("delivery"), allowed)
            val root = (checked as? Checked.Ok)?.delivery?.message?.steps?.first()?.root as? Component.Container
            val right = when (case.get("expected").asString) {
                "unsupported" -> checked is Checked.Unsupported
                "fallback" -> (root?.children?.last() as? Component.Button)?.actions?.single().let { it is Action.GoToStep && it.branches.isEmpty() }
                "drawnWithDefault" -> (checked as? Checked.Ok)?.delivery?.message?.display?.run { position == if (mode == "tooltip") "auto" else "center" } == true
                "drawn" -> checked is Checked.Ok
                "drawnWithout" -> root != null && root.gradient == null
                else -> false
            }
            if (right) null else "$name: $checked"
        }
        assertEquals(failed.joinToString("\n"), 0, failed.size)
    }

    @Test
    fun everyRefusedDeliveryIsRefused() {
        val accepted = folder("in-app-format-refused").mapNotNull { (file, text) ->
            val fixture = JsonParser.parseString(text).asJsonObject
            val checked = DeliveryCheck.check(fixture.get("delivery"), allowed)
            if (checked is Checked.Ok) "$file: accepted (${fixture.get("description") ?: fixture.get("problems")})" else null
        }
        assertEquals(accepted.joinToString("\n"), 0, accepted.size)
    }
}
