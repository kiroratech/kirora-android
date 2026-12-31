package com.kirora.androidsdk.inapp.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Android's ripple, in [color], for what's pressed, focused or hovered over. Compose has one only in
 * its Material libraries, which the SDK doesn't use; without one it covers what's pressed in grey.
 */
internal data class Ripple(private val color: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = RippleNode(interactionSource, color)
}

/** One press's circle: it grows from the finger to cover what's pressed, then fades once let go. */
private class RippleCircle(val center: Offset) {
    val growth = Animatable(0f)
    val opacity = Animatable(1f)
    var growing: Job? = null
}

private class RippleNode(private val interactions: InteractionSource, private val color: Color) : Modifier.Node(), DrawModifierNode {
    private val circles = mutableStateListOf<RippleCircle>()
    private var isHighlighted by mutableStateOf(false)

    override fun onAttach() {
        coroutineScope.launch {
            val pressed = HashMap<PressInteraction.Press, RippleCircle>()
            val highlights = HashSet<Interaction>()
            interactions.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> pressed[interaction] = grow(interaction.pressPosition)
                    is PressInteraction.Release -> pressed.remove(interaction.press)?.let(::fade)
                    is PressInteraction.Cancel -> pressed.remove(interaction.press)?.let(::fade)
                    is FocusInteraction.Focus, is HoverInteraction.Enter -> highlights += interaction
                    is FocusInteraction.Unfocus -> highlights -= interaction.focus
                    is HoverInteraction.Exit -> highlights -= interaction.enter
                }
                isHighlighted = highlights.isNotEmpty()
            }
        }
    }

    // The node can be used again, as in a list: nothing pressed before stays drawn.
    override fun onDetach() {
        circles.clear()
        isHighlighted = false
    }

    private fun grow(center: Offset) = RippleCircle(center).also { circle ->
        circles += circle
        circle.growing = coroutineScope.launch { circle.growth.animateTo(1f, tween(GROW_MS)) }
    }

    private fun fade(circle: RippleCircle) {
        coroutineScope.launch {
            // A quick tap still shows the whole ripple.
            circle.growing?.join()
            circle.opacity.animateTo(0f, tween(FADE_MS, easing = LinearEasing))
            circles -= circle
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (isHighlighted) drawRect(color, alpha = HIGHLIGHT_OPACITY)
        if (circles.isEmpty()) return
        val covering = Offset(size.width, size.height).getDistance() / 2
        clipRect {
            for (circle in circles) {
                val growth = circle.growth.value
                val from = if (circle.center.isSpecified) circle.center else center
                drawCircle(color, covering * (START_SIZE + (1 - START_SIZE) * growth), lerp(from, center, growth), PRESSED_OPACITY * circle.opacity.value)
            }
        }
    }
}

private const val GROW_MS = 225
private const val FADE_MS = 150
private const val START_SIZE = 0.3f
private const val PRESSED_OPACITY = 0.12f
private const val HIGHLIGHT_OPACITY = 0.1f
