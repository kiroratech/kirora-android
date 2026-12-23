package com.kirora.androidsdk.ui

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import com.kirora.androidsdk.KiroraInternalApi
import com.kirora.androidsdk.inapp.MessageDisplay
import com.kirora.androidsdk.inapp.ui.MessageFrame
import com.kirora.androidsdk.inapp.ui.onceLoaded
import io.kirora.sdk.R

/**
 * Where an inline in-app message with this [placementId] is drawn, in the app's own layout.
 * It takes no space while no message is there.
 */
@Composable
public fun KiroraPlacement(placementId: String, modifier: Modifier = Modifier) {
    val activity = LocalContext.current.activity()
    DisposableEffect(placementId) {
        InAppPlacements.attached(placementId)
        onDispose { InAppPlacements.detached(placementId, recreating = activity?.isChangingConfigurations == true) }
    }
    val display = InAppPlacements.shown[placementId] ?: return
    val view = LocalView.current
    val watch = remember(display) { InViewWatch(display, view) }
    DisposableEffect(watch) {
        watch.start()
        onDispose { watch.stop() }
    }
    val placed = modifier
        .fillMaxWidth()
        .onGloballyPositioned { coordinates ->
            watch.coordinates = coordinates
            watch.check()
        }
    Guarded("in-app message", placed, failed = { display.takeDown() }) {
        // No room taken until its HTML has loaded.
        val room = Modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            layout(placeable.width, if (display.loading) 0 else placeable.height) { placeable.place(0, 0) }
        }
        MessageFrame(display = display, modifier = room.onceLoaded(display).fillMaxWidth(), closable = display.message.display.dismissible)
    }
}

/**
 * Whether an inline message is in view (format 15.2): at least half of it on screen, or it fills at
 * least half the screen's height, as one taller than two screens never shows half. By the rule
 * tooltip targets follow, so clipped by every parent and not while one is hidden or transparent,
 * nor what the keyboard or the system bars cover. Told only when the answer changes. Checked
 * after each frame, at most once, as a parent turning hidden or transparent moves nothing; and not
 * while its view is off the window, as in a list that keeps rows to use again.
 */
private class InViewWatch(private val display: MessageDisplay, private val view: View) :
    ViewTreeObserver.OnDrawListener, View.OnAttachStateChangeListener {
    var coordinates: LayoutCoordinates? = null
    private var lastInView: Boolean? = null
    /** The one listened to: a view's own changes as it's attached and detached. */
    private var observer: ViewTreeObserver? = null
    private var pending = false
    private val afterFrame = Runnable {
        pending = false
        check()
    }

    fun start() {
        view.addOnAttachStateChangeListener(this)
        if (view.isAttachedToWindow) onViewAttachedToWindow(view)
    }

    fun stop() {
        view.removeOnAttachStateChangeListener(this)
        onViewDetachedFromWindow(view)
    }

    override fun onViewAttachedToWindow(v: View) {
        observer = view.viewTreeObserver.also { it.addOnDrawListener(this) }
    }

    override fun onViewDetachedFromWindow(v: View) {
        observer?.takeIf { it.isAlive }?.removeOnDrawListener(this)
        observer = null
        view.removeCallbacks(afterFrame)
        pending = false
        reportInView(false)
    }

    override fun onDraw() {
        if (!pending) pending = view.post(afterFrame)
    }

    fun check() {
        val at = coordinates?.takeIf { it.isAttached } ?: return
        val bounds = at.boundsInWindow()
        val height = at.size.height
        val part = Rect(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt())
        val window = Rect().also { view.getWindowVisibleDisplayFrame(it) }
        val visible = InAppElements.visibleInWindow(view, part)?.takeIf { it.intersect(window) }?.height() ?: 0
        reportInView(height > 0 && visible >= minOf(height, view.resources.displayMetrics.heightPixels) / 2f)
    }

    private fun reportInView(inView: Boolean) {
        if (inView == lastInView) return
        lastInView = inView
        InAppPlacements.inView(display, this, inView)
    }
}

/**
 * Where an inline in-app message is drawn, for layouts built with views: set [placementId] in
 * code or with `app:kiroraPlacementId` in XML. It takes no space while no message is there.
 */
public class KiroraPlacementView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {
    private val placement = mutableStateOf<String?>(null)

    /** The placement's id, as the message's `display.placementId` names it. */
    public var placementId: String?
        get() = placement.value
        set(value) {
            placement.value = value
        }

    /**
     * For the React Native and Flutter wrappers, whose layouts give this view a size and don't ask
     * for the one it wants: told on the main thread the height, in pixels, that the message needs at
     * this view's width, whatever height the view has. 0 while there is no message or its HTML is
     * loading. Told when it's set, then each time the height changes. While it's set, the message is
     * laid out at its full height, and this view shows as much of it as fits.
     */
    @KiroraInternalApi
    public var onHeightChange: ((Int) -> Unit)? = null
        set(value) {
            field = value
            toldHeight = null
            requestLayout()
        }

    private var toldHeight: Int? = null
    private var fitting = false
    private val fit = Runnable {
        fitting = false
        fitMessage()
    }

    /** Once for all that changed, and after any layout under way. */
    private fun fitSoon() {
        if (onHeightChange != null && !fitting) fitting = post(fit)
    }

    /** Lays the message out again, as a wrapper's layout won't, and tells its height if it's new. */
    private fun fitMessage() {
        val reportHeight = onHeightChange ?: return
        if (isAttachedToWindow && width > 0 && isLayoutRequested) {
            measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            layout(left, top, right, bottom)
        }
        val wanted = if (width > 0) getChildAt(0).measuredHeight else 0
        if (wanted == toldHeight) return
        toldHeight = wanted
        reportHeight(wanted)
    }

    override fun requestLayout() {
        super.requestLayout()
        // Also called while the view is being made, before its own fields are.
        if (isAttachedToWindow) fitSoon()
    }

    override fun measureChildWithMargins(child: View, parentWidthSpec: Int, widthUsed: Int, parentHeightSpec: Int, heightUsed: Int) {
        val heightSpec = if (onHeightChange == null) parentHeightSpec else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        super.measureChildWithMargins(child, parentWidthSpec, widthUsed, heightSpec, heightUsed)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        fitSoon()
    }

    init {
        context.obtainStyledAttributes(attrs, R.styleable.KiroraPlacementView, defStyleAttr, 0).apply {
            try {
                placement.value = getString(R.styleable.KiroraPlacementView_kiroraPlacementId)
            } finally {
                recycle()
            }
        }
        addView(
            ComposeView(context).apply {
                setContent { placement.value?.let { KiroraPlacement(it) } }
            },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Compose can't draw off the window, and would crash the app. No size until it's there.
        if (isAttachedToWindow) super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        else setMeasuredDimension(resolveSize(0, widthMeasureSpec), resolveSize(0, heightMeasureSpec))
    }

    override fun onAttachedToWindow() {
        // A screen without Compose's owners (FlutterActivity, a plain Activity) gets the SDK's own.
        InAppViewOwners.ensure(this)
        super.onAttachedToWindow()
        // It may have been measured off the window, or changed there with no layout to follow.
        requestLayout()
    }
}

/** The placements on screen and the message drawn in each, on the main thread. */
internal object InAppPlacements {
    /** How many of each placement are on screen. */
    private val counts = HashMap<String, Int>()

    /** Placements on screen, for the session's own thread. */
    @Volatile
    var present: Set<String> = emptySet()
        private set

    /** The message in each placement. */
    val shown = mutableStateMapOf<String, MessageDisplay>()

    /** Told when a placement is first added, and when [present] changes. */
    @Volatile
    var onAdded: ((String) -> Unit)? = null

    @Volatile
    var onChange: (() -> Unit)? = null

    /** Told whether a message in a placement is in view. */
    @Volatile
    var onInView: ((MessageDisplay, Boolean) -> Unit)? = null

    /** Placements just removed that still hold a message, briefly, in case they come back. */
    private val leaving = HashMap<String, Runnable>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private fun ids() = counts.keys + leaving.keys

    fun attached(placementId: String) {
        leaving.remove(placementId)?.let { main.removeCallbacks(it) }
        counts[placementId] = (counts[placementId] ?: 0) + 1
        present = ids()
        onAdded?.invoke(placementId)
        onChange?.invoke()
    }

    /** [recreating]: its screen is being made again, as for a rotation, so it will be back once that has loaded. */
    fun detached(placementId: String, recreating: Boolean = false) {
        val left = (counts[placementId] ?: 1) - 1
        if (left > 0) {
            counts[placementId] = left
            return
        }
        counts.remove(placementId)
        if (shown.containsKey(placementId)) {
            // A rotation, or a list scrolling it away and back: the same message carries on, with
            // its step and answers, if the placement returns soon.
            val gone = Runnable {
                leaving.remove(placementId)
                if (counts.containsKey(placementId)) return@Runnable
                present = ids()
                // Gone from the screen: back to waiting, for when it's there again.
                shown.remove(placementId)?.leave()
                onChange?.invoke()
            }
            leaving[placementId] = gone
            main.postDelayed(gone, if (recreating) RECREATED_MS else RETURN_MS)
            return
        }
        present = ids()
        onChange?.invoke()
    }

    /** How long a removed placement keeps its message. */
    const val RETURN_MS = 2_000L

    /** The same after a rotation, as the new screen may load before it shows the placement. */
    const val RECREATED_MS = 60_000L

    /** The placements each message is in view in: two screens may both have one, as one fades into the other. */
    private val inViewIn = java.util.WeakHashMap<MessageDisplay, MutableSet<Any>>()

    /** [display] came into view in [placement], or left it. */
    fun inView(display: MessageDisplay, placement: Any, visible: Boolean) {
        val placements = inViewIn.getOrPut(display) { HashSet() }
        if (visible) placements.add(placement) else placements.remove(placement)
        onInView?.invoke(display, placements.isNotEmpty())
    }
}
