package com.kirora.androidsdk.inapp.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import com.kirora.androidsdk.inapp.Component
import java.util.IdentityHashMap

/** Where the close button over a message's corner ends, from the message's top and its end edge. */
internal fun closeEnd(inset: Int): Int = inset + TOUCH.value.toInt()

/**
 * What a step's first content does to keep clear of the close button over its corner, [inset] from
 * the message's edges (correction 24): words end before it, and what follows them starts below it.
 * A question's control, and tabs, which may hold one, keep the step's width: the question's label
 * makes room, or without one the control starts below the button. A picture, a video or HTML goes
 * under it instead.
 */
internal class KeepClear(root: Component, inset: Int) {
    private val places = IdentityHashMap<Component, Modifier>()
    private val asides = IdentityHashMap<Component, Modifier>()
    private val insides = IdentityHashMap<Component, Modifier>()
    private val labels = IdentityHashMap<Component, Modifier>()

    /**
     * The button is over a picture, a video, HTML, a stack or a box with a fill of its own, any of
     * which may hide it: it needs its disc. The message's own fill doesn't count.
     */
    var needsDisc = false
        private set

    private val message = root

    init {
        add(root, beside = closeEnd(inset), above = closeEnd(inset), gap = 0, centred = false)
    }

    /** How [component] itself makes room, if it must. */
    fun place(component: Component): Modifier? = places[component]

    /** How [component], a box over a picture, moves aside whole, outside the width it asks for, if it must. */
    fun aside(component: Component): Modifier? = asides[component]

    /** How [container] makes room for what it holds, inside its background and padding, if it must. */
    fun inside(container: Component.Container): Modifier? = insides[container]

    /** How [question]'s label makes room, if it must. */
    fun label(question: Component.Question): Modifier? = labels[question]

    /** [beside], [above]: the room still to keep at the end and the top; [gap]: what follows is that far below. */
    private fun add(component: Component, beside: Int, above: Int, gap: Int, centred: Boolean) {
        if (component !== message && component is Component.Container &&
            (component.backgroundColor != null || component.gradient != null)
        ) {
            needsDisc = true
        }
        when {
            component is Component.Container && !component.isRow -> {
                val drawn = component.children.filterNot { it is Component.Container && it.children.isEmpty() }
                val first = drawn.firstOrNull() ?: return
                val besideFirst = beside - component.padding.end
                val aboveFirst = above - component.padding.top
                val gapAfter = if (drawn.size > 1) component.gap else gap
                // In the middle of a stack, its only words stay there.
                val centredFirst = component.align == "center" || (centred && drawn.size == 1)
                if (first is Component.Container && first.hasOwnLook && first.hugsContentIn(component.align)) {
                    // Such as a badge: it keeps its size and moves aside whole.
                    places[first] = room(besideFirst, aboveFirst - gapAfter, centredFirst)
                } else {
                    add(first, besideFirst, aboveFirst, gapAfter, centredFirst)
                }
            }
            component is Component.Stack -> {
                needsDisc = true
                val atTop = component.align in setOf("topStart", "top", "topEnd")
                component.children.forEachIndexed { index, child ->
                    // The first, usually a picture, fills the stack from its top; the rest go where it says.
                    if (index > 0 && !atTop) return@forEachIndexed
                    val besideChild = beside - component.padding.end
                    val centredChild = index > 0 && component.align == "top"
                    val box = (child as? Component.Container)?.takeIf { it.hasOwnLook }
                    if (box != null && index > 0 && !box.asksToFill) {
                        // Such as a badge: it keeps its size and moves aside whole.
                        asides[box] = room(besideChild, height = 0, centredChild)
                    } else if (box != null && box.isRow) {
                        // The first child, or one across the picture: only what it holds moves.
                        val height = if (index > 0) 0 else above - component.padding.top - box.padding.top
                        insides[box] = room(besideChild - box.padding.end, height, centredChild)
                    } else {
                        // Nothing follows words over the first child, so they needn't be as high as the button.
                        val aboveChild = if (index > 0 && child.isWordsAlone) 0 else above - component.padding.top
                        add(child, besideChild, aboveChild, gap = 0, centredChild)
                    }
                }
            }
            component is Component.Image || component is Component.Video || component is Component.Html -> needsDisc = true
            // A checkbox's words are beside it, so it makes room as text does.
            component is Component.Question && component !is Component.Checkbox && component.showLabel ->
                labels[component] = room(beside, above, centred = false)
            component is Component.Tabs || (component is Component.Question && component !is Component.Checkbox) ->
                places[component] = Modifier.padding(top = above.coerceAtLeast(0).dp)
            else -> places[component] = room(beside, above - gap, centred || (component is Component.Text && component.align == "center"))
        }
    }

    /** Something of its own is drawn, which room made inside it would stretch. */
    private val Component.Container.hasOwnLook: Boolean
        get() = backgroundColor != null || gradient != null || borderColor != null || effects.borderWidth != null

    private val Component.isWordsAlone: Boolean
        get() = this is Component.Text || (this is Component.Container && !isRow && children.singleOrNull() is Component.Text)

    /** [beside] clear at the end, and at least [height] high. */
    private fun room(beside: Int, height: Int, centred: Boolean) = Modifier.layout { measurable, constraints ->
        val after = beside.coerceAtLeast(0).dp.roundToPx()
        // Centred words keep as much clear on the other side, to stay in the middle.
        val before = if (centred) after else 0
        val placeable = measurable.measure(constraints.offset(horizontal = -(before + after)))
        layout(
            constraints.constrainWidth(placeable.width + before + after),
            constraints.constrainHeight(maxOf(placeable.height, height.coerceAtLeast(0).dp.roundToPx()))
        ) { placeable.placeRelative(before, 0) }
    }
}

internal val LocalKeepClear = staticCompositionLocalOf<KeepClear?> { null }
