package com.kirora.androidsdk.inapp.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as GeometrySize
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.center
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.zIndex
import com.kirora.androidsdk.inapp.Component
import com.kirora.androidsdk.inapp.MessageDisplay
import com.kirora.androidsdk.inapp.Padding
import com.kirora.androidsdk.inapp.Size

/** How long a transition takes (format 12.1). */
internal const val TRANSITION_MS = 250

/**
 * A message's content with its frame (format 5): the root's fill, border and corners extended
 * behind the close control (5.7), progress over a step of several (correction 16), and content
 * taller than [maxHeight] scrolling under the close control (5.3).
 */
@Composable
internal fun MessageFrame(
    display: MessageDisplay,
    modifier: Modifier = Modifier,
    maxHeight: Dp? = null,
    /** Fills the screen: square corners and no shadow (format 5.3). */
    filling: Boolean = false,
    closable: Boolean = true
) {
    val message = display.message
    DisposableEffect(display) {
        display.appearing()
        onDispose { }
    }
    LaunchedEffect(display, display.loading) {
        // Hidden until its HTML has loaded.
        if (display.loading) return@LaunchedEffect
        withFrameNanos { }
        display.drawn()
    }
    val dark = isDark()
    val palette = remember(message, dark) { Palette(message.theme, dark) }
    val context = LocalContext.current
    val reducedMotion = remember { prefersReducedMotion(context) }
    val mode = display.delivery.mode
    val inline = mode == "inline"
    val sideClose = mode == "banner" || inline
    CompositionLocalProvider(
        LocalPalette provides palette,
        LocalIndication provides Ripple(palette.text),
        LocalDisplay provides display,
        LocalLayoutDirection provides direction(message.rtl)
    ) {
        val root = display.step.root
        val radius = when {
            filling -> 0
            else -> boxRadius(root) ?: if (inline) 0 else message.theme.borderRadius
        }
        val fill = cardColorName(root, palette, inline)
        val card = remember { CardLayout() }
        var frame = modifier.onPlaced(card::placed)
        if (!inline && !filling) frame = frame.then(Modifier.box(palette, radius, null, null, null, com.kirora.androidsdk.inapp.Effects(null, false, "large", 1f)))
        // In dark mode, where a shadow hardly shows, a faint edge too (as on the web); not on a
        // tooltip, whose edge couldn't follow its arrow.
        if (!inline && !filling && dark && mode != "tooltip") frame = frame.border(1.dp, palette.text.copy(alpha = 0.08f), RoundedCornerShape(radius.dp))
        // The root's border colour, width and style all go on the frame, together.
        frame = frame.box(palette, radius, fill, boxGradient(root), boxBorder(root), boxBorderOnly(root))
        // Its fill reaches the screen's edges; what it holds keeps to the safe area.
        if (filling) frame = frame.windowInsetsPadding(WindowInsets.safeDrawing)
        if (maxHeight != null) frame = frame.heightIn(max = maxHeight)
        // A modal's or fullscreen message's sits over its corner; the others have theirs beside or above.
        val closeOver = closable && (mode == "modal" || mode == "fullscreen")
        val inset = if (filling) 8 else 4
        val scroll = rememberScrollState()
        val close: @Composable () -> Unit = {
            if (closable) CloseControl(display, card, Modifier.padding(inset.dp))
        }
        val body: @Composable (Modifier) -> Unit = { bodyModifier ->
            if (filling) {
                Column(bodyModifier) {
                    Progress(display, inset.takeIf { closeOver })
                    // The root as tall as what's left of the screen at least, so its foot can sit at the bottom.
                    BoxWithConstraints(Modifier.weight(1f)) {
                        // This box's height: the frame's own maxHeight parameter would shadow it.
                        val tall = this.maxHeight
                        Column(Modifier.verticalScroll(scroll)) { StepContent(display, reducedMotion, filling, scroll, tall, closeInset = inset.takeIf { closeOver }) }
                    }
                }
            } else if (inline) {
                // In the app's own layout, which may scroll and offer any height: as tall as its
                // content, never scrolling itself (a weighted or scrolling box would get no height).
                Column(bodyModifier) {
                    Progress(display)
                    StepContent(display, reducedMotion, filling, scroll = null)
                }
            } else {
                // Once the step's words scroll, its last buttons move below them, with a rule
                // above, unless they'd take more than a third of the message (as on the web).
                val root = display.step.root as? Component.Container
                val trailing = if (root != null && !root.isRow && !sideClose) trailingButtons(root.children) else 0
                var pinned by remember(display.stepId) { mutableStateOf(false) }
                val canPin = trailing > 0 && maxHeight != null && trailing * 56 <= maxHeight.value / 3
                // The words' box: its height, and the most it may take.
                var boxHeight by remember { mutableIntStateOf(0) }
                var boxMax by remember { mutableIntStateOf(Int.MAX_VALUE) }
                val margin = with(LocalDensity.current) { 24.dp.roundToPx() }
                // Until it's first measured, a scroll says there's no end to it.
                val measured = scroll.maxValue != Int.MAX_VALUE
                LaunchedEffect(scroll.maxValue, canPin, boxHeight, boxMax) {
                    when {
                        !measured -> Unit
                        canPin && scroll.maxValue > 0 -> pinned = true
                        // Back in line once the words fit with room to spare, so a moment's
                        // scrolling while the message first lays out doesn't pin them for good.
                        pinned && scroll.maxValue == 0 && boxHeight <= boxMax - margin -> pinned = false
                    }
                }
                val pin = pinned && canPin && root != null
                Column(bodyModifier) {
                    Box(
                        Modifier
                            .weight(1f, fill = false)
                            .layout { measurable, constraints ->
                                if (boxMax != constraints.maxHeight) boxMax = constraints.maxHeight
                                val placeable = measurable.measure(constraints)
                                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                            }
                            .onSizeChanged { boxHeight = it.height }
                    ) {
                        // With nothing to scroll it leaves drags alone, or a banner couldn't be swiped by its words.
                        Column(Modifier.verticalScroll(scroll, enabled = scroll.maxValue > 0)) {
                            Progress(display, inset.takeIf { closeOver })
                            StepContent(display, reducedMotion, filling, scroll, without = if (pin) trailing else 0, closeInset = inset.takeIf { closeOver })
                        }
                        // While there's more below, the words' last 40 fade into the card.
                        if (measured && scroll.canScrollForward) {
                            CardFade(display.step.root, card, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(40.dp))
                        }
                    }
                    if (pin) Footer(root!!, trailing, palette)
                }
            }
        }
        if (sideClose && closable) {
            Row(frame) {
                body(Modifier.weight(1f, fill = true))
                // Sized by the content: filling the height would stretch the banner to its limit.
                close()
            }
        } else if (closeOver) {
            Box(frame) {
                // First, so that focus and screen readers reach it before the message, but drawn on top.
                val scrolled by remember { derivedStateOf { scroll.value > 0 } }
                val needsDisc = remember(root, inset) { !display.showsProgress && KeepClear(root, inset).needsDisc }
                val under = palette.color(fill) ?: palette.background
                CloseControl(
                    display,
                    card,
                    Modifier.align(Alignment.TopEnd).zIndex(1f).padding(inset.dp),
                    discColor = if (scrolled || needsDisc) under else null
                )
                body(if (filling) Modifier.fillMaxSize() else Modifier)
            }
        } else {
            Column(frame) {
                if (closable) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { close() }
                }
                body(if (filling) Modifier.weight(1f, fill = true) else Modifier)
            }
        }
    }
}

/**
 * The colour a message's card is filled with: its root's own, or the theme's background, also for
 * a name the theme doesn't have, so its words are never over nothing. Null for an inline message
 * that sets none, which is part of the app's screen (format 8.2).
 */
private fun cardColorName(root: Component, palette: Palette, inline: Boolean): String? {
    val own = boxBackground(root) ?: return if (inline) null else "background"
    return if (palette.color(own) != null) own else "background"
}

/** The colour of a card of [size] at [point], with its root's gradient, if it has one, over its fill. */
internal fun cardColorAt(root: Component, palette: Palette, size: GeometrySize, point: Offset): Color {
    val fill = palette.color(boxBackground(root)) ?: palette.background
    return boxGradient(root)?.let { gradientColorAt(it, palette, size, point).compositeOver(fill) } ?: fill
}

internal fun boxRadius(root: Component): Int? = when (root) {
    is Component.Container -> root.borderRadius.takeIf { it > 0 }
    is Component.Stack -> root.borderRadius.takeIf { it > 0 }
    else -> null
}

private fun boxBackground(root: Component): String? = when (root) {
    is Component.Container -> root.backgroundColor
    is Component.Stack -> root.backgroundColor
    else -> null
}

private fun boxGradient(root: Component) = when (root) {
    is Component.Container -> root.gradient
    is Component.Stack -> root.gradient
    else -> null
}

/** The root's border width and style, without its shadow or opacity. */
private fun boxBorderOnly(root: Component): com.kirora.androidsdk.inapp.Effects? {
    val effects = when (root) {
        is Component.Container -> root.effects
        is Component.Stack -> root.effects
        else -> null
    } ?: return null
    return com.kirora.androidsdk.inapp.Effects(effects.borderWidth, effects.dashed, "none", 1f)
}

private fun boxBorder(root: Component): String? = when (root) {
    is Component.Container -> root.borderColor
    is Component.Stack -> root.borderColor
    else -> null
}

/** Where the focus goes when the step changes: its first heading, or the step itself without one (format 14.8). */
internal class StepFocus(val heading: Component.Text?, val target: Modifier)

internal val LocalStepFocus = staticCompositionLocalOf<StepFocus?> { null }

private fun firstHeading(component: Component): Component.Text? =
    (component as? Component.Text)?.takeIf { variant(it.variant).heading }
        ?: component.childComponents.firstNotNullOfOrNull(::firstHeading)

/** The step on screen, changing as format 12.1 asks: none, a fade or a slide, never with reduced motion. */
@Composable
private fun StepContent(display: MessageDisplay, reducedMotion: Boolean, filling: Boolean, scroll: ScrollState?, tall: Dp? = null, without: Int = 0, closeInset: Int? = null) {
    val kind = if (reducedMotion) "none" else display.message.animation.step
    AnimatedContent(
        targetState = display.stepId,
        transitionSpec = {
            val back = display.wentBack
            when (kind) {
                "fade" -> ContentTransform(fadeIn(tween(TRANSITION_MS)), fadeOut(tween(TRANSITION_MS)))
                "slide" -> (slideInHorizontally(tween(TRANSITION_MS)) { if (back) -it / 4 else it / 4 } + fadeIn(tween(TRANSITION_MS)))
                    .togetherWith(slideOutHorizontally(tween(TRANSITION_MS)) { if (back) it / 4 else -it / 4 } + fadeOut(tween(TRANSITION_MS)))
                else -> ContentTransform(fadeIn(tween(0)), fadeOut(tween(0)))
            }
        },
        label = "step"
    ) { stepId ->
        val step = display.message.step(stepId) ?: return@AnimatedContent
        val root = step.root.let { if (without > 0 && it is Component.Container) it.with(it.children.dropLast(without), it.padding) else it }
        val requester = remember { FocusRequester() }
        val focus = remember(step) { StepFocus(firstHeading(step.root), Modifier.focusRequester(requester).focusable()) }
        // As it comes in, not for the step the message opens on: that one has the window's focus.
        LaunchedEffect(Unit) {
            if (display.stepChanges == 0) return@LaunchedEffect
            scroll?.scrollTo(0)
            runCatching { requester.requestFocus() }
        }
        val whole = if (focus.heading == null) focus.target else Modifier
        val clear = remember(step, closeInset) {
            closeInset?.takeUnless { display.showsProgress }?.let { KeepClear(step.root, it) }
        }
        CompositionLocalProvider(LocalStepFocus provides focus, LocalKeepClear provides clear) {
            Draw(root, whole.fillMaxWidth().then(if (tall != null) Modifier.heightIn(min = tall) else Modifier), boxOnFrame = true, footDown = tall != null)
        }
    }
}

private val MessageDisplay.showsProgress: Boolean get() = message.progress != "none" && message.steps.size > 1

/**
 * Where the customer is in a message of several steps: dots, or "Step 2 of 3" (correction 16).
 * [closeInset]: the close button is over the corner, that far from it.
 */
@Composable
private fun Progress(display: MessageDisplay, closeInset: Int? = null) {
    if (!display.showsProgress) return
    val message = display.message
    val count = message.steps.size
    val palette = LocalPalette.current
    val words = display.words.stepOf(display.stepNumber, count, message.language)
    val start = (display.step.root as? Component.Container)?.padding?.start ?: 0
    val top = (display.step.root as? Component.Container)?.padding?.top ?: 0
    val end = if (closeInset != null) closeEnd(closeInset) else 16
    // The step below it starts with its own padding.
    val least = if (closeInset != null) maxOf(20, closeEnd(closeInset) - 2 * top) else 20
    val place = Modifier.padding(start = start.dp, top = top.dp, end = end.dp).heightIn(min = least.dp)
    if (message.progress == "text") {
        BasicText(
            words,
            style = TextStyle(color = palette.muted, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp),
            modifier = place
        )
        return
    }
    Row(
        place.semantics(mergeDescendants = true) { contentDescription = words },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(count) { dot ->
            Box(Modifier.size(6.dp).background(if (dot + 1 == display.stepNumber) palette.accent else palette.accent.copy(alpha = 0.35f), RoundedCornerShape(3.dp)))
        }
    }
}

/** A message's card as it's laid out, for its close button to find the colour drawn behind it. */
internal class CardLayout {
    /** Read as something is drawn, so it's drawn again when the card changes size. */
    var size by mutableStateOf(IntSize.Zero)
        private set
    private var coordinates: LayoutCoordinates? = null

    fun placed(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
        size = coordinates.size
    }

    /** Where [point] of [part], something on the card, is on the card. */
    fun positionOf(part: LayoutCoordinates, point: Offset): Offset = coordinates?.localPositionOf(part, point) ?: Offset.Zero
}

/** The [card]'s own fill and gradient, as they are where this is, from see-through at the top to solid. */
@Composable
private fun CardFade(root: Component, card: CardLayout, modifier: Modifier) {
    val palette = LocalPalette.current
    var positionOnCard by remember { mutableStateOf(Offset.Zero) }
    Canvas(modifier.onPlaced { positionOnCard = card.positionOf(it, Offset.Zero) }.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
        drawRect(palette.color(boxBackground(root)) ?: palette.background)
        boxGradient(root)?.let { gradient ->
            translate(-positionOnCard.x, -positionOnCard.y) { drawRect(gradientBrush(gradient, palette), size = card.size.toSize()) }
        }
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)), blendMode = BlendMode.DstIn)
    }
}

/**
 * The close icon's colour on what's drawn behind its centre (correction 24): on the theme's
 * background the text at 60%; on any other colour, and on any gradient, the text or buttonText
 * colour that stands out more, at 80%. buttonText is checked against the accent, so it's the safe
 * one on a brand fill.
 */
private fun closeColor(palette: Palette, colorBehind: Color, isOnGradient: Boolean): Color {
    if (colorBehind == palette.background && !isOnGradient) return palette.text.copy(alpha = 0.6f)
    fun contrast(a: Color, b: Color): Float {
        val (light, dark) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (light + 0.05f) / (dark + 0.05f)
    }
    val on = if (contrast(palette.text, colorBehind) >= contrast(palette.buttonText, colorBehind)) palette.text else palette.buttonText
    return on.copy(alpha = 0.8f)
}

/** A 48 square with a 10 cross, named "Close" (format 5.7), on a round disc of [discColor] where it's over content. */
@Composable
internal fun CloseControl(display: MessageDisplay, card: CardLayout, modifier: Modifier = Modifier, discColor: Color? = null) {
    val palette = LocalPalette.current
    val root = display.step.root
    var crossCenter by remember { mutableStateOf(Offset.Zero) }
    Box(
        modifier
            .size(TOUCH)
            .clip(CircleShape)
            .semantics {
                contentDescription = display.words.close
                role = Role.Button
            }
            .clickable { display.close() },
        contentAlignment = Alignment.Center
    ) {
        // The design's close icon: a 10 cross, 2 wide, in the colour of the text it sits on.
        if (discColor != null) Box(Modifier.size(32.dp).background(discColor.copy(alpha = 0.85f), CircleShape))
        Canvas(
            Modifier.size(10.dp).onPlaced { crossCenter = card.positionOf(it, it.size.center.toOffset()) }
        ) {
            // Worked out as it's drawn, so a gradient's colour here follows the card's size.
            val colorBehind = discColor ?: cardColorAt(root, palette, card.size.toSize(), crossCenter)
            val color = closeColor(palette, colorBehind, isOnGradient = discColor == null && boxGradient(root) != null)
            val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
            drawLine(color, Offset.Zero, Offset(size.width, size.height), stroke.width, StrokeCap.Round)
            drawLine(color, Offset(size.width, 0f), Offset(0f, size.height), stroke.width, StrokeCap.Round)
        }
    }
}

/** [this] container holding only [children], inside [padding]. */
private fun Component.Container.with(children: List<Component>, padding: Padding) = Component.Container(
    id, isRow, children, gap, align, justify, padding, width, height, backgroundColor, gradient, borderColor,
    borderRadius, effects, actions, label, scrollable, asksToFill
)

/** The step's last [count] buttons, below its scrolling words: its side and bottom padding, 12 above, and a rule. */
@Composable
private fun Footer(root: Component.Container, count: Int, palette: Palette) {
    val buttons = root.children.takeLast(count)
    val plain = Component.Container(
        null, false, buttons, root.gap, root.align, "start",
        Padding(12, root.padding.end, root.padding.bottom, root.padding.start),
        Size.Fill, Size.Fit, null, null, null, 0, com.kirora.androidsdk.inapp.Effects(null, false, "none", 1f), null, null
    )
    val rule = palette.text.copy(alpha = 0.15f)
    Box(Modifier.fillMaxWidth().drawBehind { drawLine(rule, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx()) }) {
        Draw(plain, Modifier.fillMaxWidth())
    }
}
