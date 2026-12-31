package com.kirora.androidsdk.inapp

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
import org.junit.Test
import com.kirora.androidsdk.model.KiroraInboxMessage
import com.kirora.androidsdk.model.KiroraInboxState
import org.junit.runner.RunWith
import java.io.File

/**
 * The in-app gallery on a real device, where shadows, font weights and emoji draw as they do
 * in an app. It draws the deliveries InAppGalleryTest saved, which the build packs as assets
 * when asked: `./gradlew :kirora-sdk:connectedDebugAndroidTest -PkiroraGallery=<folder>
 * -Pandroid.testInstrumentationRunnerArguments.class=com.kirora.androidsdk.inapp.InAppDeviceGalleryTest`.
 * Screenshots go to the app's external files, under `gallery`. Best on a 360 × 640 dp screen.
 */
@RunWith(AndroidJUnit4::class)
internal class InAppDeviceGalleryTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After
    fun tearDown() = scope.cancel()

    private class Look(val name: String, val dark: Boolean, val fontScale: Float, val rtl: Boolean)

    private val looks = listOf(
        Look("light", dark = false, fontScale = 1f, rtl = false),
        Look("dark", dark = true, fontScale = 1f, rtl = false),
        Look("large-text", dark = false, fontScale = 1.5f, rtl = false),
        Look("rtl", dark = false, fontScale = 1f, rtl = true),
        // Only when asked for: the design's largest text size.
        Look("largest", dark = false, fontScale = 1.75f, rtl = false)
    )

    /** `-Pandroid.testInstrumentationRunnerArguments.looks=light,dark` draws only those looks. */
    private val chosenLooks: List<Look>
        get() {
            val names = InstrumentationRegistry.getArguments().getString("looks")?.split(',')?.map { it.trim() }
            return if (names == null) looks.filter { it.name != "largest" } else looks.filter { it.name in names }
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

    /** A stand-in for the app's own screen, the same as InAppGalleryTest's. */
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

    @Test
    fun gallery() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val assets = instrumentation.context.assets
        val groups = assets.list("gallery").orEmpty()
        assumeTrue(groups.isNotEmpty())
        val out = File(instrumentation.targetContext.getExternalFilesDir(null), "gallery")
        // `-Pandroid.testInstrumentationRunnerArguments.only=survey,tour/1` draws only those.
        val only = InstrumentationRegistry.getArguments().getString("only")?.split(',')?.map { it.trim() }
        for (group in groups) {
            for (file in assets.list("gallery/$group").orEmpty().filter { it.endsWith(".json") }) {
                if (only != null && only.none { "$group/$file".startsWith(it) }) continue
                val case = assets.open("gallery/$group/$file").use { JsonParser.parseReader(it.reader()).asJsonObject }
                for (look in chosenLooks) shoot(case, look, File(out, "$group/${file.removeSuffix(".json")}--${look.name}.png"))
            }
        }
    }

    private fun shoot(case: JsonObject, look: Look, file: File) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val json = case.getAsJsonObject("delivery").deepCopy().apply { if (look.rtl) addProperty("direction", "rtl") }
        val checked = DeliveryCheck.check(json, Allowed(html = true, push = true))
        check(checked is Checked.Ok) { "${file.name} is not drawable: $checked" }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val display = MessageDisplay(checked.delivery, Hooks, scope) { android.os.SystemClock.elapsedRealtime() }
                case.getAsJsonObject("answers")?.entrySet()?.forEach { (question, answer) ->
                    val value: Any = if (answer.isJsonArray) answer.asJsonArray.map { if (it.asJsonPrimitive.isNumber) it.asDouble else it.asString }
                    else if (answer.asJsonPrimitive.isNumber) answer.asDouble else answer.asString
                    display.enter(question, value)
                }
                // Straight to the board's step, as a customer who answered the steps before would be.
                case.get("stepId")?.asString?.let { to ->
                    @Suppress("UNCHECKED_CAST")
                    val path = MessageDisplay::class.java.getDeclaredField("path").apply { isAccessible = true }.get(display) as MutableList<String>
                    if (path.last() != to) path.add(to)
                }
                WindowCompat.setDecorFitsSystemWindows(activity.window, false)
                WindowInsetsControllerCompat(activity.window, activity.window.decorView).run {
                    hide(WindowInsetsCompat.Type.systemBars())
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
                val shown = MutableTransitionState(true)
                activity.setContentView(ComposeView(activity).apply {
                    setContent {
                        val base = LocalConfiguration.current
                        val configuration = Configuration(base).apply {
                            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                                if (look.dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                            fontScale = look.fontScale
                        }
                        val density = LocalDensity.current
                        CompositionLocalProvider(
                            LocalConfiguration provides configuration,
                            LocalDensity provides Density(density.density, look.fontScale)
                        ) {
                            Box(Modifier.fillMaxSize()) {
                                AppScreen(look.dark)
                                when (checked.delivery.mode) {
                                    "banner" -> Box(
                                        Modifier.fillMaxSize(),
                                        contentAlignment = if (display.message.display.position == "bottom") Alignment.BottomCenter else Alignment.TopCenter
                                    ) { BannerContent(display, shown, PaddingValues(0.dp)) {} }
                                    // The same element as the web reference: 40,200 to 200,260 in dp.
                                    "tooltip" -> TooltipContent(display, shown) {
                                        val d = activity.resources.displayMetrics.density
                                        Rect((40 * d).toInt(), (200 * d).toInt(), (200 * d).toInt(), (260 * d).toInt())
                                    }
                                    "inline" -> Box(Modifier.padding(top = 120.dp, start = 16.dp, end = 16.dp)) { MessageFrame(display) }
                                    else -> ModalContent(display, shown)
                                }
                            }
                        }
                    }
                })
            }
            // Long enough for images to fail and a tooltip to find its place.
            Thread.sleep(1500)
            val image: Bitmap = instrumentation.uiAutomation.takeScreenshot()
            file.parentFile!!.mkdirs()
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** The inbox panel in the states the design draws (3 Inbox): list, empty, loading, offline and failed. */
    @Test
    fun inbox() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("inbox") == "true")
        val out = File(instrumentation.targetContext.getExternalFilesDir(null), "gallery/inbox")
        val now = System.currentTimeMillis()
        fun message(id: String, title: String, body: String, minutesAgo: Long, read: Boolean, vararg buttons: String) = KiroraInboxMessage(
            messageId = id, dispatchId = id, title = title, body = body, iconUrl = null, imageUrl = null, actionUrl = null,
            buttons = buttons.map { KiroraInboxMessage.Button(it, "https://example.com") },
            sentAt = now - minutesAgo * 60_000L, read = read, deletable = true, language = "en"
        )
        val messages = listOf(
            message("1", "New sign-in to your account", "Chrome on Windows, at 14:05. If this was not you, secure your account.", 2, false, "Secure account", "View devices"),
            message("2", "Dark mode is here", "Switch it on in Settings, or let it follow your phone.", 60, false, "Open Settings"),
            message("3", "We are updating our terms", "From 1 February, our terms explain more clearly how refunds work and how to close your account. You do not need to do anything. If you keep using the app after that date, the new terms apply.", 180, true, "Read the terms"),
            message("4", "Your order is on its way", "Arriving Thursday, between 10:00 and 14:00.", 300, false, "Track order")
        )
        val list = KiroraInboxState(3, messages)
        val states = listOf(
            "list" to InboxView(list, null, loaded = true),
            "empty" to InboxView(KiroraInboxState.EMPTY, null, loaded = true),
            "loading" to InboxView(KiroraInboxState.EMPTY, null, loaded = false),
            "offline" to InboxView(list, null, loaded = true, offline = true),
            "failed" to InboxView(KiroraInboxState.EMPTY, null, loaded = false, offline = true)
        )
        val actions = object : com.kirora.androidsdk.inapp.ui.InboxActions {
            override fun open(messageId: String, button: Int?, onInApp: () -> Unit) = Unit
            override fun setRead(messageId: String, read: Boolean, failed: () -> Unit) = Unit
            override fun readAll(failed: () -> Unit) = Unit
            override fun delete(messageId: String, failed: () -> Unit) = Unit
            override fun close() = Unit
            override fun retry() = Unit
            override fun loadMore(done: (Boolean) -> Unit) = done(true)
        }
        for ((name, view) in states) {
            for (dark in listOf(false, true)) {
                ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                    scenario.onActivity { activity ->
                        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
                        WindowInsetsControllerCompat(activity.window, activity.window.decorView).hide(WindowInsetsCompat.Type.systemBars())
                        activity.setContentView(ComposeView(activity).apply {
                            setContent {
                                val configuration = Configuration(LocalConfiguration.current).apply {
                                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                                        if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                                }
                                CompositionLocalProvider(LocalConfiguration provides configuration) {
                                    com.kirora.androidsdk.inapp.ui.InboxPanel(view, actions)
                                }
                            }
                        })
                    }
                    Thread.sleep(1200)
                    val image: Bitmap = instrumentation.uiAutomation.takeScreenshot()
                    val file = File(out, "$name--${if (dark) "dark" else "light"}.png")
                    file.parentFile!!.mkdirs()
                    file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
            }
        }
    }
}
