package com.kirora.androidsdk.inapp

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kirora.androidsdk.inapp.ui.BannerContent
import com.kirora.androidsdk.inapp.ui.MessageFrame
import com.kirora.androidsdk.inapp.ui.ModalContent
import com.kirora.androidsdk.inapp.ui.TooltipContent
import com.kirora.androidsdk.model.KiroraInAppAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Screenshots of every conformance case and whole message, in light, dark, large text and
 * right to left, drawn by the same Compose code the app uses. Runs only when asked:
 * `./gradlew :kirora-sdk:testDebugUnitTest --tests '*InAppGalleryTest' -PkiroraGallery=<folder>`.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class InAppGalleryTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After
    fun tearDown() = scope.cancel()

    private val out = System.getProperty("kirora.gallery")?.takeIf { it.isNotBlank() }?.let(::File)

    private class Look(val name: String, val dark: Boolean, val fontScale: Float, val rtl: Boolean)

    private val looks = listOf(
        Look("light", dark = false, fontScale = 1f, rtl = false),
        Look("dark", dark = true, fontScale = 1f, rtl = false),
        Look("large-text", dark = false, fontScale = 1.5f, rtl = false),
        Look("rtl", dark = false, fontScale = 1f, rtl = true)
    )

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

    private fun resource(path: String) = javaClass.classLoader!!.getResource("in-app/$path")!!.let { File(it.toURI()) }

    /** A stand-in for the app's own screen, so covers and positions show. */
    @Composable
    private fun AppScreen(dark: Boolean) {
        val back = if (dark) Color(0xFF121212) else Color(0xFFF2F3F5)
        val bar = if (dark) Color(0xFF2A2A2E) else Color(0xFFDADDE3)
        Column(Modifier.fillMaxSize().background(back).padding(16.dp)) {
            Box(Modifier.fillMaxWidth().height(40.dp).background(bar, RoundedCornerShape(8.dp)))
            repeat(5) {
                Spacer(Modifier.height(16.dp))
                Box(Modifier.fillMaxWidth().height(72.dp).background(bar, RoundedCornerShape(12.dp)))
            }
        }
    }

    /** Draws [delivery] as its mode does in the app and saves it as [name] for each look. */
    private fun shoot(folder: String, name: String, delivery: JsonObject, stepId: String? = null, answers: Map<String, Any> = emptyMap()) {
        // What was drawn, so the web SDK can draw the same for comparison.
        File(out, "$folder/$name.json").apply { parentFile!!.mkdirs() }.writeText(JsonObject().apply {
            add("delivery", delivery)
            stepId?.let { addProperty("stepId", it) }
            add("answers", com.google.gson.Gson().toJsonTree(answers))
        }.toString())
        for (look in looks) {
            val json = delivery.deepCopy().apply { if (look.rtl) addProperty("direction", "rtl") }
            val checked = DeliveryCheck.check(json, Allowed(html = true, push = true))
            check(checked is Checked.Ok) { "$name is not drawable: $checked" }
            RuntimeEnvironment.setQualifiers(if (look.dark) "+night" else "+notnight")
            RuntimeEnvironment.setFontScale(look.fontScale)
            val display = MessageDisplay(checked.delivery, Hooks, scope) { android.os.SystemClock.elapsedRealtime() }
            // Straight to the step, as a button would go there.
            answers.forEach { (question, answer) -> display.enter(question, answer) }
            stepId?.let { display.activate("gallery", listOf(Action.GoToStep(it, emptyList())), byCustomer = false) }
            val shown = MutableTransitionState(true)
            val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
            activity.actionBar?.hide()
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    Box(Modifier.fillMaxSize()) {
                        AppScreen(look.dark)
                        when (checked.delivery.mode) {
                            // The app pins a banner's view to the top or bottom of the screen.
                            "banner" -> Box(
                                Modifier.fillMaxSize(),
                                contentAlignment = if (display.message.display.position == "bottom") Alignment.BottomCenter else Alignment.TopCenter
                            ) { BannerContent(display, shown, PaddingValues(0.dp)) {} }
                            "tooltip" -> TooltipContent(display, shown) { android.graphics.Rect(80, 400, 400, 520) }
                            "inline" -> Box(Modifier.padding(top = 120.dp, start = 16.dp, end = 16.dp)) { MessageFrame(display) }
                            else -> ModalContent(display, shown)
                        }
                    }
                }
            })
            if (checked.delivery.mode == "tooltip") {
                // A tooltip follows its element every frame, so it's never idle: run the main thread for a second instead.
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
            } else {
                rule.waitForIdle()
            }
            val screen = activity.window.decorView
            val image = Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888)
            screen.draw(android.graphics.Canvas(image))
            val file = File(out, "$folder/$name--${look.name}.png").apply { parentFile!!.mkdirs() }
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            activity.finish()
        }
        RuntimeEnvironment.setFontScale(1f)
        RuntimeEnvironment.setQualifiers("+notnight")
    }

    private fun stepIds(delivery: JsonObject) = delivery.getAsJsonArray("steps").map { it.asJsonObject.get("id").asString }

    @Test
    fun components() {
        assumeTrue(out != null)
        resource("in-app-conformance").listFiles()!!.filter { it.name.endsWith(".json") }.sortedBy { it.name }.forEach { file ->
            for (case in JsonParser.parseString(file.readText()).asJsonArray.map { it.asJsonObject }) {
                val delivery = deliveryJson {
                    add("steps", JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty("id", "main")
                            add("root", JsonObject().apply {
                                addProperty("type", "column")
                                addProperty("padding", 24)
                                add("children", JsonArray().apply { add(case.get("component")) })
                            })
                        })
                    })
                }
                shoot("components", "${file.nameWithoutExtension}--${case.get("case").asString}", delivery)
            }
        }
    }

    @Test
    fun messages() {
        assumeTrue(out != null)
        val format = resource("in-app-format")
        val survey = JsonParser.parseString(File(format, "branching-survey.json").readText()).asJsonObject
        // A corner banner is web only, so the survey is shown as a modal here.
        survey.add("display", JsonParser.parseString("""{ "mode": "modal" }"""))
        // The first question is required: a score of 10 leads to "love", 5 to "improve".
        shoot("survey", "1-score", survey)
        shoot("survey", "2-love", survey, "love", mapOf("nps" to listOf(10.0)))
        shoot("survey", "3-improve", survey, "improve", mapOf("nps" to listOf(5.0)))

        val modal = JsonParser.parseString(File(format, "modal-two-buttons.json").readText()).asJsonObject
        shoot("modes", "modal", modal)
        shoot("modes", "fullscreen", modal.deepCopy().apply { add("display", JsonParser.parseString("""{ "mode": "fullscreen" }""")) })
        shoot("modes", "banner-top", modal.deepCopy().apply { add("display", JsonParser.parseString("""{ "mode": "banner", "position": "top" }""")) })
        shoot("modes", "banner-bottom", modal.deepCopy().apply { add("display", JsonParser.parseString("""{ "mode": "banner", "position": "bottom" }""")) })
        shoot("modes", "inline", JsonParser.parseString(File(format, "inline-card.json").readText()).asJsonObject)

        val tour = JsonParser.parseString(File(format, "tooltip-tour.json").readText()).asJsonObject
        stepIds(tour).forEachIndexed { index, id -> shoot("tour", "${index + 1}-$id", tour, id.takeIf { index > 0 }) }
    }
}
