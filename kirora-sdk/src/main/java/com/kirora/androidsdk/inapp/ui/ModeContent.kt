package com.kirora.androidsdk.inapp.ui

import android.graphics.Rect
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as GeometrySize
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.kirora.androidsdk.inapp.MessageDisplay
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** How far a modal slides in from (format 12.1), as the web SDK does. */
private val SLIDE = 40.dp

/** The customer asked for less motion: slide and scale become a fade (format 12.2). */
private fun gentle(kind: String, reducedMotion: Boolean) = if (reducedMotion && (kind == "slide" || kind == "scale")) "fade" else kind

/** The appearing transition named (format 12.1); a slide moves by what [slideBy] gives for its height. */
internal fun enterOf(kind: String, reducedMotion: Boolean, slideBy: (Int) -> Int): EnterTransition = when (gentle(kind, reducedMotion)) {
    "none" -> EnterTransition.None
    "slide" -> slideInVertically(tween(TRANSITION_MS), slideBy) + fadeIn(tween(TRANSITION_MS))
    "scale" -> scaleIn(tween(TRANSITION_MS), initialScale = 0.92f) + fadeIn(tween(TRANSITION_MS))
    else -> fadeIn(tween(TRANSITION_MS))
}

internal fun exitOf(kind: String, reducedMotion: Boolean, slideBy: (Int) -> Int): ExitTransition = when (gentle(kind, reducedMotion)) {
    "none" -> ExitTransition.None
    "slide" -> slideOutVertically(tween(TRANSITION_MS), slideBy) + fadeOut(tween(TRANSITION_MS))
    "scale" -> scaleOut(tween(TRANSITION_MS), targetScale = 0.92f) + fadeOut(tween(TRANSITION_MS))
    else -> fadeOut(tween(TRANSITION_MS))
}

/** autoDismiss waits while a finger is on the message (format 5.2); every touch still reaches it. */
internal fun Modifier.holdWhileTouched(display: MessageDisplay): Modifier = pointerInput(display) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        display.touched(true)
        try {
            // Until the last finger lifts, whatever the gesture became: a scroll holds it too.
            do {
                val event = awaitPointerEvent(PointerEventPass.Final)
            } while (event.changes.any { it.pressed })
        } finally {
            display.touched(false)
        }
    }
}

/** Unseen, and silent to TalkBack, until the message's html has loaded (format 17.4); then it fades in. */
@Composable
internal fun Modifier.onceLoaded(display: MessageDisplay): Modifier {
    val alpha by animateFloatAsState(if (display.loading) 0f else 1f, tween(TRANSITION_MS), label = "loaded")
    return when {
        display.loading -> graphicsLayer { this.alpha = alpha }.clearAndSetSemantics { }
        alpha < 1f -> graphicsLayer { this.alpha = alpha }
        else -> this
    }
}

/**
 * A modal or fullscreen message in its own window (format 5.3): a modal over the cover, at most
 * [Display.maxWidth] wide and 85% of the safe area high; a fullscreen one filling the screen, its
 * content in the safe area.
 */
@Composable
internal fun ModalContent(display: MessageDisplay, shown: MutableTransitionState<Boolean>) {
    val settings = display.message.display
    val filling = display.delivery.mode == "fullscreen"
    val context = LocalContext.current
    val reducedMotion = remember { prefersReducedMotion(context) }
    val density = LocalDensity.current
    val slide = with(density) { SLIDE.roundToPx() }
    val fromTop = settings.position == "top"
    val animation = display.message.animation
    val dark = isDark()
    val root = display.step.root
    val windowSize = LocalWindowInfo.current.containerSize
    val bars = WindowInsets.navigationBars
    // On a phone on its side, the navigation bar may be at the left or right.
    val navigationBarPoint = when {
        bars.getRight(density, LayoutDirection.Ltr) > 0 -> Offset(windowSize.width.toFloat(), windowSize.height / 2f)
        bars.getLeft(density, LayoutDirection.Ltr) > 0 -> Offset(0f, windowSize.height / 2f)
        else -> Offset(windowSize.width / 2f, windowSize.height.toFloat())
    }
    // A fullscreen message fills the window: its own colour is behind each bar.
    val palette = remember(display, dark) { Palette(display.message.theme, dark) }
    fun colorBehindBarAt(point: Offset) = cardColorAt(root, palette, windowSize.toSize(), point)
    val cover = if (filling) colorBehindBarAt(Offset(windowSize.width / 2f, 0f)) else Color(settings.overlay)
    BarIconsOver(cover, if (filling) colorBehindBarAt(navigationBarPoint) else cover)
    Box(Modifier.fillMaxSize().semantics { paneTitle = display.words.messageWindow }.onceLoaded(display)) {
        AnimatedVisibility(shown, enter = fadeIn(tween(TRANSITION_MS)), exit = fadeOut(tween(TRANSITION_MS))) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(cover)
                    .pointerInput(settings.dismissOnOutsideTap) {
                        detectTapGestures { if (settings.dismissOnOutsideTap && !filling) display.close(outside = true) }
                    }
            )
        }
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                // A fullscreen message keeps its content to the safe area itself.
                .then(if (filling) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing)),
            contentAlignment = when {
                filling -> Alignment.TopCenter
                settings.position == "top" -> Alignment.TopCenter
                settings.position == "bottom" -> Alignment.BottomCenter
                else -> Alignment.Center
            }
        ) {
            val safeHeight = maxHeight
            AnimatedVisibility(
                shown,
                enter = enterOf(animation.enter, reducedMotion) { if (filling || !fromTop) slide else -slide },
                exit = exitOf(animation.exit, reducedMotion) { if (filling || !fromTop) slide else -slide }
            ) {
                if (filling) {
                    MessageFrame(display, Modifier.fillMaxSize().holdWhileTouched(display), filling = true)
                } else {
                    MessageFrame(
                        display,
                        Modifier
                            .padding(24.dp)
                            .widthIn(max = settings.maxWidth.dp)
                            .fillMaxWidth()
                            .holdWhileTouched(display),
                        maxHeight = safeHeight * 0.85f
                    )
                }
            }
        }
    }
}

/**
 * A banner at the top or bottom of the screen, up to 600 wide and 40% of the safe area high, 12
 * from its edge (format 5.3). Announced as it appears and never focused (format 16); swiped
 * towards its edge, it closes (format 5.2).
 */
@Composable
internal fun BannerContent(display: MessageDisplay, shown: MutableTransitionState<Boolean>, insets: PaddingValues, swiped: () -> Unit) {
    val top = display.message.display.position != "bottom"
    val context = LocalContext.current
    val reducedMotion = remember { prefersReducedMotion(context) }
    val animation = display.message.animation
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    var height by remember { mutableStateOf(1) }
    Box(
        Modifier
            .onceLoaded(display)
            .fillMaxWidth()
            .padding(insets)
            .padding(12.dp),
        contentAlignment = if (top) Alignment.TopCenter else Alignment.BottomCenter
    ) {
        AnimatedVisibility(
            shown,
            enter = enterOf(animation.enter, reducedMotion) { if (top) -it * 2 else it * 2 },
            exit = exitOf(animation.exit, reducedMotion) { if (top) -it * 2 else it * 2 }
        ) {
            MessageFrame(
                display,
                Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    // Outside the offset: measured on what moves, the drag would fall behind the finger.
                    .draggable(
                        orientation = Orientation.Vertical,
                        state = rememberDraggableState { delta ->
                            // Only towards its edge.
                            val next = offset.value + delta
                            scope.launch { offset.snapTo(if (top) minOf(next, 0f) else maxOf(next, 0f)) }
                        },
                        onDragStopped = { velocity ->
                            val far = abs(offset.value) > height * 0.4f
                            val flung = if (top) velocity < -1_000f else velocity > 1_000f
                            if ((far || flung) && !display.wasTouchedAsItOpened) {
                                swiped()
                                display.close()
                            } else {
                                offset.animateTo(0f, tween(TRANSITION_MS))
                            }
                        }
                    )
                    .offset { IntOffset(0, offset.value.roundToInt()) }
                    .graphicsLayer { alpha = 1f - (abs(offset.value) / maxOf(height, 1)).coerceIn(0f, 0.6f) }
                    .holdWhileTouched(display)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .onSizeChanged { height = it.height },
                maxHeight = screenHeight * 0.4f
            )
        }
    }
}

/** The gap between a tooltip and its element, and its least distance from the safe area's edge (correction 19). */
private val GAP = 14.dp

/** The tooltip arrow's square, as wide as the web's. */
private val ARROW = 14.dp
private val EDGE = 12.dp

/**
 * A tooltip beside the element of the step on screen, up to 280 wide and 40% of the safe area
 * high, on the side asked or, for `auto`, the side with the most room (format 5.5). It moves with
 * its element and hides while the element is off screen. A tour's spotlight dims everything but
 * the element (correction 17). A tap outside closes it.
 */
@Composable
internal fun TooltipContent(
    display: MessageDisplay,
    shown: MutableTransitionState<Boolean>,
    /** The system bars, cutout and keyboard, as left, top, right and bottom. */
    safe: PaddingValues = PaddingValues(),
    /** Whether its element is on screen, and so the tooltip. */
    inView: (Boolean) -> Unit = display::inView,
    bounds: (String) -> Rect?
) {
    val settings = display.message.display
    val step = display.step
    val elementId = step.target?.elementId ?: settings.elementId.orEmpty()
    val side = step.target?.position ?: settings.position
    val rect by produceState(bounds(elementId), elementId) {
        while (true) {
            withFrameNanos { }
            value = bounds(elementId)
        }
    }
    LaunchedEffect(rect != null) { inView(rect != null) }
    val density = LocalDensity.current
    // The message's own, which start and end follow, whatever the device's.
    val left = !display.message.rtl
    val context = LocalContext.current
    val reducedMotion = remember { prefersReducedMotion(context) }
    val spotlight = settings.spotlight
    val dark = isDark()
    val root = step.root
    val palette = remember(display, dark) { Palette(display.message.theme, dark) }
    // The card's own where the arrow meets it, set as it's placed.
    var arrowColor by remember { mutableStateOf(Color.Transparent) }
    Box(
        Modifier
            .onceLoaded(display)
            .fillMaxSize()
            // Hidden with its element, it leaves the screen to the customer.
            .then(if (rect != null) Modifier.pointerInput(Unit) { detectTapGestures { display.close(outside = true) } } else Modifier)
    ) {
        val lit = rect
        if (spotlight != null && lit != null) {
            val pad = with(density) { spotlight.padding.dp.toPx() }
            val corner = with(density) { spotlight.borderRadius.dp.toPx() }
            Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
                drawRect(Color(spotlight.overlay))
                drawRoundRect(
                    color = Color.Black,
                    topLeft = Offset(lit.left - pad, lit.top - pad),
                    size = GeometrySize(lit.width() + pad * 2, lit.height() + pad * 2),
                    cornerRadius = CornerRadius(corner),
                    blendMode = BlendMode.Clear
                )
            }
        }
        if (lit == null) return@Box
        val screenHeight = LocalConfiguration.current.screenHeightDp.dp
        Layout(
            content = {
                AnimatedVisibility(
                    shown,
                    Modifier.layoutId("tooltip"),
                    enter = enterOf(if (display.message.animation.enter == "slide") "fade" else display.message.animation.enter, reducedMotion) { 0 },
                    exit = exitOf(if (display.message.animation.exit == "slide") "fade" else display.message.animation.exit, reducedMotion) { 0 }
                ) {
                    MessageFrame(
                        display,
                        Modifier
                            // 280 wide, or the screen's width less 16 on each side (the design's tooltip).
                            .widthIn(max = 280.dp)
                            .fillMaxWidth()
                            .holdWhileTouched(display)
                            .pointerInput(Unit) { detectTapGestures { } },
                        maxHeight = screenHeight * 0.4f,
                        closable = false
                    )
                }
                // A square turned on its corner, half of it showing as an arrow at the element, in
                // the tooltip's own colour.
                AnimatedVisibility(shown, Modifier.layoutId("arrow"), enter = fadeIn(tween(TRANSITION_MS)), exit = fadeOut(tween(TRANSITION_MS))) {
                    Box(Modifier.size(ARROW).graphicsLayer { rotationZ = 45f }.drawBehind { drawRect(arrowColor) })
                }
            }
        ) { measurables, constraints ->
            val gap = GAP.roundToPx()
            val edge = EDGE.roundToPx()
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            // The safe area's edges, in the overlay's pixels.
            val safeLeft = safe.calculateLeftPadding(LayoutDirection.Ltr).roundToPx()
            val safeTop = safe.calculateTopPadding().roundToPx()
            val safeRight = width - safe.calculateRightPadding(LayoutDirection.Ltr).roundToPx()
            val safeBottom = height - safe.calculateBottomPadding().roundToPx()
            val tooltip = (measurables.firstOrNull { it.layoutId == "tooltip" } ?: return@Layout layout(constraints.maxWidth, constraints.maxHeight) {}).measure(
                Constraints(
                    maxWidth = minOf(280.dp.roundToPx(), safeRight - safeLeft - edge * 2).coerceAtLeast(0),
                    maxHeight = (safeBottom - safeTop - edge * 2).coerceAtLeast(0)
                )
            )
            // In this order, so a tie goes to top, then bottom, start and end.
            val room = linkedMapOf(
                "top" to lit.top - safeTop,
                "bottom" to safeBottom - lit.bottom,
                "start" to if (left) lit.left - safeLeft else safeRight - lit.right,
                "end" to if (left) safeRight - lit.right else lit.left - safeLeft
            )
            val chosen = tooltipSide(side, room, tooltip.width, tooltip.height, gap + edge)
            val (x, y) = when (chosen) {
                "top" -> (lit.centerX() - tooltip.width / 2) to (lit.top - gap - tooltip.height)
                "bottom" -> (lit.centerX() - tooltip.width / 2) to (lit.bottom + gap)
                "start" -> (if (left) lit.left - gap - tooltip.width else lit.right + gap) to (lit.centerY() - tooltip.height / 2)
                else -> (if (left) lit.right + gap else lit.left - gap - tooltip.width) to (lit.centerY() - tooltip.height / 2)
            }
            val arrow = measurables.firstOrNull { it.layoutId == "arrow" }?.measure(Constraints())
            layout(width, height) {
                // Kept 12 inside the safe area.
                val placedX = x.coerceIn(safeLeft + edge, (safeRight - edge - tooltip.width).coerceAtLeast(safeLeft + edge))
                val placedY = y.coerceIn(safeTop + edge, (safeBottom - edge - tooltip.height).coerceAtLeast(safeTop + edge))
                if (arrow != null && tooltip.width > 0) {
                    // Its centre on the tooltip's edge facing the element, level with the element's
                    // middle, kept clear of the tooltip's corners.
                    val half = arrow.width / 2
                    // At most half the shorter side, as corners are drawn.
                    val corner = minOf((boxRadius(root) ?: display.message.theme.borderRadius).dp.roundToPx(), minOf(tooltip.width, tooltip.height) / 2)
                    val along = { from: Int, length: Int, target: Int -> arrowCenter(from, length, target, clearance = half + corner) }
                    val physical = when (chosen) {
                        "start" -> if (left) "left" else "right"
                        "end" -> if (left) "right" else "left"
                        else -> chosen
                    }
                    val (cx, cy) = when (physical) {
                        "top" -> along(placedX, tooltip.width, lit.centerX()) to placedY + tooltip.height
                        "bottom" -> along(placedX, tooltip.width, lit.centerX()) to placedY
                        "left" -> placedX + tooltip.width to along(placedY, tooltip.height, lit.centerY())
                        else -> placedX to along(placedY, tooltip.height, lit.centerY())
                    }
                    arrowColor = cardColorAt(root, palette, GeometrySize(tooltip.width.toFloat(), tooltip.height.toFloat()), Offset((cx - placedX).toFloat(), (cy - placedY).toFloat()))
                    arrow.place(cx - half, cy - half)
                }
                tooltip.place(placedX, placedY)
            }
        }
    }
}

/**
 * Where along a tooltip's side, [length] long from [from], its arrow's centre goes: level with
 * [target], but [clearance] from both ends, or in the middle of a side too short for that.
 */
internal fun arrowCenter(from: Int, length: Int, target: Int, clearance: Int): Int =
    if (length < clearance * 2) from + length / 2 else target.coerceIn(from + clearance, from + length - clearance)

/**
 * The side a tooltip goes on (correction 19): the one asked for if the tooltip and [space] (its gap
 * and edge margin) fit in its [room]; otherwise, as for auto, the side with most room, a tie going
 * to the first in [room]'s order: top, bottom, start, end.
 */
internal fun tooltipSide(preferred: String, room: Map<String, Int>, width: Int, height: Int, space: Int): String {
    val size = if (preferred == "top" || preferred == "bottom") height else width
    if (preferred in room && room.getValue(preferred) >= size + space) return preferred
    return room.maxByOrNull { it.value }?.key ?: "bottom"
}
