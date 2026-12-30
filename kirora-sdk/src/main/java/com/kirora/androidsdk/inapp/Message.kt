package com.kirora.androidsdk.inapp

import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

/*
 * An on-screen delivery as the Message Format Specification (format 1.0) defines it, with the
 * defaults filled in, as the web SDK's `delivery.ts` reads it. [MessageReader] builds it on
 * receipt (format 14.2), so nothing is drawn from a delivery that isn't whole (format 13.3).
 */

/** A theme colour's light and dark value (format 8.1), as ARGB. */
internal class ColorPair(val light: Int, val dark: Int)

internal class Theme(
    val colors: Map<String, ColorPair>,
    val fontFamily: String?,
    /** Body text, 14 to 18; other sizes scale with it (format 8.3). */
    val baseFontSize: Int,
    val borderRadius: Int
)

/** A size (format 2.3, 7.2). */
internal sealed class Size {
    object Fit : Size()
    object Fill : Size()
    class Units(val value: Int) : Size()
}

/** Inner space: top, end, bottom, start (format 6.2). */
internal class Padding(val top: Int, val end: Int, val bottom: Int, val start: Int) {
    companion object {
        val NONE = Padding(0, 0, 0, 0)
    }
}

/** A box's edge and depth (format 6.2). */
internal class Effects(
    val borderWidth: Int?,
    val dashed: Boolean,
    /** none, small, medium or large. */
    val shadow: String,
    val opacity: Float
)

/** A linear gradient drawn over the background colour (correction 16). */
internal class Gradient(val angle: Int, val stops: List<Pair<String, Int>>)

/** How a component's words look (format 6.4, 6.7, 6.8); each the theme's or variant's when null. */
internal class TextStyle(
    val textColor: String?,
    val fontFamily: String?,
    val fontSize: Int?,
    /** regular, medium, semibold (600, format 6.22) or bold. */
    val fontWeight: String?,
    val lineHeight: Float?,
    val letterSpacing: Int?,
    val uppercase: Boolean,
    val underline: Boolean,
    /** Struck through (format 6.20). */
    val lineThrough: Boolean = false
)

/** Format 9, with the actions Kirora added (correction 16). */
internal sealed class Action {
    /** [answers]: query parameters the link gets, each a name and the question whose answer it carries (correction 25). */
    class OpenUrl(val url: String, val answers: List<Pair<String, String>> = emptyList()) : Action()
    class GoToStep(val stepId: String, val branches: List<Pair<Condition, String>>) : Action()
    object Submit : Action()
    class Track(val name: String, val properties: JsonObject?) : Action()
    object Dismiss : Action()
    class RequestPushPermission(val marketingConsent: Boolean) : Action()
    object Back : Action()
    /** Saved by Kirora from its own copy when it receives the click (format 9.9). */
    object SetAttribute : Action()
    object RequestReview : Action()
    class CopyText(val text: String) : Action()
    class Snooze(val durationMs: Long) : Action()
    /** Kirora reads which message from its own copy (correction 16). */
    object ShowMessage : Action()
    object Complete : Action()
    /** [valueQuestionId]: the question whose answer is the value; without one, [value] is (correction 25). */
    class PerformAction(val action: String, val value: String?, val valueQuestionId: String? = null) : Action()
}

/** Format 10.3. */
internal sealed class Condition {
    /** [value] is a String, Double or Boolean; null for `exists`. */
    class Single(val questionId: String, val operator: String, val value: Any?) : Condition()
    class All(val conditions: List<Condition>) : Condition()
    class AnyOf(val conditions: List<Condition>) : Condition()
}

internal class Span(
    val text: String,
    val bold: Boolean,
    val italic: Boolean,
    val textColor: String?,
    val actions: List<Action>?
)

/** An option of a choicePicker; [value] is a String or a Long. */
internal class Option(
    val value: Any,
    val label: String,
    val other: OtherText?,
    /** Words at the option's end in the list style, such as "$96 / year" (format 6.19). */
    val detail: String? = null
)

/** The words an "Other" option asks for, answered under their own question (correction 16). */
internal class OtherText(val questionId: String, val placeholder: String?, val maxLength: Int)

internal sealed class Component {
    abstract val id: String?

    class Container(
        override val id: String?,
        /** A row (true) or a column. */
        val isRow: Boolean,
        val children: List<Component>,
        val gap: Int,
        /** start, center, end or stretch. */
        val align: String,
        /** start, center, end or spaceBetween. */
        val justify: String,
        val padding: Padding,
        val width: Size,
        val height: Size,
        val backgroundColor: String?,
        val gradient: Gradient?,
        val borderColor: String?,
        val borderRadius: Int,
        val effects: Effects,
        val actions: List<Action>?,
        val label: String?,
        /** A row whose children keep their widths and scroll sideways (format 6.16). */
        val scrollable: Boolean = false,
        /** Its `width` says `fill`, rather than being left out. */
        val asksToFill: Boolean = false
    ) : Component()

    /** A bar filled to [value] out of [max] (format 6.17); a value above [max] draws full. */
    class Progress(
        override val id: String?,
        val value: Double,
        val max: Double,
        /** Its name for screen readers. */
        val label: String,
        /** The fill: the theme's accent when null. */
        val color: String?,
        /** The unfilled part: the theme's border when null. */
        val trackColor: String?,
        /** The fill once [value] reaches [max]: [color] when null. */
        val fullColor: String?,
        val height: Int
    ) : Component()

    /** Panels behind a switch of 2 to 4 labels, one showing at a time, the first at the start (format 6.18). */
    class Tabs(override val id: String?, val tabs: List<Tab>) : Component()

    class Tab(val label: String, val children: List<Component>)

    class Stack(
        override val id: String?,
        val children: List<Component>,
        val align: String,
        val padding: Padding,
        val backgroundColor: String?,
        val gradient: Gradient?,
        val borderColor: String?,
        val borderRadius: Int,
        val effects: Effects
    ) : Component()

    class Text(
        override val id: String?,
        val text: String?,
        val spans: List<Span>?,
        /** title, heading, body or caption. */
        val variant: String,
        val style: TextStyle,
        val align: String,
        val maxLines: Int?
    ) : Component()

    class Image(
        override val id: String?,
        val src: String,
        val darkSrc: String?,
        val width: Int,
        val height: Int,
        val displayWidth: Size,
        val displayHeight: Int?,
        val contain: Boolean,
        val align: String?,
        val borderColor: String?,
        val borderRadius: Int,
        val effects: Effects,
        val alt: String?,
        val actions: List<Action>?,
        /** Every visible pixel drawn in this colour, keeping its transparency (format 6.21). */
        val tintColor: String? = null
    ) : Component()

    class Divider(
        override val id: String?,
        val color: String?,
        val thickness: Int,
        val width: Size,
        val align: String?
    ) : Component()

    class Bullets(override val id: String?, val numbered: Boolean, val items: List<String>, val style: TextStyle) : Component()

    class Spacer(override val id: String?, val height: Int) : Component()

    class Countdown(
        override val id: String?,
        /** Epoch ms, Kirora's clock. */
        val endsAt: Long,
        /** Of days, hours, minutes and seconds, largest first. */
        val units: List<String>,
        val labels: Map<String, String>,
        val dismissAtZero: Boolean,
        val align: String,
        val style: TextStyle
    ) : Component()

    class Button(
        override val id: String?,
        val text: String,
        val actions: List<Action>,
        /** primary, secondary or link. */
        val variant: String,
        val borderRadius: Int?,
        val width: Size,
        val backgroundColor: String?,
        val borderColor: String?,
        val padding: Padding?,
        val style: TextStyle,
        val effects: Effects
    ) : Component()

    /** What every question has (format 6.8, 6.9, 6.12). */
    sealed class Question : Component() {
        abstract val questionId: String
        /** What its entry is kept under: its own, even where pickers in different tabs ask one question (correction 25). */
        open val key: String get() = questionId
        abstract val label: String
        abstract val showLabel: Boolean
        abstract val required: Boolean
        abstract val requiredMessage: String?
        abstract val style: TextStyle
    }

    class ChoicePicker(
        override val id: String?,
        override val questionId: String,
        override val key: String,
        override val label: String,
        override val showLabel: Boolean,
        override val required: Boolean,
        override val requiredMessage: String?,
        override val style: TextStyle,
        val options: List<Option>,
        /** list, chips, stars, scale, dropdown or emoji. */
        val displayStyle: String,
        val placeholder: String?,
        val multiple: Boolean,
        val shuffle: Boolean,
        val minSelections: Int,
        val maxSelections: Int,
        val invalidMessage: String?,
        val minLabel: String?,
        val maxLabel: String?,
        val submitOnChoose: Boolean
    ) : Question()

    class TextField(
        override val id: String?,
        override val questionId: String,
        override val label: String,
        override val showLabel: Boolean,
        override val required: Boolean,
        override val requiredMessage: String?,
        override val style: TextStyle,
        /** text, email, phone or number. */
        val inputType: String,
        val placeholder: String?,
        val lines: Int,
        val maxLength: Int,
        val minLength: Int?,
        val minValue: Double?,
        val maxValue: Double?,
        val decimalPlaces: Int,
        val invalidMessage: String?,
        val autocomplete: String?,
        /** A phone number's countries: ISO 3166-1 alpha-2 and calling code, in Kirora's order. */
        val countries: List<Pair<String, String>>?,
        val defaultCountry: String?
    ) : Question() {
        /** What a phone field with [countries] keeps beside its answer: the number as typed, and the country chosen. */
        val typedKey: String get() = "$questionId\u0000typed"
        val countryKey: String get() = "$questionId\u0000country"
    }

    class Checkbox(
        override val id: String?,
        override val questionId: String,
        override val label: String,
        override val showLabel: Boolean,
        override val required: Boolean,
        override val requiredMessage: String?,
        override val style: TextStyle,
        /** The words drawn with links, in place of [label]. */
        val spans: List<Span>?
    ) : Question()

    class Html(override val id: String, val html: String, val title: String, val height: Int?) : Component()

    class Video(
        override val id: String,
        /** An MP4 file's address, or null for a service's own player. */
        val fileUrl: String?,
        /** youtube or vimeo, with [videoId]. */
        val service: String?,
        val videoId: String?,
        /** The part of an unlisted Vimeo video's address that lets it play. */
        val videoHash: String?,
        val poster: String,
        val label: String,
        val width: Int,
        val height: Int,
        val displayWidth: Size,
        val borderRadius: Int,
        val autoplay: Boolean,
        val loop: Boolean
    ) : Component()

    /** The components inside, in order. */
    val childComponents: List<Component>
        get() = when (this) {
            is Container -> children
            is Stack -> children
            is Tabs -> tabs.flatMap { it.children }
            else -> emptyList()
        }
}

internal class StepTarget(val elementId: String, val position: String?)

internal class Step(
    val id: String,
    val root: Component,
    /** Where `submit` goes: the following step when null, the end after the last. */
    val next: String?,
    /** A tour's step, beside its own element (correction 17). */
    val target: StepTarget?,
    /** The screens it shows on (correction 17). */
    val screens: List<PageRule>?,
    /** Closes by itself this long after it shows, in place of the display's own time (correction 25). */
    val autoDismissMs: Long?
)

/** A page rule (format 4.4); [regex] when its `match` is `regex`. */
internal class PageRule(val platform: String, private val value: String, regex: Regex?) {
    private val pattern = regex?.let(::ScreenPattern)

    /** Null when its pattern is too slow to tell: [later] is called once it's worth asking again. */
    fun matches(screen: String, later: () -> Unit = {}): Boolean? = if (pattern != null) pattern.matches(screen, later) else wildcard(screen)

    /** The whole name, upper and lower case apart; an asterisk is any text, including none. */
    private fun wildcard(screen: String): Boolean {
        val parts = value.split('*')
        if (parts.size == 1) return screen == value
        val end = screen.length - parts.last().length
        var at = parts.first().length
        if (at > end || !screen.startsWith(parts.first()) || !screen.endsWith(parts.last())) return false
        for (part in parts.subList(1, parts.size - 1)) {
            val found = screen.indexOf(part, at)
            if (found < 0 || found + part.length > end) return false
            at = found + part.length
        }
        return true
    }
}

internal class PageRules(val include: List<PageRule>?, val exclude: List<PageRule>?)

/** A rule about one property of the trigger's event (format 4.5); [value] is String, Double or Boolean. */
internal class PropertyRule(val property: String, val operator: String, val value: Any)

internal class Trigger(val event: String, val where: List<PropertyRule>)

internal class Display(
    val mode: String,
    /** A modal's top, center or bottom; a banner's top or bottom; a tooltip's auto, top, bottom, start or end. */
    val position: String,
    val placementId: String?,
    val dismissible: Boolean,
    val elementId: String?,
    /** A tooltip's spotlight: its padding, corner radius and cover (correction 17). */
    val spotlight: Spotlight?,
    val dismissOnOutsideTap: Boolean,
    val maxWidth: Int,
    /** The cover behind a modal, ARGB. */
    val overlay: Int,
    val autoDismissMs: Long?,
    val delayMs: Long?
)

internal class Spotlight(val padding: Int, val borderRadius: Int, val overlay: Int)

internal class Animation(val enter: String, val exit: String, val step: String)

/** What a delivery draws and how. */
internal class Message(
    val language: String,
    val rtl: Boolean,
    val display: Display,
    val trigger: Trigger?,
    val pushPrimer: Boolean,
    val animation: Animation,
    val theme: Theme,
    /** none, dots or text. */
    val progress: String,
    val steps: List<Step>,
    val pageRules: PageRules?
) {
    fun step(id: String): Step? = steps.firstOrNull { it.id == id }

    /** The questions in [component] and inside it, in order. */
    companion object {
        /**
         * The questions in [component] and inside it, in order: with [shown], only those on each
         * tabs component's panel showing, the ones asked (format 6.18).
         */
        fun questionsIn(component: Component, shown: ((Component.Tabs) -> Int)? = null): List<Component.Question> =
            componentsIn(component, shown) { it as? Component.Question }

        /**
         * What [pick] finds in [component] and inside it, in order, not looking inside what it
         * finds: with [shown], only on each tabs component's panel showing.
         */
        fun <T> componentsIn(component: Component, shown: ((Component.Tabs) -> Int)?, pick: (Component) -> T?): List<T> {
            pick(component)?.let { return listOf(it) }
            val children = if (component is Component.Tabs && shown != null) {
                component.tabs.getOrNull(shown(component))?.children.orEmpty()
            } else {
                component.childComponents
            }
            return children.flatMap { componentsIn(it, shown, pick) }
        }
    }
}

/** What the app allows a delivery to use. */
internal class Allowed(
    /** The `allowCustomHtml` option. */
    val html: Boolean,
    /** Push is set up, so a message may ask for its permission (format 9.7). */
    val push: Boolean
) {
    companion object {
        val NONE = Allowed(html = false, push = false)
    }
}

/** A JSON scalar as a condition, a rule or an answer compares it: String, Double or Boolean. */
internal fun scalarOf(primitive: JsonPrimitive): Any = when {
    primitive.isBoolean -> primitive.asBoolean
    primitive.isNumber -> primitive.asDouble
    else -> primitive.asString
}
