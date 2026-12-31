package com.kirora.androidsdk.inapp

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.kirora.androidsdk.inapp.ui.InboxActions
import com.kirora.androidsdk.inapp.ui.InboxPanel
import com.kirora.androidsdk.inapp.ui.fontContext
import com.kirora.androidsdk.inapp.ui.inAppWindow
import com.kirora.androidsdk.model.KiroraColorScheme
import com.kirora.androidsdk.model.KiroraInboxMessage
import com.kirora.androidsdk.model.KiroraInboxState
import com.kirora.androidsdk.model.KiroraInboxTheme
import com.kirora.androidsdk.model.KiroraInboxTheme.Color
import com.kirora.androidsdk.ui.InAppInboxUi
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The inbox panel under real touches: older pages at its end, pulling down to refresh, and the
 * app's `inboxTheme`. Screenshots go to the app's external files, under `inbox`.
 */
@RunWith(AndroidJUnit4::class)
internal class InboxDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val main = Handler(Looper.getMainLooper())
    private val view = mutableStateOf(InboxView.EMPTY)
    @Volatile private var loads = 0
    @Volatile private var retries = 0
    @Volatile private var opens = 0

    private val actions = object : InboxActions {
        override fun open(messageId: String, button: Int?, onInApp: () -> Unit) { opens++ }
        override fun setRead(messageId: String, read: Boolean, failed: () -> Unit) = Unit
        override fun readAll(failed: () -> Unit) = Unit
        override fun delete(messageId: String, failed: () -> Unit) = Unit
        override fun close() = Unit
        override fun retry() { retries++ }
        override fun loadMore(done: (Boolean) -> Unit) {
            loads++
            main.postDelayed({
                view.value = page(count = 60, hasMore = false)
                done(true)
            }, 2_500)
        }
    }

    private fun page(count: Int, hasMore: Boolean, offline: Boolean = false): InboxView {
        val now = System.currentTimeMillis()
        val messages = (1..count).map { n ->
            KiroraInboxMessage(
                messageId = "$n", dispatchId = "$n", title = "Order $n is on its way",
                body = "Arriving Thursday, between 10:00 and 14:00.", iconUrl = null, imageUrl = null, actionUrl = null,
                buttons = if (n == 1) listOf(KiroraInboxMessage.Button("Track order", "https://example.com"), KiroraInboxMessage.Button("Help", "https://example.com")) else emptyList(),
                sentAt = now - n * 3_600_000L, read = n > 2, deletable = true, language = "en"
            )
        }
        return InboxView(KiroraInboxState(minOf(2, count), messages, hasMore), null, loaded = true, offline = offline)
    }

    @After
    fun tearDown() = main.post { InAppInboxUi.theme.value = null }.let { }

    private fun show(first: InboxView, block: () -> Unit) {
        // Android's "Viewing full screen" tip would cover the panel and take its touches.
        shell("settings put secure immersive_mode_confirmations confirmed")
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                fontContext = activity.applicationContext
                view.value = first
                WindowCompat.setDecorFitsSystemWindows(activity.window, false)
                // Before Android 11 the first touch would only bring the bars back.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowInsetsControllerCompat(activity.window, activity.window.decorView).hide(WindowInsetsCompat.Type.systemBars())
                }
                activity.setContentView(ComposeView(activity).apply { setContent { InboxPanel(view.value, actions) } })
            }
            Thread.sleep(1_000)
            block()
        }
    }

    private fun shell(command: String) =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }

    private fun shoot(name: String) {
        val file = File(instrumentation.targetContext.getExternalFilesDir(null), "inbox/$name.png")
        file.parentFile!!.mkdirs()
        file.outputStream().use { instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val width get() = instrumentation.targetContext.resources.displayMetrics.widthPixels
    private val height get() = instrumentation.targetContext.resources.displayMetrics.heightPixels

    @Test
    fun olderMessagesLoadAtTheEnd() = show(page(count = 30, hasMore = true)) {
        assertEquals("none at the top", 0, loads)
        val x = width / 2
        for (swipe in 1..15) {
            if (loads > 0) break
            shell("input swipe $x ${height * 8 / 10} $x ${height * 2 / 10} 150")
        }
        Thread.sleep(700)
        assertEquals("one page at a time", 1, loads)
        shoot("loading-older")
        Thread.sleep(2_500)
        assertEquals(60, view.value.state.messages.size)
        shoot("older-loaded")
    }

    @Test
    fun pullingDownWhileOfflineReconnects() = show(page(count = 30, hasMore = false, offline = true)) {
        val x = width / 2
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            shell("input motionevent DOWN $x ${height * 3 / 10}")
            for (step in 4..8) shell("input motionevent MOVE $x ${height * step / 10}")
            Thread.sleep(300)
            shoot("pulled")
            assertEquals("not before it's let go", 0, retries)
            shell("input motionevent UP $x ${height * 8 / 10}")
        } else {
            // Older versions have no `input motionevent`, so the pull can't be held.
            shell("input swipe $x ${height * 3 / 10} $x ${height * 8 / 10} 600")
        }
        Thread.sleep(700)
        assertEquals(1, retries)
        shoot("refreshing")
        main.post { view.value = page(count = 30, hasMore = false) }
        Thread.sleep(1_200)
        shoot("refreshed")
    }

    /**
     * In the inbox's own window, as the app opens it. Not on Android 7, which stops telling a test
     * what's on screen once any dialog has closed.
     */
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.O)
    @Test
    fun backOrATapOutsideClosesTheOptionsMenuBeforeTheInbox() {
        view.value = page(count = 8, hasMore = false)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            val closed = AtomicInteger()
            var window: Dialog? = null
            scenario.onActivity { activity ->
                window = inAppWindow(activity, "inbox", { closed.incrementAndGet() }, {}) { InboxPanel(view.value, actions) }.also { it.show() }
            }
            val device = instrumentation.uiAutomation
            // To search every window, as the menu has its own.
            device.serviceInfo = device.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
            fun find(what: String): AccessibilityNodeInfo? {
                fun AccessibilityNodeInfo.search(): AccessibilityNodeInfo? =
                    if (text?.toString() == what || contentDescription?.toString() == what) this
                    else (0 until childCount).firstNotNullOfOrNull { getChild(it)?.search() }
                return device.windows.firstNotNullOfOrNull { it.root?.search() }
            }
            fun waitFor(what: String, isThere: Boolean) {
                val until = SystemClock.elapsedRealtime() + 5_000
                while ((find(what) != null) != isThere && SystemClock.elapsedRealtime() < until) Thread.sleep(50)
                assertEquals(what, isThere, find(what) != null)
            }
            fun openMenu(name: String) {
                val options = "Options for Order 3 is on its way"
                waitFor(options, true)
                fun bounds() = Rect().also { find(options)?.getBoundsInScreen(it) }
                // Where it stays, once the window has settled.
                var button = bounds()
                val until = SystemClock.elapsedRealtime() + 5_000
                do {
                    val last = button
                    Thread.sleep(200)
                    button = bounds()
                } while ((button.isEmpty || button != last) && SystemClock.elapsedRealtime() < until)
                shell("input tap ${button.centerX()} ${button.centerY()}")
                waitFor("Delete", true)
                Thread.sleep(300)
                shoot(name)
            }
            openMenu("options-menu")
            shell("input keyevent KEYCODE_BACK")
            waitFor("Delete", false)
            assertEquals("the inbox stays", 0, closed.get())
            openMenu("options-menu-again")
            shell("input tap ${width / 4} ${height * 3 / 4}")
            waitFor("Delete", false)
            assertEquals("the message under the tap isn't opened", 0, opens)
            shell("input keyevent KEYCODE_BACK")
            val until = SystemClock.elapsedRealtime() + 5_000
            while (closed.get() == 0 && SystemClock.elapsedRealtime() < until) Thread.sleep(50)
            assertEquals("then the inbox", 1, closed.get())
            scenario.onActivity { window?.dismiss() }
        }
    }

    @Test
    fun theAppsThemeIsDrawn() {
        // `-e font <name>`: a font in the app's res/font.
        val font = InstrumentationRegistry.getArguments().getString("font") ?: "serif"
        val warnings = mutableListOf<String>()
        for (mode in listOf(KiroraColorScheme.LIGHT, KiroraColorScheme.DARK)) {
            val theme = KiroraInboxTheme(
                colors = mapOf(
                    "background" to Color("#FFF8F0", "#1D1420"), "text" to Color("#2B1B12", "#F7EAF2"),
                    "accent" to Color("#0A7F5A", "#5FD3AE"), "buttonText" to Color("#FFFFFF", "#06281D"), "accentSoft" to Color("#DDF2EA", "#23382F")
                ),
                fontFamily = font, baseFontSize = 18, borderRadius = 28, mode = mode
            )
            main.post { InAppInboxUi.theme.value = CheckedInboxTheme(theme) { warnings.add(it) } }
            show(page(count = 8, hasMore = false)) { shoot("themed-${mode.name.lowercase()}") }
        }
        assertTrue("$warnings", warnings.isEmpty())
    }

    @Test
    fun theListIsDrawnInTheAppsOwnScreen() {
        InAppInboxUi.actions = { actions }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                InAppInboxUi.view.value = page(count = 30, hasMore = false)
                activity.setContentView(android.widget.LinearLayout(activity).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setBackgroundColor(0xFFDDE3EA.toInt())
                    fitsSystemWindows = true
                    addView(android.widget.TextView(activity).apply { text = "The app's own Updates tab"; textSize = 22f; setPadding(40, 40, 40, 40) })
                    addView(com.kirora.androidsdk.ui.KiroraInboxView(activity), android.widget.LinearLayout.LayoutParams(-1, 0, 1f))
                    addView(android.widget.TextView(activity).apply { text = "Home     Updates     Profile"; textSize = 18f; setPadding(40, 40, 40, 40) })
                })
            }
            Thread.sleep(1_000)
            shoot("placed")
            scenario.onActivity { InAppInboxUi.view.value = page(count = 0, hasMore = false) }
            Thread.sleep(500)
            shoot("placed-empty")
            scenario.onActivity { InAppInboxUi.view.value = InboxView.EMPTY }
            Thread.sleep(500)
            shoot("placed-nobody")
            scenario.onActivity { InAppInboxUi.actions = null }
        }
    }
}
