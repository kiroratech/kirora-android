package com.kirora.androidsdk.inapp.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import com.kirora.androidsdk.inapp.Component
import com.kirora.androidsdk.inapp.Size

/** The padding at the sides of a button without its own. */
internal val BUTTON_SIDE = 16.dp

/**
 * A link button with nothing drawn round it and no padding of its own: its words line up with the
 * text around it, and its side padding only makes it easier to tap (correction 24).
 */
internal val Component.isPlainLink: Boolean
    get() = this is Component.Button && variant == "link" && width is Size.Fit &&
        padding == null && backgroundColor == null && borderColor == null

/** Lets a plain link's side padding reach past its place, at its [start] or its [end]. */
internal fun Modifier.outset(start: Boolean, end: Boolean): Modifier =
    if (!start && !end) this else layout { measurable, constraints ->
        val side = BUTTON_SIDE.roundToPx()
        val out = (if (start) side else 0) + (if (end) side else 0)
        val placeable = measurable.measure(constraints.offset(horizontal = out))
        layout((placeable.width - out).coerceAtLeast(0), placeable.height) {
            placeable.placeRelative(if (start) -side else 0, 0)
        }
    }

/** A row holding only buttons, which stack where they don't fit. */
internal val Component.isButtonRow: Boolean
    get() = this is Component.Container && isRow && !scrollable && children.isNotEmpty() && children.all { it is Component.Button }

/**
 * A row holding only buttons: side by side, or where a label doesn't fit on one line, one above
 * another, each as wide as the row, with the primary ones on top (correction 24). They're placed
 * in the order drawn, which keyboard focus and screen readers follow.
 */
@Composable
internal fun ButtonRow(row: Component.Container, modifier: Modifier) {
    val buttons = row.children.filterIsInstance<Component.Button>()
    val arrangement = arrangement(row.justify, row.gap)
    val alignment = vertical(row.align)
    // While a button says "Copied", the row is laid out as for its label: the buttons mustn't move
    // under a second tap.
    val display = LocalDisplay.current
    val resting = remember { RestingLabels() }
    Layout(content = { buttons.forEach { Draw(it) } }, modifier = modifier) { measurables, constraints ->
        val gap = row.gap.dp.roundToPx()
        val gaps = gap * (buttons.size - 1)
        val before = if (buttons.first().isPlainLink) BUTTON_SIDE.roundToPx() else 0
        val after = if (buttons.last().isPlainLink) BUTTON_SIDE.roundToPx() else 0
        // Read here: the changed word is measured once before the row itself is drawn again.
        val copied = display.copied
        val copying = copied != null && buttons.any { it.id == copied }
        val labels = resting.widths.takeIf { copying } ?: measurables.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        if (!copying) resting.widths = labels
        val widths = buttonWidths(
            labels = labels,
            sizes = buttons.map { button -> (button.width as? Size.Units)?.value?.dp?.roundToPx() },
            fills = buttons.map { it.width is Size.Fill },
            room = if (constraints.hasBoundedWidth) constraints.maxWidth + before + after - gaps else null
        )
        if (widths == null) {
            val placeables = measurables.map { it.measure(Constraints.fixedWidth(constraints.maxWidth)) }
            // sortedBy keeps the others in the order written.
            val drawn = placeables.indices.sortedBy { buttons[it].variant != "primary" }.map { placeables[it] }
            val height = constraints.constrainHeight(drawn.sumOf { it.height } + gaps)
            return@Layout layout(constraints.maxWidth, height) {
                var top = 0
                for (placeable in drawn) {
                    placeable.place(0, top)
                    top += placeable.height + gap
                }
            }
        }
        val placeables = measurables.mapIndexed { index, it -> it.measure(Constraints.fixedWidth(widths[index])) }
        val width = constraints.constrainWidth(widths.sum() + gaps - before - after)
        val height = constraints.constrainHeight(placeables.maxOf { it.height })
        val places = IntArray(widths.size)
        with(arrangement) { arrange(width + before + after, widths, layoutDirection, places) }
        val shift = if (layoutDirection == LayoutDirection.Ltr) before else after
        layout(width, height) {
            placeables.forEachIndexed { index, it -> it.place(places[index] - shift, alignment.align(it.height, height)) }
        }
    }
}

/** How wide a row's buttons are with their own labels, as last measured. */
private class RestingLabels(var widths: List<Int>? = null)

/**
 * Each button's width side by side in [room] (null: any, so they always fit), or null where a label
 * doesn't fit on one line. [labels] are the widths they need, and [sizes] their fixed ones; those in [fills] share the rest.
 */
internal fun buttonWidths(labels: List<Int>, sizes: List<Int?>, fills: List<Boolean>, room: Int?): IntArray? {
    if (room == null) return IntArray(labels.size) { maxOf(sizes[it] ?: 0, labels[it]) }
    val widths = IntArray(labels.size) { sizes[it] ?: labels[it] }
    val filling = fills.count { it }
    val left = room - widths.indices.sumOf { if (fills[it]) 0 else widths[it] }
    if (left < 0) return null
    var extra = if (filling > 0) left % filling else 0
    for (index in widths.indices) if (fills[index]) widths[index] = left / filling + if (extra-- > 0) 1 else 0
    return widths.takeIf { it.indices.all { index -> it[index] >= labels[index] } }
}
