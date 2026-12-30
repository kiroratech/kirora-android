package com.kirora.androidsdk.inapp.ui

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.view.Gravity
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.kirora.androidsdk.inapp.MessageDisplay
import com.kirora.androidsdk.ui.BackInterceptor
import com.kirora.androidsdk.ui.GuardedComposeView
import com.kirora.androidsdk.ui.InAppElements
import com.kirora.androidsdk.ui.InAppViewOwner
import com.kirora.androidsdk.ui.interceptBack
import com.kirora.androidsdk.utils.KiroraLogger
import io.kirora.sdk.R
import java.lang.ref.WeakReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Where a message is drawn. */
internal interface MessageHost {
    val activity: Activity?
    fun open()
    /** Takes it away, after its closing transition when [animated]. */
    fun close(animated: Boolean)
}

/** A message on screen, as its host sees it. */
internal interface HostedMessage {
    val display: MessageDisplay
    /** The host's own view of whether it can be seen. */
    fun inView(seen: Boolean)
    /** Swiped off the screen, so it needs no closing transition. */
    fun swiped()
    /** Calls [change] with true now if its HTML is still loading, and with false once it isn't. */
    fun whileLoading(change: (Boolean) -> Unit)
}

/**
 * Runs the closing transition of [shown], then [close]. Always closes: at once when this scope is
 * cancelled (the client destroyed), and soon when the transition can't end, as nothing draws it
 * any more (it broke, or its screen went away). A window left open would block the app.
 */
private fun CoroutineScope.closeAfter(shown: MutableTransitionState<Boolean>, close: () -> Unit) {
    shown.targetState = false
    if (!isActive) return close()
    launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            withTimeoutOrNull(TRANSITION_MS * 4L) { snapshotFlow { shown.isIdle && !shown.currentState }.first { it } }
        } finally {
            close()
        }
    }
}

/** A modal or fullscreen message in a transparent window of its own, which holds the focus (format 16). */
internal class DialogHost(
    activity: Activity,
    private val entry: HostedMessage,
    /** Outlives the message, for its closing transition. */
    private val scope: CoroutineScope
) : MessageHost {
    private val ref = WeakReference(activity)
    override val activity: Activity? get() = ref.get()
    private val shown = MutableTransitionState(false)
    private var dialog: ComponentDialog? = null

    override fun open() {
        val activity = ref.get() ?: error("No screen to draw on")
        if (activity.isFinishing || activity.isDestroyed) error("The screen is closing")
        // Back goes to the previous step, as the message's own back control does; on the first, it closes.
        val dialog = inAppWindow(activity, "in-app message", { entry.display.back() }, { entry.display.takeDown() }) { ModalContent(entry.display, shown) }
        dialog.show()
        this.dialog = dialog
        shown.targetState = true
        entry.whileLoading { loading ->
            // Nothing of it shows yet, so the screen under it stays in use.
            val flags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            if (loading) dialog.window?.addFlags(flags) else dialog.window?.clearFlags(flags)
        }
        entry.inView(true)
    }

    override fun close(animated: Boolean) {
        val dialog = dialog ?: return
        this.dialog = null
        entry.inView(false)
        if (!animated || ref.get()?.isFinishing != false) {
            dismiss(dialog)
            return
        }
        scope.closeAfter(shown) { dismiss(dialog) }
    }

    private fun dismiss(dialog: ComponentDialog) {
        try {
            dialog.dismiss()
        } catch (e: Exception) {
            KiroraLogger.d("An in-app window was already gone (${e.message})")
        }
    }
}

/**
 * A banner or tooltip in a view over the screen, which leaves the focus where it is (format
 * 16): the rest of the screen can still be used beside a banner.
 */
internal class OverlayHost(
    activity: Activity,
    private val entry: HostedMessage,
    /** Outlives the message, for its closing transition. */
    private val scope: CoroutineScope
) : MessageHost {
    private val ref = WeakReference(activity)
    override val activity: Activity? get() = ref.get()
    private val shown = MutableTransitionState(false)
    private var view: GuardedComposeView? = null
    private var owner: InAppViewOwner? = null
    private var back: BackInterceptor? = null
    private val insets = mutableStateOf(PaddingValues())
    private val layout = ViewTreeObserver.OnGlobalLayoutListener { readInsets() }

    override fun open() {
        val activity = ref.get() ?: error("No screen to draw on")
        if (activity.isFinishing || activity.isDestroyed) error("The screen is closing")
        val decor = activity.window?.decorView as? ViewGroup ?: error("The screen has no window")
        val tooltip = entry.display.delivery.mode == "tooltip"
        val view = GuardedComposeView(activity, "in-app message", { entry.display.takeDown() }) {
            if (tooltip) {
                TooltipContent(entry.display, shown, insets.value, inView = ::elementInView) { InAppElements.bounds(it) }
            } else {
                BannerContent(entry.display, shown, insets.value) { entry.swiped() }
            }
        }
        if (decor.findViewTreeLifecycleOwner() == null) {
            owner = InAppViewOwner((activity as? LifecycleOwner)?.lifecycle).also { it.own(view) }
        }
        val bottom = entry.display.message.display.position == "bottom"
        val params = if (tooltip) {
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        } else {
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, if (bottom) Gravity.BOTTOM else Gravity.TOP)
        }
        decor.addView(view, params)
        view.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES
        decor.viewTreeObserver.addOnGlobalLayoutListener(layout)
        this.view = view
        readInsets()
        if (tooltip) back = interceptBack(view, enabled = false) { entry.display.back() }
        shown.targetState = true
        // Until its HTML has loaded nothing of it shows, so touches go to the screen under it.
        entry.whileLoading { loading -> view.touchable = !loading }
        // A tooltip says itself whether its element is on screen.
        if (!tooltip) entry.inView(true)
    }

    /** A tooltip hidden with its element leaves Back to the app. */
    private fun elementInView(seen: Boolean) {
        back?.enabled = seen
        entry.inView(seen)
    }

    /** The system bars, cutout and keyboard, so a banner stays in the safe area (format 5.1). */
    private fun readInsets() {
        val view = view ?: return
        val decor = view.parent as? ViewGroup ?: return
        val root = ViewCompat.getRootWindowInsets(decor) ?: return
        val bars = root.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
        val density = view.resources.displayMetrics.density
        val next = PaddingValues.Absolute(
            left = (bars.left / density).dp,
            top = (bars.top / density).dp,
            right = (bars.right / density).dp,
            bottom = (bars.bottom / density).dp
        )
        if (next != insets.value) insets.value = next
    }

    override fun close(animated: Boolean) {
        val view = view ?: return
        this.view = null
        back?.remove()
        back = null
        entry.inView(false)
        val remove = {
            (view.parent as? ViewGroup)?.let { decor ->
                decor.viewTreeObserver.removeOnGlobalLayoutListener(layout)
                decor.removeView(view)
            }
            owner?.destroy()
            owner = null
        }
        if (!animated || ref.get()?.isFinishing != false) {
            remove()
            return
        }
        scope.closeAfter(shown, remove)
    }
}

/** Told the colours the SDK's window puts behind the status bar and the navigation bar. */
private val LocalBehindBars = staticCompositionLocalOf<(ComposeColor, ComposeColor) -> Unit> { { _, _ -> } }

/**
 * Makes the system bars' icons dark or light, to show over the app's screen on [statusBar], and on
 * [navigationBar] where that's another colour.
 */
@Composable
internal fun BarIconsOver(statusBar: ComposeColor, navigationBar: ComposeColor = statusBar) {
    val tell = LocalBehindBars.current
    // Read so that it's told again when it changes: the app's own screen, seen through them, may have too.
    val scheme = activeColorScheme.value
    SideEffect { tell(statusBar, navigationBar) }
    LaunchedEffect(tell, statusBar, navigationBar, scheme) {
        // An app drawn with Compose sets its own bars a frame after its switch.
        repeat(2) { withFrameNanos { } }
        tell(statusBar, navigationBar)
    }
}

/**
 * A transparent window over [activity], edge to edge so its content keeps to the safe area
 * itself (format 5.1), resized for the keyboard. [back] runs on the back gesture.
 */
internal fun inAppWindow(activity: Activity, what: String, back: () -> Unit, failed: () -> Unit, content: @Composable () -> Unit): ComponentDialog {
    val dialog = ComponentDialog(activity, R.style.Kirora_InAppWindow)
    val behindBars: (ComposeColor, ComposeColor) -> Unit = { statusBar, navigationBar ->
        // A light screen has dark icons.
        val app = if (activity.window.bars().isAppearanceLightStatusBars) ComposeColor.White else ComposeColor.Black
        fun isLight(color: ComposeColor) = color.compositeOver(app).luminance() > 0.5f
        dialog.window?.bars()?.apply {
            isAppearanceLightStatusBars = isLight(statusBar)
            isAppearanceLightNavigationBars = isLight(navigationBar)
        }
    }
    val view = GuardedComposeView(dialog.context, what, { failed() }, lifecycle = (activity as? LifecycleOwner)?.lifecycle) {
        CompositionLocalProvider(LocalBehindBars provides behindBars, content = content)
    }
    dialog.setContentView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    dialog.setCancelable(false)
    dialog.window?.apply {
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        WindowCompat.setDecorFitsSystemWindows(this, false)
        @Suppress("DEPRECATION")
        statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        // Before Android 8 its icons are always white, so they need something dark behind them.
        navigationBarColor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Color.TRANSPARENT else NAVIGATION_SHADE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) isNavigationBarContrastEnforced = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            attributes = attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        }
        @Suppress("DEPRECATION")
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    dialog.onBackPressedDispatcher.addCallback(dialog, object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() = back()
    })
    return dialog
}

private fun Window.bars() = WindowCompat.getInsetsController(this, decorView)

private const val NAVIGATION_SHADE = 0x66000000
