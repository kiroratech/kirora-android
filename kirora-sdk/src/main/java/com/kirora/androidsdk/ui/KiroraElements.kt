@file:JvmName("KiroraElementViews")

package com.kirora.androidsdk.ui

import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.relocation.bringIntoView
import io.kirora.sdk.R
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlinx.coroutines.launch

/**
 * Marks this composable as the element a tooltip or a tour's step points at, as the message's
 * `elementId` names it. Never an id of the app's own.
 */
public fun Modifier.kiroraElement(elementId: String): Modifier = this then KiroraElementModifier(elementId)

/**
 * The element a tooltip or a tour's step points at, as the message's `elementId` names it; null
 * when this view isn't one. Set it on the main thread.
 */
public var View.kiroraElementId: String?
    get() = getTag(R.id.kirora_element_id) as? String
    set(value) {
        setTag(R.id.kirora_element_id, value)
        InAppElements.viewMarked(this, value)
    }

/** For Java: `KiroraElements.setElementId(view, "checkout-button")`. */
public object KiroraElements {
    /**
     * Marks [view] as the element a tooltip points at; null unmarks it. Setting the same id again
     * checks at once whether the view is in view, for one that moved without a layout or a scroll.
     */
    @JvmStatic
    public fun setElementId(view: View, elementId: String?) {
        view.kiroraElementId = elementId
    }

    @JvmStatic
    public fun getElementId(view: View): String? = view.kiroraElementId
}

/**
 * The marked elements and where they are, in window pixels: read on the main thread. Which ids
 * are on screen is kept apart for the in-app session, which checks it from its own thread.
 */
internal object InAppElements {
    private val composed = LinkedHashMap<KiroraElementNode, Pair<String, ComposeRect>>()
    private val views = WeakHashMap<View, String>()

    /**
     * The root view of the screen in front, or null between screens. Only elements in its window
     * count: one on a screen further back keeps its last place, which isn't on screen now.
     */
    var screen: WeakReference<View>? = null
        set(value) {
            field = value
            refresh()
        }

    private fun onScreen(view: View?): Boolean {
        val root = screen?.get() ?: return false
        return view != null && view.isAttachedToWindow && view.rootView === root
    }

    /** Ids on screen, as last refreshed. */
    @Volatile
    var present: Set<String> = emptySet()
        private set

    /** Told when [present] changes, on the main thread. */
    @Volatile
    var onChange: (() -> Unit)? = null

    /** Where [elementId] is in its window, or null while it isn't on screen (format 5.5). */
    fun bounds(elementId: String): Rect? {
        for ((node, at) in composed.entries) {
            if (at.first == elementId) composedRect(node, at.second)?.let { return it }
        }
        for ((view, id) in views.entries.toList()) {
            if (id == elementId) visibleRect(view)?.let { return it }
        }
        return null
    }

    /** Whether [elementId] is marked in the window in front, in view or not, even while its view is hidden. */
    fun isMarked(elementId: String): Boolean = markedNode(elementId) != null || markedView(elementId) != null

    private fun markedNode(elementId: String): KiroraElementNode? =
        composed.entries.firstOrNull { it.value.first == elementId && onScreen(it.key.view) }?.key

    private fun markedView(elementId: String): View? =
        views.entries.toList().firstOrNull { (view, id) -> id == elementId && onScreen(view) }?.key

    /** Scrolls the screen in front to [elementId], if it's there but out of view. */
    fun scrollTo(elementId: String) {
        markedNode(elementId)?.let { return it.scrollIntoView() }
        markedView(elementId)?.let { it.requestRectangleOnScreen(Rect(0, 0, it.width, it.height), false) }
    }

    /** Where a composable shows in its window, or null while it isn't on screen. */
    private fun composedRect(node: KiroraElementNode, bounds: ComposeRect): Rect? {
        val view = node.view ?: return null
        if (bounds.isEmpty || !onScreen(view)) return null
        return visibleInWindow(view, Rect(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt()))
    }

    /** Where [view] shows in its window, or null while it isn't on screen. */
    private fun visibleRect(view: View): Rect? = if (onScreen(view)) visibleInWindow(view) else null

    /**
     * The part of [view] that shows in its window, or of [part] of it (in the window's
     * coordinates, as a composable's are): clipped by every parent, such as a scroll view, and
     * null while it or a parent is hidden or fully transparent. Tooltip targets and inline
     * messages are in view by the same rule.
     */
    fun visibleInWindow(view: View, part: Rect? = null): Rect? {
        if (!view.isShown) return null
        var at: Any? = view
        while (at is View) {
            if (at.alpha <= 0f) return null
            at = at.parent
        }
        val rect = Rect()
        if (!view.getGlobalVisibleRect(rect)) return null
        val location = IntArray(2)
        view.rootView.getLocationInWindow(location)
        rect.offset(location[0], location[1])
        if (part != null && !rect.intersect(part)) return null
        return rect.takeIf { !it.isEmpty }
    }

    /**
     * The part of [view]'s window that nothing such as the keyboard or a system bar covers, in the
     * window's own coordinates: Android gives it in the screen's, which differ in split screen.
     */
    fun visibleFrameInWindow(view: View): Rect {
        val frame = Rect().also { view.getWindowVisibleDisplayFrame(it) }
        val onScreen = IntArray(2).also { view.getLocationOnScreen(it) }
        val inWindow = IntArray(2).also { view.getLocationInWindow(it) }
        frame.offset(inWindow[0] - onScreen[0], inWindow[1] - onScreen[1])
        return frame
    }

    private val main = Handler(Looper.getMainLooper())
    private var pending = false

    /** [refresh] once for all that moves in this frame, such as every marked item of a scrolling list. */
    fun refreshSoon() {
        if (pending) return
        pending = main.post {
            pending = false
            refresh()
        }
    }

    /** Works out [present] again; tells the session if it changed. */
    fun refresh() {
        if (Looper.myLooper() != Looper.getMainLooper()) return
        val now = LinkedHashSet<String>()
        composed.forEach { (node, at) -> if (composedRect(node, at.second) != null) now.add(at.first) }
        views.entries.toList().forEach { (view, id) -> if (id !in now && visibleRect(view) != null) now.add(id) }
        if (now != present) {
            present = now
            onChange?.invoke()
        }
    }

    fun viewMarked(view: View, elementId: String?) {
        if (elementId == null) views.remove(view) else views[view] = elementId
        refresh()
    }

    fun placed(node: KiroraElementNode, elementId: String, bounds: ComposeRect) {
        composed[node] = elementId to bounds
        refreshSoon()
    }

    fun removed(node: KiroraElementNode) {
        composed.remove(node)
        refresh()
    }

    /** Ids marked on views that still exist. */
    fun viewIds(): Collection<String> = views.values.toList()
}

private class KiroraElementModifier(val elementId: String) : ModifierNodeElement<KiroraElementNode>() {
    override fun create() = KiroraElementNode(elementId)

    override fun update(node: KiroraElementNode) {
        node.elementId = elementId
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "kiroraElement"
        properties["elementId"] = elementId
    }

    override fun equals(other: Any?) = other is KiroraElementModifier && other.elementId == elementId
    override fun hashCode() = elementId.hashCode()
}

internal class KiroraElementNode(var elementId: String) : Modifier.Node(), GlobalPositionAwareModifierNode, CompositionLocalConsumerModifierNode {
    /** The view it's drawn in, for the window it's on. */
    val view: View? get() = if (isAttached) currentValueOf(LocalView) else null

    fun scrollIntoView() {
        if (isAttached) coroutineScope.launch { bringIntoView() }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        // Clipped by what holds it, so a part scrolled away doesn't count.
        InAppElements.placed(this, elementId, if (coordinates.isAttached) coordinates.boundsInWindow() else ComposeRect.Zero)
    }

    override fun onDetach() {
        InAppElements.removed(this)
    }
}
