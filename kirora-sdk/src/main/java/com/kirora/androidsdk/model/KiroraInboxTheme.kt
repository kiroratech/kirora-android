package com.kirora.androidsdk.model

/**
 * How Kirora's inbox button and panel look, over the workspace's theme and inbox settings: what's
 * set here wins, and what's left out keeps them. It changes only the inbox, never in-app messages.
 * Give it as [KiroraOptions.inboxTheme], or later with `Kirora.setInboxTheme`. An invalid value is
 * left out, with a warning logged, and the rest still apply.
 *
 * It doesn't change the layout, the order of the parts or which parts show. For those, build your
 * own list with `getInboxMessages()` and the other inbox methods.
 */
public class KiroraInboxTheme @JvmOverloads constructor(
    /**
     * Any of the theme's colour names, such as `background`, `text`, `accent`, `buttonText`,
     * `mutedText`, `border` or `error`.
     */
    public val colors: Map<String, Color> = emptyMap(),
    /**
     * A font your app bundles, by its resource name in `res/font` (such as `"inter"` for
     * `res/font/inter.ttf` or `inter.xml`), or a font family the device has, such as
     * `"sans-serif-medium"`. With neither, the system font.
     */
    public val fontFamily: String? = null,
    /** In sp, 12 to 20: the size body text is drawn at before the user's text size. Other text scales with it. */
    public val baseFontSize: Int? = null,
    /** In dp, 0 to 64: the corners of images, and of the panel where it doesn't fill the screen. */
    public val borderRadius: Int? = null,
    /** The panel's shadow, where it doesn't fill the screen (on a tablet); [Shadow.LARGE] by default. */
    public val shadow: Shadow? = null,
    /** [Mode.LIGHT] or [Mode.DARK] for an app with its own dark-mode switch; as the device is set by default. */
    public val mode: Mode = Mode.SYSTEM
) {
    /** A hex colour (`#rgb`, `#rrggbb` or `#rrggbbaa`) for light mode and one for dark. */
    public class Color(public val light: String, public val dark: String) {
        /** The same colour in both modes. */
        public constructor(hex: String) : this(hex, hex)

        override fun equals(other: Any?): Boolean = other is Color && other.light == light && other.dark == dark
        override fun hashCode(): Int = 31 * light.hashCode() + dark.hashCode()
        override fun toString(): String = if (light == dark) "Color($light)" else "Color(light=$light, dark=$dark)"
    }

    public enum class Shadow { NONE, SMALL, LARGE }

    public enum class Mode {
        /** As the device is set. */
        SYSTEM,
        LIGHT,
        DARK
    }

    /** For Java: each setter returns the builder. */
    public class Builder {
        private val colors = LinkedHashMap<String, Color>()
        private var fontFamily: String? = null
        private var baseFontSize: Int? = null
        private var borderRadius: Int? = null
        private var shadow: Shadow? = null
        private var mode: Mode = Mode.SYSTEM

        /** The same colour in both modes. */
        public fun color(name: String, hex: String): Builder = apply { colors[name] = Color(hex) }
        public fun color(name: String, light: String, dark: String): Builder = apply { colors[name] = Color(light, dark) }
        public fun fontFamily(name: String?): Builder = apply { fontFamily = name }
        public fun baseFontSize(size: Int?): Builder = apply { baseFontSize = size }
        public fun borderRadius(radius: Int?): Builder = apply { borderRadius = radius }
        public fun shadow(shadow: Shadow?): Builder = apply { this.shadow = shadow }
        public fun mode(mode: Mode): Builder = apply { this.mode = mode }
        public fun build(): KiroraInboxTheme = KiroraInboxTheme(LinkedHashMap(colors), fontFamily, baseFontSize, borderRadius, shadow, mode)
    }

    override fun equals(other: Any?): Boolean = other is KiroraInboxTheme && other.colors == colors &&
        other.fontFamily == fontFamily && other.baseFontSize == baseFontSize && other.borderRadius == borderRadius &&
        other.shadow == shadow && other.mode == mode

    override fun hashCode(): Int = listOf(colors, fontFamily, baseFontSize, borderRadius, shadow, mode).hashCode()

    override fun toString(): String =
        "KiroraInboxTheme(colors=$colors, fontFamily=$fontFamily, baseFontSize=$baseFontSize, borderRadius=$borderRadius, shadow=$shadow, mode=$mode)"
}
