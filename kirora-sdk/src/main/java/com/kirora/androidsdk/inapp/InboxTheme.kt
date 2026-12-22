package com.kirora.androidsdk.inapp

import com.kirora.androidsdk.model.KiroraInboxTheme
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * The app's `inboxTheme`, checked: what it sets wins over the workspace's theme and inbox settings.
 * What isn't valid is left out, with a warning given to [warn], and the rest still apply.
 */
internal class CheckedInboxTheme(theme: KiroraInboxTheme, warn: (String) -> Unit) {
    val colors: Map<String, ColorPair>
    val fontFamily: String?
    val baseFontSize: Int?
    val borderRadius: Int?
    val shadow: KiroraInboxTheme.Shadow
    /** Null: as the device is set. */
    val dark: Boolean?

    init {
        fun drop(key: String) = warn("inboxTheme: $key isn't valid, so it's ignored")
        val checked = LinkedHashMap<String, ColorPair>()
        for ((name, color) in theme.colors) {
            val light = hex(color.light)
            val dark = hex(color.dark)
            if (NAME.matches(name) && light != null && dark != null) checked[name] = ColorPair(light, dark) else drop("colors.$name")
        }
        colors = checked
        fontFamily = theme.fontFamily?.trim()?.let { if (it.length in 1..100) it else null.also { drop("fontFamily") } }
        baseFontSize = theme.baseFontSize?.let { if (it in 12..20) it else null.also { drop("baseFontSize") } }
        borderRadius = theme.borderRadius?.let { if (it in 0..64) it else null.also { drop("borderRadius") } }
        shadow = theme.shadow ?: KiroraInboxTheme.Shadow.LARGE
        dark = when (theme.mode) {
            KiroraInboxTheme.Mode.SYSTEM -> null
            KiroraInboxTheme.Mode.LIGHT -> false
            KiroraInboxTheme.Mode.DARK -> true
        }
    }

    /** [theme] with these values over it. */
    fun over(theme: Theme): Theme = Theme(
        colors = theme.colors + colors,
        fontFamily = fontFamily ?: theme.fontFamily,
        baseFontSize = baseFontSize ?: theme.baseFontSize,
        borderRadius = borderRadius ?: theme.borderRadius
    )

    companion object {
        /** A theme colour's name: a lower-case letter, then up to 31 letters and digits (format 8.1). */
        private val NAME = Regex("^[a-z][A-Za-z0-9]{0,31}$")
        private val HEX = Regex("^#([0-9A-Fa-f]{3}|[0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})$")

        /** `#rgb`, `#rrggbb` or `#rrggbbaa` as ARGB, as the format checks a theme; null otherwise. */
        fun hex(value: String): Int? {
            if (!HEX.matches(value)) return null
            val digits = value.substring(1)
            val full = if (digits.length == 3) digits.map { "$it$it" }.joinToString("") else digits
            return MessageReader.argb("#$full")
        }

        /** WCAG's contrast ratio between two colours, 1 to 21, ignoring transparency. */
        fun contrast(a: Int, b: Int): Double {
            fun channel(value: Int): Double {
                val c = value / 255.0
                return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
            }
            fun luminance(argb: Int) =
                0.2126 * channel((argb shr 16) and 0xFF) + 0.7152 * channel((argb shr 8) and 0xFF) + 0.0722 * channel(argb and 0xFF)
            val (x, y) = luminance(a) to luminance(b)
            return (max(x, y) + 0.05) / (min(x, y) + 0.05)
        }

        /** A warning for each mode where [theme]'s text on its background is below 4.5:1: never refused. */
        fun faint(theme: Theme): List<String> {
            val text = theme.colors["text"] ?: return emptyList()
            val background = theme.colors["background"] ?: return emptyList()
            return listOf("light" to contrast(text.light, background.light), "dark" to contrast(text.dark, background.dark))
                .filter { (_, ratio) -> ratio < 4.5 }
                .map { (mode, ratio) -> "inboxTheme: text on the background is ${"%.1f".format(java.util.Locale.ROOT, ratio)}:1 in $mode mode, below 4.5:1" }
        }
    }
}
