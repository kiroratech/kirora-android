package com.kirora.androidsdk.inapp.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as GeometrySize
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle as ComposeTextStyle
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.kirora.androidsdk.inapp.Effects
import com.kirora.androidsdk.inapp.Gradient
import com.kirora.androidsdk.inapp.MessageReader
import com.kirora.androidsdk.inapp.Padding
import com.kirora.androidsdk.inapp.TextStyle
import com.kirora.androidsdk.inapp.Theme
import com.kirora.androidsdk.model.KiroraColorScheme
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** The active client's `colorScheme`, for messages and the inbox: what's on screen redraws when it changes. */
internal val activeColorScheme = mutableStateOf(KiroraColorScheme.SYSTEM)

/** Whether to draw dark: as [own] says, or without one, the client's `colorScheme`. */
@Composable
internal fun isDark(own: KiroraColorScheme? = null): Boolean = when (own ?: activeColorScheme.value) {
    KiroraColorScheme.SYSTEM -> isSystemInDarkTheme()
    KiroraColorScheme.LIGHT -> false
    KiroraColorScheme.DARK -> true
}

/** A message's theme in the host's colour mode (format 8.2). */
internal class Palette(val theme: Theme, val dark: Boolean) {
    /** A theme colour's name or `#RRGGBB` (format 8.1); null when it names none. */
    fun color(value: String?): Color? {
        value ?: return null
        if (value.startsWith("#")) return Color(MessageReader.argb(value))
        val pair = theme.colors[value] ?: return null
        return Color(if (dark) pair.dark else pair.light)
    }

    fun named(name: String): Color = color(name) ?: Color.Unspecified

    val background: Color get() = named("background")
    val text: Color get() = named("text")
    val accent: Color get() = named("accent")
    val buttonText: Color get() = named("buttonText")
    val error: Color get() = named("error")

    /** A chosen option's tint: the theme's `accentSoft`, or the accent at 12%. */
    val soft: Color get() = color("accentSoft") ?: accent.copy(alpha = 0.12f)

    /** The edge of a field or an option: the theme's `border`, or the text at 50%. */
    val edge: Color get() = color("border") ?: text.copy(alpha = 0.5f)

    /** Quieter words, such as a countdown's units: the theme's `mutedText`, or the text at 65%. */
    val muted: Color get() = color("mutedText") ?: text.copy(alpha = 0.65f)

    /** A size of the theme's text, scaled from 16 (format 8.3), in sp so it follows the text size setting. */
    fun scaled(size: Int): Int = (size * theme.baseFontSize / 16.0).roundToInt()

    /** The base size, for options, fields and buttons (format 8.4). */
    val baseSize: Int get() = theme.baseFontSize
}

internal val LocalPalette = compositionLocalOf<Palette> { error("No message theme") }

/**
 * The font named: one the app bundles in `res/font` (`"Inter"` finds `R.font.inter`), else a
 * family the device has, else the system font. The SDK never downloads fonts (format 8.3). Made
 * once for each name: a new family each time would make Compose lay the text out again.
 */
internal fun fontFamily(name: String?): FontFamily? {
    name ?: return null
    return fontFamilies.getOrPut(name) {
        val typeface = Typeface.create(name, Typeface.NORMAL)
        FoundFont(bundledFont(name) ?: if (typeface == Typeface.DEFAULT) null else deviceFont(name))
    }.family
}

/** The device's family in every weight and slant drawn: one typeface alone would leave bold words regular. */
private fun deviceFont(name: String): FontFamily {
    val family = DeviceFontFamilyName(name)
    return FontFamily(
        listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).flatMap { weight ->
            listOf(FontStyle.Normal, FontStyle.Italic).map { style -> Font(family, weight, style) }
        }
    )
}

/** The app, for its own fonts; set before anything draws. */
@Volatile
internal var fontContext: Context? = null

/** The app's font resource named like [name], lower-cased with `_` for spaces and dashes. */
@SuppressLint("DiscouragedApi")
private fun bundledFont(name: String): FontFamily? {
    val context = fontContext ?: return null
    val resource = name.trim().lowercase(Locale.ROOT).replace(NOT_RESOURCE, "_")
    if (resource.isEmpty() || !resource[0].isLetter()) return null
    val id = context.resources.getIdentifier(resource, "font", context.packageName)
    return if (id == 0) null else FontFamily(Font(id))
}

private val NOT_RESOURCE = Regex("[^a-z0-9_]")

/** A family found, or none: kept either way, so the system isn't asked again. */
private class FoundFont(val family: FontFamily?)

private val fontFamilies = ConcurrentHashMap<String, FoundFont>()

internal fun weight(name: String?): FontWeight? = when (name) {
    "regular" -> FontWeight.Normal
    "medium" -> FontWeight.Medium
    "semibold" -> FontWeight.SemiBold
    "bold" -> FontWeight.Bold
    else -> null
}

/** A text variant's size, weight and line height (format 8.3). */
internal class Variant(val size: Int, val weight: FontWeight, val lineHeight: Float, val heading: Boolean)

internal fun variant(name: String): Variant = when (name) {
    // The design's type scale: 24/31, 18/23, 16/22 and 14/20.
    "title" -> Variant(24, FontWeight.Bold, 31f / 24f, heading = true)
    "heading" -> Variant(18, FontWeight.SemiBold, 23f / 18f, heading = true)
    "caption" -> Variant(14, FontWeight.Normal, 20f / 14f, heading = false)
    else -> Variant(16, FontWeight.Normal, 22f / 16f, heading = false)
}

/**
 * Compose's text style for a component's [style] over a [base] size and weight, with each property
 * the component sets overriding them, and [defaultColor] when it sets no colour.
 */
@Composable
@ReadOnlyComposable
internal fun composeText(
    style: TextStyle,
    baseSize: Int,
    baseWeight: FontWeight,
    lineHeight: Float,
    defaultColor: Color,
    themeFont: String?
): ComposeTextStyle {
    val palette = LocalPalette.current
    val size = style.fontSize ?: palette.scaled(baseSize)
    return ComposeTextStyle(
        color = palette.color(style.textColor) ?: defaultColor,
        fontSize = size.sp,
        fontWeight = weight(style.fontWeight) ?: baseWeight,
        fontFamily = fontFamily(style.fontFamily ?: themeFont),
        lineHeight = (style.lineHeight ?: lineHeight).em,
        letterSpacing = (style.letterSpacing ?: 0).sp,
        textDecoration = when {
            style.underline -> TextDecoration.Underline
            style.lineThrough -> TextDecoration.LineThrough
            else -> null
        }
    )
}

internal fun TextStyle.transform(text: String): String = if (uppercase) text.uppercase() else text

/** Bold and italic for a span. */
internal fun spanWeight(bold: Boolean) = if (bold) FontWeight.Bold else null
internal fun spanStyle(italic: Boolean) = if (italic) FontStyle.Italic else null

/** Inner space, with start and end following the direction (format 7.5). */
internal fun Modifier.padding(padding: Padding): Modifier =
    padding(start = padding.start.dp, top = padding.top.dp, end = padding.end.dp, bottom = padding.bottom.dp)

internal fun shape(radius: Int): Shape = RoundedCornerShape(radius.dp)

internal fun shadowOf(name: String): Dp = when (name) {
    "small" -> 2.dp
    "medium" -> 6.dp
    "large" -> 12.dp
    else -> 0.dp
}

/**
 * A box's fill, border and depth (format 6.2): its shadow, opacity, background or gradient, a
 * border one unit wide (or as set, solid or dashed), and children clipped to its corners.
 */
internal fun Modifier.box(
    palette: Palette,
    radius: Int,
    background: String?,
    gradient: Gradient?,
    border: String?,
    effects: Effects?
): Modifier {
    val shape = shape(radius)
    var modifier = this
    if (effects != null) {
        val depth = shadowOf(effects.shadow)
        if (depth > 0.dp) modifier = modifier.shadow(depth, shape, clip = false)
        if (effects.opacity < 1f) modifier = modifier.alpha(effects.opacity)
    }
    palette.color(background)?.let { modifier = modifier.background(it, shape) }
    if (gradient != null) modifier = modifier.background(gradientBrush(gradient, palette), shape)
    val borderColor = palette.color(border)
    val width = effects?.borderWidth ?: if (borderColor != null) 1 else 0
    if (borderColor != null && width > 0) {
        modifier = if (effects?.dashed == true) modifier.dashedBorder(borderColor, width.dp, radius.dp) else modifier.border(width.dp, borderColor, shape)
    }
    return modifier.clip(shape)
}

private fun Modifier.dashedBorder(color: Color, width: Dp, radius: Dp): Modifier = drawWithContent {
    drawContent()
    val stroke = width.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(stroke / 2, stroke / 2),
        size = GeometrySize(size.width - stroke, size.height - stroke),
        cornerRadius = CornerRadius(radius.toPx()),
        style = Stroke(width = stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(stroke * 3, stroke * 2)))
    )
}

/** A linear gradient at CSS's angle: 0 towards the top, 90 towards the right, never mirrored. */
internal fun gradientBrush(gradient: Gradient, palette: Palette): Brush = object : ShaderBrush() {
    override fun createShader(size: GeometrySize): Shader {
        val (from, to) = gradientLine(gradient.angle, size)
        return LinearGradientShader(
            from = from,
            to = to,
            colors = gradient.stops.map { palette.color(it.first) ?: Color.Transparent },
            colorStops = gradient.stops.map { it.second / 100f }
        )
    }
}

/** Where CSS's gradient line starts and ends: long enough that the corners get the first and last colours. */
private fun gradientLine(angle: Int, size: GeometrySize): Pair<Offset, Offset> {
    val radians = Math.toRadians(angle.toDouble())
    val dx = sin(radians).toFloat()
    val dy = -cos(radians).toFloat()
    val half = (abs(size.width * dx) + abs(size.height * dy)) / 2
    val center = Offset(size.width / 2, size.height / 2)
    return center - Offset(dx * half, dy * half) to center + Offset(dx * half, dy * half)
}

/** The colour [gradient], drawn over [size], has at [point]. */
internal fun gradientColorAt(gradient: Gradient, palette: Palette, size: GeometrySize, point: Offset): Color {
    val (from, to) = gradientLine(gradient.angle, size)
    val line = to - from
    val fromStart = point - from
    // How far along the line the point is, from 0 to 100 as the stops are.
    val position = if (line == Offset.Zero) 0f else (fromStart.x * line.x + fromStart.y * line.y) / line.getDistanceSquared() * 100
    val nextIndex = gradient.stops.indexOfFirst { it.second >= position }
    val next = if (nextIndex < 0) gradient.stops.last() else gradient.stops[nextIndex]
    val previous = if (nextIndex > 0) gradient.stops[nextIndex - 1] else next
    val end = palette.color(next.first) ?: Color.Transparent
    if (next.second == previous.second) return end
    val start = palette.color(previous.first) ?: Color.Transparent
    // Channel by channel, as the gradient is drawn; Compose's own lerp mixes in another colour space.
    val fraction = (position - previous.second) / (next.second - previous.second)
    fun mix(a: Float, b: Float) = a + (b - a) * fraction
    return Color(mix(start.red, end.red), mix(start.green, end.green), mix(start.blue, end.blue), mix(start.alpha, end.alpha))
}

internal fun direction(rtl: Boolean) = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr

/** The middle of the capitals on a line with this [baseline]: what a control beside the words is centred on. */
internal fun Density.middleOfCapitals(baseline: Float, fontSize: TextUnit): Float = baseline - fontSize.toPx() * CAPITALS / 2

/** How tall a font's capitals are, for its size: close to this in most. */
private const val CAPITALS = 0.7f
