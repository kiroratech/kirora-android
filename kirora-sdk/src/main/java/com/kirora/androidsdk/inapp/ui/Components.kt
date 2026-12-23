package com.kirora.androidsdk.inapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kirora.androidsdk.inapp.Component
import com.kirora.androidsdk.inapp.MessageDisplay
import com.kirora.androidsdk.inapp.Size
import com.kirora.androidsdk.inapp.Span
import kotlinx.coroutines.delay

internal val LocalDisplay = compositionLocalOf<MessageDisplay> { error("No message display") }

/** The least a control takes on Android (format 16). */
internal val TOUCH = 48.dp

/** How the parent lays a child out (format 7). */
internal class Slot(
    val inRow: Boolean,
    /** The parent's cross-axis alignment: start, center, end or stretch. */
    val align: String,
    /** The parent has a fixed height, so fill heights share it (format 7.2). */
    val fixedHeight: Boolean
) {
    companion object {
        val ROOT = Slot(inRow = false, align = "stretch", fixedHeight = false)
    }
}

/** A component's width and height as format 7.2 lays them out. */
private class Sizing(val width: Size, val height: Size)

private fun sizing(component: Component, inRow: Boolean, stretched: Boolean = true): Sizing = when (component) {
    is Component.Container -> Sizing(component.width, component.height)
    is Component.Image -> Sizing(component.displayWidth, Size.Fit)
    is Component.Video -> Sizing(component.displayWidth, Size.Fit)
    is Component.Button -> Sizing(component.width, Size.Fit)
    // In a row, text is laid out as fit; in a column, as fill, except where the column centres
    // or ends its children: then it's as wide as its words, placed as they are (as on the web).
    is Component.Text -> Sizing(if (inRow || !stretched) Size.Fit else Size.Fill, Size.Fit)
    is Component.Spacer -> Sizing(if (inRow) Size.Units(component.height) else Size.Fill, Size.Fit)
    else -> Sizing(Size.Fill, Size.Fit)
}

@Composable
private fun ColumnScope.ChildOfColumn(child: Component, slot: Slot) {
    val size = sizing(child, inRow = false, stretched = slot.align == "stretch" || slot.align == "start")
    var modifier: Modifier = Modifier
    val width = size.width
    modifier = when {
        // An image with its own align takes the column's width and places itself in it.
        child is Component.Image && child.align != null -> modifier.fillMaxWidth()
        width is Size.Units -> modifier.widthIn(max = width.value.dp).fillMaxWidth().align(horizontal(slot.align))
        child.hugsContentIn(slot.align) -> modifier.align(horizontal(slot.align)).width(IntrinsicSize.Max)
        width is Size.Fill -> modifier.fillMaxWidth()
        // As wide as its content, wrapping at the column's width: a stretch column keeps it at the start.
        else -> modifier.align(horizontal(slot.align))
    }
    modifier = when (val height = size.height) {
        is Size.Units -> modifier.fixedHeight(child, height)
        is Size.Fill -> if (slot.fixedHeight) modifier.weight(1f) else modifier
        is Size.Fit -> modifier
    }
    if (child.isPlainLink) modifier = modifier.outset(start = slot.align == "stretch" || slot.align == "start", end = slot.align == "end")
    Draw(child, modifier, Slot(inRow = false, align = slot.align, fixedHeight = size.height is Size.Units || (size.height is Size.Fill && slot.fixedHeight)))
}

@Composable
private fun RowScope.ChildOfRow(child: Component, slot: Slot, first: Boolean, last: Boolean, scrolling: Boolean = false, reserve: Int? = null) {
    val size = sizing(child, inRow = true)
    var modifier: Modifier = Modifier
    modifier = when (val width = size.width) {
        is Size.Units -> modifier.width(width.value.dp)
        // A scrolling row has no width to share: its children keep their own (format 6.16).
        is Size.Fill -> if (scrolling) modifier else modifier.weight(1f)
        // Beside a fit button, text takes what the button leaves and wraps there.
        is Size.Fit -> if (reserve != null && child is Component.Text) modifier.weight(1f, fill = false) else modifier
    }
    // A fit button never shrinks or wraps, but leaves the text beside it its longest words.
    if (reserve != null && child is Component.Button && size.width is Size.Fit) {
        modifier = modifier.layout { measurable, constraints ->
            // Unbounded while a stretched row asks its children's sizes: nothing to leave then.
            if (!constraints.hasBoundedWidth) {
                val placeable = measurable.measure(constraints)
                return@layout layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }
            val most = (constraints.maxWidth - reserve).coerceAtLeast(minOf(constraints.minWidth, constraints.maxWidth))
            val placeable = measurable.measure(constraints.copy(maxWidth = most, minWidth = minOf(constraints.minWidth, most)))
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }
    }
    val container = child is Component.Container || child is Component.Stack
    modifier = when {
        size.height is Size.Units -> modifier.fixedHeight(child, size.height)
        size.height is Size.Fill && slot.fixedHeight -> modifier.fillMaxHeight()
        slot.align == "stretch" && container -> modifier.fillMaxHeight()
        else -> modifier
    }
    modifier = modifier.align(vertical(slot.align))
    if (child.isPlainLink) modifier = modifier.outset(start = first, end = last)
    Draw(child, modifier, Slot(inRow = true, align = slot.align, fixedHeight = size.height is Size.Units))
}

/** As high as [child] asks, or for a row of buttons, at least: stacked, they need more. */
private fun Modifier.fixedHeight(child: Component, height: Size.Units): Modifier =
    if (child.isButtonRow) heightIn(min = height.value.dp) else height(height.value.dp)

private fun horizontal(align: String): Alignment.Horizontal = when (align) {
    "center" -> Alignment.CenterHorizontally
    "end" -> Alignment.End
    else -> Alignment.Start
}

internal fun vertical(align: String): Alignment.Vertical = when (align) {
    "center" -> Alignment.CenterVertically
    "end" -> Alignment.Bottom
    else -> Alignment.Top
}

/**
 * Whether this is a row or column as wide as what it holds, in a column with this [align]
 * (correction 24): it has no width, and nothing in it needs one from outside.
 */
internal fun Component.hugsContentIn(align: String): Boolean =
    this is Component.Container && align != "stretch" && width is Size.Fill && hasOwnWidth(this)

/** Whether [component] has a width of its own: a video, a progress bar or a field has none. */
private fun hasOwnWidth(component: Component): Boolean = when (component) {
    is Component.Text -> true
    is Component.Button -> component.width !is Size.Fill
    is Component.Image -> component.displayWidth is Size.Units
    is Component.Container ->
        if (component.width is Size.Units) !lacksIntrinsics(component)
        else !component.asksToFill && component.children.all(::hasOwnWidth)
    else -> false
}

/**
 * Whether a tree holds what can't answer the intrinsic sizes a stretched row asks: a platform view,
 * or a scale, which lays itself out by the width it's given. Asking them throws.
 */
private fun lacksIntrinsics(component: Component): Boolean =
    component is Component.Video || component is Component.Html ||
        (component is Component.ChoicePicker && component.displayStyle == "scale") ||
        component.childComponents.any { lacksIntrinsics(it) }

/**
 * Draws [component]. [place] carries its size and place in its parent; [boxOnFrame] leaves a
 * root container's background, border and corners to the message's frame, which extends them
 * behind the close control (format 5.7).
 */
@Composable
internal fun Draw(component: Component, place: Modifier = Modifier, slot: Slot = Slot.ROOT, boxOnFrame: Boolean = false, footDown: Boolean = false) {
    val modifier = LocalKeepClear.current?.place(component)?.let { place.then(it) } ?: place
    when (component) {
        is Component.Container -> Container(component, modifier, slot, boxOnFrame, footDown)
        is Component.Stack -> Stack(component, modifier, boxOnFrame)
        is Component.Text -> Text(component, modifier)
        is Component.Image -> MessageImage(component, modifier)
        is Component.Divider -> Divider(component, modifier)
        is Component.Bullets -> Bullets(component, modifier)
        is Component.Spacer -> Spacer(if (slot.inRow) modifier else modifier.height(component.height.dp))
        is Component.Countdown -> Countdown(component, modifier)
        is Component.Progress -> ProgressBar(component, modifier)
        is Component.Tabs -> MessageTabs(component, modifier)
        is Component.Button -> MessageButton(component, modifier, oneLine = slot.inRow && component.width is Size.Fit)
        is Component.ChoicePicker -> ChoicePicker(component, modifier)
        is Component.TextField -> MessageTextField(component, modifier)
        is Component.Checkbox -> MessageCheckbox(component, modifier)
        is Component.Html -> HtmlDocument(component, modifier)
        is Component.Video -> MessageVideo(component, modifier)
    }
}

@Composable
private fun Container(container: Component.Container, modifier: Modifier, slot: Slot, boxOnFrame: Boolean, footDown: Boolean = false) {
    val palette = LocalPalette.current
    val display = LocalDisplay.current
    var outer = modifier
    if (!boxOnFrame) {
        outer = outer.box(palette, container.borderRadius, container.backgroundColor, container.gradient, container.borderColor, container.effects)
    }
    val actions = container.actions
    if (actions != null && container.id != null) {
        outer = outer
            .semantics(mergeDescendants = true) {
                container.label?.let { contentDescription = it }
                role = Role.Button
            }
            .clickable { display.activate(container.id, actions) }
            .defaultMinSize(TOUCH, TOUCH)
    }
    outer = outer.padding(container.padding)
    LocalKeepClear.current?.inside(container)?.let { outer = outer.then(it) }
    val fixed = container.height is Size.Units || (container.height is Size.Fill && slot.fixedHeight)
    val childSlot = Slot(inRow = container.isRow, align = container.align, fixedHeight = fixed)
    if (container.isButtonRow) {
        ButtonRow(container, outer)
    } else if (container.isRow) {
        val last = container.children.lastIndex
        val reserve = buttonRowReserve(container)
        // A stretched row is as tall as its tallest child (format 7.4). Stretch only extends rows
        // and columns, and intrinsic sizes don't know a fit button leaves its text room, so a row
        // of text and a fit button with neither is left to its own height.
        val stretches = reserve == null || container.children.any { it is Component.Container }
        if (container.align == "stretch" && !fixed && stretches && !lacksIntrinsics(container)) outer = outer.height(IntrinsicSize.Min)
        if (container.scrollable) {
            // Its children keep their widths and scroll sideways past its end (format 6.16).
            Row(outer.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(container.gap.dp)) {
                container.children.forEachIndexed { index, it -> ChildOfRow(it, childSlot, index == 0, index == last, scrolling = true) }
            }
            return
        }
        Row(outer, horizontalArrangement = arrangement(container.justify, container.gap)) {
            container.children.forEachIndexed { index, it -> ChildOfRow(it, childSlot, index == 0, index == last, reserve = reserve) }
        }
    } else {
        // A fullscreen message's words at the top, its last buttons (or else its last block) at the foot.
        val foot = if (footDown && container.justify == "start") trailingButtons(container.children).takeIf { it > 0 } ?: 1 else 0
        val arrangement = if (foot > 0 && container.children.size > 1) FootDown(container.gap.dp, container.children.size - foot)
        else verticalArrangement(container.justify, container.gap)
        // As wide as its content in a row: children that fill take its widest child's width, not
        // the row's, as on the web, so the columns beside it keep their room.
        if (slot.inRow && sizing(container, inRow = true).width is Size.Fit && !lacksIntrinsics(container)) {
            outer = outer.width(IntrinsicSize.Max)
        }
        Column(outer, verticalArrangement = arrangement) {
            container.children.forEach { ChildOfColumn(it, childSlot) }
        }
    }
}

/** How many of [children] at the end are buttons, or rows and columns of buttons; never all of them. */
internal fun trailingButtons(children: List<Component>): Int {
    fun buttons(child: Component): Boolean = child is Component.Button ||
        (child is Component.Container && child.children.isNotEmpty() && child.children.all(::buttons))
    val count = children.reversed().takeWhile(::buttons).size
    return if (count < children.size) count else 0
}

/** [gap] apart, the children from [split] on placed at the bottom of the column. */
private class FootDown(private val gap: androidx.compose.ui.unit.Dp, private val split: Int) : Arrangement.Vertical {
    override val spacing = gap
    override fun androidx.compose.ui.unit.Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) {
        val space = gap.roundToPx()
        var top = 0
        for (index in 0 until split) {
            outPositions[index] = top
            top += sizes[index] + space
        }
        var bottom = totalSize
        for (index in sizes.indices.reversed()) {
            if (index < split) break
            bottom -= sizes[index]
            outPositions[index] = maxOf(bottom, top)
            bottom -= space
        }
    }
}

private val SPACES = Regex("\\s+")

/**
 * In a row with a fit-width button and text, the width the text keeps: each text's longest word,
 * plus the gap before it. Null in any other row.
 */
@Composable
private fun buttonRowReserve(container: Component.Container): Int? {
    val children = container.children
    if (children.none { it is Component.Button && it.width is Size.Fit } || children.none { it is Component.Text }) return null
    val measurer = rememberTextMeasurer()
    val gap = with(LocalDensity.current) { container.gap.dp.roundToPx() }
    var reserve = 0
    for (child in children) {
        if (child !is Component.Text) continue
        val style = textStyleOf(child)
        val words = (child.spans?.joinToString("") { it.text } ?: child.text.orEmpty())
            .let { child.style.transform(it) }
            .split(SPACES).filter { it.isNotEmpty() }
        val longest = words.maxOfOrNull { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width } ?: 0
        reserve += longest + gap
    }
    return reserve
}

/** Space between: at least [gap] apart, any space left shared between them (CSS `gap` with `space-between`). */
private class SpaceBetweenAtLeast(private val gap: androidx.compose.ui.unit.Dp) : Arrangement.HorizontalOrVertical {
    override val spacing = gap

    override fun androidx.compose.ui.unit.Density.arrange(totalSize: Int, sizes: IntArray, layoutDirection: androidx.compose.ui.unit.LayoutDirection, outPositions: IntArray) {
        arrange(totalSize, sizes, outPositions)
        // Right to left: the same spacing, mirrored.
        if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) {
            for (i in sizes.indices) outPositions[i] = totalSize - outPositions[i] - sizes[i]
        }
    }

    override fun androidx.compose.ui.unit.Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) {
        val space = gap.roundToPx()
        val used = sizes.sum() + space * (sizes.size - 1).coerceAtLeast(0)
        val extra = if (sizes.size > 1) (totalSize - used).coerceAtLeast(0).toFloat() / (sizes.size - 1) else 0f
        var at = 0f
        for (i in sizes.indices) {
            outPositions[i] = kotlin.math.round(at).toInt()
            at += sizes[i] + space + extra
        }
    }
}

internal fun arrangement(justify: String, gap: Int): Arrangement.Horizontal = when (justify) {
    "center" -> Arrangement.spacedBy(gap.dp, Alignment.CenterHorizontally)
    "end" -> Arrangement.spacedBy(gap.dp, Alignment.End)
    "spaceBetween" -> SpaceBetweenAtLeast(gap.dp)
    else -> Arrangement.spacedBy(gap.dp, Alignment.Start)
}

private fun verticalArrangement(justify: String, gap: Int): Arrangement.Vertical = when (justify) {
    "center" -> Arrangement.spacedBy(gap.dp, Alignment.CenterVertically)
    "end" -> Arrangement.spacedBy(gap.dp, Alignment.Bottom)
    "spaceBetween" -> SpaceBetweenAtLeast(gap.dp)
    else -> Arrangement.spacedBy(gap.dp, Alignment.Top)
}

/**
 * Draws its children on top of one another: the first, at the back, sets the size; the others
 * are offered its width and placed by [Component.Stack.align]; anything outside is clipped (format 6.3).
 */
@Composable
private fun Stack(stack: Component.Stack, modifier: Modifier, boxOnFrame: Boolean) {
    val palette = LocalPalette.current
    val clear = LocalKeepClear.current
    val outer = (if (boxOnFrame) modifier else modifier.box(palette, stack.borderRadius, stack.backgroundColor, stack.gradient, stack.borderColor, stack.effects))
        .padding(stack.padding)
    val alignment = when (stack.align) {
        "top" -> Alignment.TopCenter
        "topEnd" -> Alignment.TopEnd
        "start" -> Alignment.CenterStart
        "center" -> Alignment.Center
        "end" -> Alignment.CenterEnd
        "bottomStart" -> Alignment.BottomStart
        "bottom" -> Alignment.BottomCenter
        "bottomEnd" -> Alignment.BottomEnd
        else -> Alignment.TopStart
    }
    Layout(
        // Each in a box of its own, which stays when a countdown that ended draws nothing.
        content = {
            stack.children.forEachIndexed { index, child ->
                Box(clear?.aside(child) ?: Modifier, propagateMinConstraints = true) { Draw(child, if (index > 0) widthInStack(child) else Modifier, Slot(inRow = false, align = "stretch", fixedHeight = false)) }
            }
        },
        modifier = outer
    ) { measurables, constraints ->
        val back = measurables.first().measure(constraints.copy(minHeight = 0))
        val offered = Constraints(maxWidth = back.width, maxHeight = back.height)
        val front = measurables.drop(1).map { it.measure(offered) }
        layout(back.width, back.height) {
            back.place(0, 0)
            front.forEach { placeable ->
                val at = alignment.align(
                    androidx.compose.ui.unit.IntSize(placeable.width, placeable.height),
                    androidx.compose.ui.unit.IntSize(back.width, back.height),
                    layoutDirection
                )
                // Mirrored already, by the alignment.
                placeable.place(at)
            }
        }
    }
}

/** Over a stack's first child, a row or column is as wide as what it holds, unless it asks for a width. */
private fun widthInStack(child: Component): Modifier = when {
    child !is Component.Container -> Modifier
    child.asksToFill -> Modifier.fillMaxWidth()
    child.width is Size.Units -> Modifier.width(child.width.value.dp)
    lacksIntrinsics(child) -> Modifier
    else -> Modifier.width(IntrinsicSize.Max)
}

/** [text]'s style: its variant's size and weight, in the theme's heading or muted colour (clause 8.2). */
@Composable
private fun textStyleOf(text: Component.Text): TextStyle {
    val palette = LocalPalette.current
    val variant = variant(text.variant)
    val color = when {
        variant.heading -> palette.color("heading") ?: palette.text
        text.variant == "caption" -> palette.color("mutedText") ?: palette.text
        else -> palette.text
    }
    return composeText(text.style, variant.size, variant.weight, variant.lineHeight, color, palette.theme.fontFamily)
        .copy(textAlign = textAlign(text.align))
}

@Composable
private fun Text(text: Component.Text, modifier: Modifier) {
    val palette = LocalPalette.current
    val display = LocalDisplay.current
    val variant = variant(text.variant)
    val style = textStyleOf(text)
    val content: AnnotatedString = text.spans?.let { spans(it, text.id, text.style.uppercase, palette, display) }
        ?: AnnotatedString(text.style.transform(text.text.orEmpty()))
    val focus = LocalStepFocus.current?.takeIf { text === it.heading }?.target ?: Modifier
    BasicText(
        text = content,
        style = style,
        maxLines = text.maxLines ?: Int.MAX_VALUE,
        overflow = if (text.maxLines != null) TextOverflow.Ellipsis else TextOverflow.Clip,
        modifier = modifier
            .then(focus)
            .semantics { if (variant.heading) heading() }
    )
}

internal fun textAlign(align: String) = when (align) {
    "center" -> TextAlign.Center
    "end" -> TextAlign.End
    else -> TextAlign.Start
}

/** Styled text drawn as one paragraph; a span with actions is a link to them (format 6.4). */
internal fun spans(
    spans: List<Span>,
    componentId: String?,
    uppercase: Boolean,
    palette: Palette,
    display: MessageDisplay
): AnnotatedString = buildAnnotatedString {
    for (span in spans) {
        val words = if (uppercase) span.text.uppercase() else span.text
        val style = SpanStyle(
            color = palette.color(span.textColor) ?: Color.Unspecified,
            fontWeight = spanWeight(span.bold),
            fontStyle = spanStyle(span.italic)
        )
        val actions = span.actions
        if (actions != null && componentId != null) {
            val link = LinkAnnotation.Clickable(
                tag = componentId,
                styles = TextLinkStyles(style.merge(SpanStyle(color = palette.color(span.textColor) ?: palette.accent, textDecoration = TextDecoration.Underline)))
            ) { display.activate(componentId, actions) }
            withLink(link) { append(words) }
        } else {
            withStyle(style) { append(words) }
        }
    }
}

@Composable
private fun Divider(divider: Component.Divider, modifier: Modifier) {
    val palette = LocalPalette.current
    // The theme's divider (the text at 15% unless the Brand kit sets one), or the text at 50%
    // when 2 or more thick (the Blocks board).
    val color = palette.color(divider.color)
        ?: if (divider.thickness >= 2) palette.text.copy(alpha = 0.5f) else palette.color("divider") ?: palette.text.copy(alpha = 0.15f)
    val alignment = when (divider.align) {
        "center" -> Alignment.Center
        "end" -> Alignment.CenterEnd
        else -> Alignment.CenterStart
    }
    Box(modifier.fillMaxWidth(), contentAlignment = alignment) {
        val line = when (val width = divider.width) {
            is Size.Units -> Modifier.widthIn(max = width.value.dp).fillMaxWidth()
            else -> Modifier.fillMaxWidth()
        }
        Box(line.height(divider.thickness.dp).background(color))
    }
}

@Composable
private fun Bullets(list: Component.Bullets, modifier: Modifier) {
    val palette = LocalPalette.current
    val base = variant("body")
    val style = composeText(list.style, base.size, base.weight, base.lineHeight, palette.text, palette.theme.fontFamily)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        list.items.forEachIndexed { index, item ->
            Row(Modifier.fillMaxWidth()) {
                BasicText(if (list.numbered) "${index + 1}." else "\u2022", style = style, modifier = Modifier.widthIn(min = 20.dp).padding(end = 8.dp))
                BasicText(list.style.transform(item), style = style, modifier = Modifier.weight(1f))
            }
        }
    }
}

/** Ticks down to its end by Kirora's clock while the message shows (format 6.13). */
@Composable
private fun Countdown(countdown: Component.Countdown, modifier: Modifier) {
    val palette = LocalPalette.current
    val display = LocalDisplay.current
    var left by remember { mutableLongStateOf(countdown.endsAt - display.kiroraNow()) }
    LaunchedEffect(countdown) {
        while (true) {
            left = countdown.endsAt - display.kiroraNow()
            if (left <= 0) {
                if (countdown.dismissAtZero) display.countdownEnded()
                break
            }
            // When the seconds shown, rounded up, next change.
            delay((left - 1) % 1_000L + 1)
        }
    }
    if (left <= 0) return
    val seconds = (left + 999) / 1_000
    val values = mutableMapOf<String, Long>()
    var rest = seconds
    for ((unit, size) in listOf("days" to 86_400L, "hours" to 3_600L, "minutes" to 60L, "seconds" to 1L)) {
        if (unit in countdown.units) {
            values[unit] = rest / size
            rest %= size
        }
    }
    val number = composeText(countdown.style, 24, FontWeight.Bold, 28f / 24f, palette.text, palette.theme.fontFamily)
        .copy(textAlign = TextAlign.Center, fontFeatureSettings = "tnum")
    // The unit in the number's colour (textColor, when set) at 75%.
    val label = composeText(countdown.style, 12, FontWeight.Normal, 16f / 12f, palette.text, palette.theme.fontFamily)
        .copy(fontSize = palette.scaled(12).sp, textAlign = TextAlign.Center, color = number.color.copy(alpha = number.color.alpha * 0.75f))
    val spoken = countdown.units.joinToString(", ") { "${values[it]} ${countdown.labels[it]}" }
    val shape = RoundedCornerShape(10.dp)
    // Boxes at least 56 wide on the accent's soft tint, 8 apart, each as wide as the widest, so
    // nothing shifts as they tick (the design's countdown).
    val gap = with(LocalDensity.current) { 8.dp.roundToPx() }
    val least = with(LocalDensity.current) { 56.dp.roundToPx() }
    val align = when (countdown.align) {
        "center" -> Alignment.CenterHorizontally
        "end" -> Alignment.End
        else -> Alignment.Start
    }
    Box(modifier.semantics(mergeDescendants = true) { contentDescription = spoken }, contentAlignment = Alignment.TopStart) {
        Layout(
            modifier = Modifier.fillMaxWidth(),
            content = {
                for (unit in countdown.units) {
                    Column(
                        Modifier
                            .background(palette.soft, shape)
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        BasicText(values[unit].toString().padStart(2, '0'), style = number)
                        BasicText(countdown.style.transform(countdown.labels[unit].orEmpty()), style = label)
                    }
                }
            }
        ) { measurables, constraints ->
            val count = measurables.size
            // No limit in a row that scrolls, or while a parent asks how wide it would be.
            val bounded = constraints.hasBoundedWidth
            val room = if (!bounded) Int.MAX_VALUE else ((constraints.maxWidth - gap * (count - 1)) / count).coerceAtLeast(0)
            val width = measurables.maxOf { it.maxIntrinsicWidth(Constraints.Infinity) }.coerceAtLeast(least).coerceAtMost(room)
            val placeables = measurables.map { it.measure(Constraints.fixedWidth(width)) }
            val height = placeables.maxOf { it.height }
            val total = width * count + gap * (count - 1)
            // placeRelative mirrors the whole row in right to left, so align as left to right here.
            val full = if (bounded) constraints.maxWidth else total
            val start = align.align(total, full, androidx.compose.ui.unit.LayoutDirection.Ltr)
            layout(full, height) {
                placeables.forEachIndexed { index, placeable -> placeable.placeRelative(start + index * (width + gap), 0) }
            }
        }
    }
}

/** A button's look by its variant (format 8.4), with each property it sets overriding the theme's. */
@Composable
private fun MessageButton(button: Component.Button, modifier: Modifier, oneLine: Boolean = false) {
    val palette = LocalPalette.current
    val display = LocalDisplay.current
    val (fill, content, edge) = when (button.variant) {
        "secondary" -> Triple(null, palette.accent, palette.accent)
        "link" -> Triple(null, palette.accent, null)
        else -> Triple(palette.accent, palette.buttonText, null)
    }
    val radius = button.borderRadius ?: palette.theme.borderRadius
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val resting = palette.color(button.backgroundColor) ?: fill
    // Pressed, as the Blocks board draws it: a filled button darker by black at 20%, the others
    // on the accent at 16%.
    val background = when {
        !pressed -> resting
        resting != null -> Color.Black.copy(alpha = 0.2f).compositeOver(resting)
        else -> palette.accent.copy(alpha = 0.16f).compositeOver(palette.background)
    }
    val border = palette.color(button.borderColor) ?: edge
    val style = composeText(button.style, palette.baseSize, FontWeight.SemiBold, 22f / 16f, content, palette.theme.fontFamily)
        .copy(textAlign = TextAlign.Center, fontSize = (button.style.fontSize ?: palette.baseSize).sp)
    val padding = button.padding
    val hasCopied = button.id != null && display.copied == button.id
    val words = if (hasCopied) display.words.copied else button.style.transform(button.text)
    val shape = shape(radius)
    var outer = modifier
    val depth = shadowOf(button.effects.shadow)
    if (depth > 0.dp) outer = outer.shadow(depth, shape, clip = false)
    if (button.effects.opacity < 1f) outer = outer.alpha(button.effects.opacity)
    if (background != null) outer = outer.background(background, shape)
    val borderWidth = button.effects.borderWidth ?: if (border != null) 1 else 0
    if (border != null && borderWidth > 0) outer = outer.border(borderWidth.dp, border, shape)
    outer = outer
        .clip(shape)
        .clickable(interaction, indication = null, role = Role.Button) { button.id?.let { display.activate(it, button.actions) } }
        .defaultMinSize(TOUCH, TOUCH)
    outer = if (padding != null) outer.padding(padding) else outer.padding(horizontal = BUTTON_SIDE, vertical = 12.dp)
    Box(outer, contentAlignment = Alignment.Center) {
        // A fit button in a row keeps its label on one line, ending in "…" past the row's width.
        if (hasCopied) {
            // The button keeps its label's width, so a longer "Copied" reaches into its side padding.
            BasicText(words, Modifier.wrapContentWidth(unbounded = true), style = style, maxLines = 1, softWrap = false)
        } else if (oneLine) BasicText(words, style = style, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        else BasicText(words, style = style)
    }
}

// ---- progress (format 6.17) and tabs (format 6.18) ---------------------------------------------

/** A bar with round ends, filled to its value out of its max; full past it, in its full colour. */
@Composable
private fun ProgressBar(progress: Component.Progress, modifier: Modifier) {
    val palette = LocalPalette.current
    val full = progress.value >= progress.max
    val fraction = (progress.value / progress.max).coerceIn(0.0, 1.0).toFloat()
    val fill = (if (full) palette.color(progress.fullColor) else null) ?: palette.color(progress.color) ?: palette.accent
    // The theme's divider: the text at 15% (#DCDCDD on white) unless the Brand kit sets one.
    val track = palette.color(progress.trackColor) ?: palette.color("divider") ?: palette.text.copy(alpha = 0.15f).compositeOver(palette.background)
    val shape = RoundedCornerShape(50)
    Box(
        modifier
            .fillMaxWidth()
            .height(progress.height.dp)
            .clip(shape)
            .background(track)
            .semantics {
                contentDescription = progress.label
                progressBarRangeInfo = ProgressBarRangeInfo(minOf(progress.value, progress.max).toFloat(), 0f..progress.max.toFloat())
            }
    ) {
        if (fraction > 0f) Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().clip(shape).background(fill))
    }
}

/**
 * A segmented switch of the labels on the accent's soft tint, the one showing lifted on the
 * message's colour, above its panel (the design's plan picker). Only the panel showing is drawn,
 * and only its questions are asked.
 */
@Composable
private fun MessageTabs(tabs: Component.Tabs, modifier: Modifier) {
    val palette = LocalPalette.current
    val display = LocalDisplay.current
    val shown = (display.tabShown[tabs] ?: 0).coerceIn(0, tabs.tabs.lastIndex)
    val segment = RoundedCornerShape(8.dp)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(palette.soft, RoundedCornerShape(10.dp))
                .padding(3.dp)
                .selectableGroup()
        ) {
            tabs.tabs.forEachIndexed { index, tab ->
                val isShown = index == shown
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 36.dp)
                        .then(if (isShown) Modifier.shadow(1.dp, segment).background(palette.background, segment) else Modifier)
                        .semantics {
                            role = Role.Tab
                            selected = isShown
                        }
                        // Not clipped: Compose then takes touches 48 high around it.
                        .clickable(interactionSource = null, indication = null) { display.showTab(tabs, index) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    BasicText(
                        tab.label,
                        style = androidx.compose.ui.text.TextStyle(
                            color = if (isShown) palette.text else palette.muted,
                            fontSize = palette.scaled(14).sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = fontFamily(palette.theme.fontFamily),
                            textAlign = TextAlign.Center
                        )
                    )
                }
            }
        }
        // The panel's children 10 apart, as on iOS and the web.
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val slot = Slot(inRow = false, align = "stretch", fixedHeight = false)
            // Each panel its own: one tab's options, video or HTML never carry over to the next.
            key(shown) { tabs.tabs[shown].children.forEach { ChildOfColumn(it, slot) } }
        }
    }
}

