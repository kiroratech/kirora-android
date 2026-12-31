package com.kirora.androidsdk.inapp

import android.net.Uri
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.kirora.androidsdk.utils.stringField
import java.math.BigDecimal

/**
 * Reads an on-screen delivery into a [Message] (format 14.2, 13.3), as the web SDK's
 * `checkDelivery` does: every required property present and within its limits, each
 * enumerated value with a default read as that default when unknown, and each component type or
 * action this SDK can't use replaced by its fallback, or the delivery rejected as unsupported.
 */
internal class MessageReader private constructor(private val allowed: Allowed) {

    /** Thrown inside the reader: the delivery is invalid, or uses [feature]. */
    class Rejected(val feature: String? = null) : Exception(feature, null, false, false)

    /** A component's type, or an action's, this SDK can't use: its fallback is drawn instead. */
    private class Unknown(val feature: String) : Exception(feature, null, false, false)

    private var components = 0
    private var images = 0
    private var videos = 0
    /** Steps that actions go to: each must be one of the delivery's (format 19.3). */
    private val stepTargets = ArrayList<String>()
    private val questions = HashMap<String, MutableList<QuestionPlace>>()
    /** Questions whose answer an action passes on. */
    private val passedOn = ArrayList<String>()
    /** The tabs around the component being read, outermost first: each block's number, and the tab's. */
    private var tabsAround = emptyList<Pair<Int, Int>>()
    private var tabBlocks = 0

    /** One place a question is asked: by a choicePicker with [options], or null for anything typed or ticked. */
    private class QuestionPlace(val options: List<Option>?, val multiple: Boolean, val tabs: List<Pair<Int, Int>>)

    companion object {
        /** The inbox's look: the workspace's default theme from `connected` (template 5.3); null if it can't be read. */
        fun theme(json: JsonElement?): Theme? {
            val theme = json as? JsonObject ?: return null
            return try {
                MessageReader(Allowed.NONE).theme(theme)
            } catch (_: Exception) {
                null
            }
        }

        /** Format 18. */
        private const val MAX_COMPONENTS = 100
        private const val MAX_DEPTH = 8
        private const val MAX_IMAGES = 10
        private const val MAX_VIDEOS = 2
        private const val MAX_STEPS = 10

        private val COLOR = Regex("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$")
        /** A host name, or `*.` and a domain for its subdomains (format 4.4). */
        private val DOMAIN = Regex("^(\\*\\.)?([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)*[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")
        private val NAME = Regex("^[a-z][A-Za-z0-9]{0,31}$")
        private val MOTIONS = listOf("none", "fade", "slide", "scale")
        private val TOOLTIP_POSITIONS = listOf("auto", "top", "bottom", "start", "end")
        private val CORNERS = setOf("topStart", "topEnd", "bottomStart", "bottomEnd")

        /** The autofill this SDK knows, and the kind of answer each suits (WCAG 1.3.5). */
        private val AUTOCOMPLETE = mapOf("email" to "email", "tel" to "phone", "given-name" to "text", "family-name" to "text")

        /** Reads [json]. Throws [Rejected]. */
        fun read(json: JsonObject, allowed: Allowed): Message = MessageReader(allowed).message(json)

        /**
         * An action a custom HTML document asked for with `kirora.perform` (format 17.4), if it's one
         * a document may ask for and valid in [message]; null otherwise.
         */
        fun htmlAction(raw: JsonElement?, message: Message): Action? = try {
            val reader = MessageReader(Allowed.NONE)
            val action = reader.actions(JsonArray().apply { add(raw) })!!.single()
            val ids = message.steps.map { it.id }
            val allowedType = action is Action.OpenUrl || action is Action.Back || action is Action.GoToStep ||
                action is Action.Track || action is Action.Dismiss
            if (allowedType && reader.stepTargets.all { it in ids }) action else null
        } catch (_: Exception) {
            null
        }

        /** A colour as `#RRGGBB` or `#RRGGBBAA`, as ARGB. */
        fun argb(hex: String): Int {
            val rgb = hex.substring(1, 7).toLong(16).toInt()
            val alpha = if (hex.length == 9) hex.substring(7, 9).toInt(16) else 0xFF
            return (alpha shl 24) or rgb
        }
    }

    private fun invalid(): Nothing = throw Rejected()
    private fun unsupported(feature: String): Nothing = throw Rejected(feature)

    // ---- JSON reading --------------------------------------------------------------------------

    private fun jsonObject(value: JsonElement?): JsonObject = value as? JsonObject ?: invalid()

    private fun string(value: JsonElement?, max: Int = Int.MAX_VALUE, min: Int = 0): String {
        val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.asString ?: invalid()
        return if (text.length in min..max) text else invalid()
    }

    private fun optionalString(value: JsonElement?, max: Int = Int.MAX_VALUE): String? =
        if (value == null || value.isJsonNull) null else string(value, max)

    private fun integer(value: JsonElement?, min: Long, max: Long = MAX_SAFE_INTEGER): Long {
        val primitive = (value as? JsonPrimitive)?.takeIf { it.isNumber } ?: invalid()
        val whole = try {
            BigDecimal(primitive.asString).longValueExact()
        } catch (_: Exception) {
            invalid()
        }
        return if (whole in min..max) whole else invalid()
    }

    private fun int(value: JsonElement?, min: Int, max: Int): Int = integer(value, min.toLong(), max.toLong()).toInt()

    private fun optionalInt(value: JsonElement?, min: Int, max: Int): Int? =
        if (value == null || value.isJsonNull) null else int(value, min, max)

    private fun number(value: JsonElement?, min: Double, max: Double): Double {
        val primitive = (value as? JsonPrimitive)?.takeIf { it.isNumber } ?: invalid()
        val number = primitive.asDouble
        return if (number in min..max) number else invalid()
    }

    private fun optionalNumber(value: JsonElement?, min: Double, max: Double): Double? =
        if (value == null || value.isJsonNull) null else number(value, min, max)

    private fun flag(value: JsonElement?): Boolean =
        (value as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean == true

    private fun id(value: JsonElement?): String = string(value).takeIf { DeliveryCheck.ID.matches(it) } ?: invalid()

    private fun array(value: JsonElement?, min: Int, max: Int): JsonArray {
        val list = value as? JsonArray ?: invalid()
        return if (list.size() in min..max) list else invalid()
    }

    /** An enumerated value with a default: an unknown one is the default (format 13.3). */
    private fun choice(value: JsonElement?, values: List<String>, fallback: String): String {
        if (value == null || value.isJsonNull) return fallback
        val text = string(value)
        return if (text in values) text else fallback
    }

    private fun optionalChoice(value: JsonElement?, values: List<String>, fallback: String): String? =
        if (value == null || value.isJsonNull) null else choice(value, values, fallback)

    private fun colorName(value: JsonElement?): String? {
        if (value == null || value.isJsonNull) return null
        return string(value).takeIf { NAME.matches(it) } ?: invalid()
    }

    /** A theme colour's name, or an exact `#RRGGBB` (format 8.1). */
    private fun colorValue(value: JsonElement?): String? {
        val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.asString
        if (text != null && COLOR.matches(text)) return text
        return colorName(value)
    }

    private fun size(value: JsonElement?): Size? {
        if (value == null || value.isJsonNull) return null
        val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.asString
        return when (text) {
            "fit" -> Size.Fit
            "fill" -> Size.Fill
            null -> Size.Units(int(value, 1, 1000))
            else -> invalid()
        }
    }

    private fun https(value: JsonElement?): String {
        val url = string(value, 2048)
        return if (url.startsWith("https://", ignoreCase = true)) url else invalid()
    }

    /** A duration object (`{ value, unit }`) in ms, within [min] and [max]. */
    private fun duration(value: JsonElement?, min: Long, max: Long): Long {
        val json = jsonObject(value)
        val unit = when (string(json.get("unit"))) {
            "seconds" -> 1_000L
            "minutes" -> 60_000L
            "hours" -> 3_600_000L
            "days" -> 86_400_000L
            else -> invalid()
        }
        val total = integer(json.get("value"), 0, 1_000_000_000L) * unit
        return if (total in min..max) total else invalid()
    }

    private fun autoDismiss(json: JsonObject): Long? =
        json.get("autoDismiss")?.takeUnless { it.isJsonNull }?.let { duration(it, 3_000, 600_000) }

    private fun padding(value: JsonElement?): Padding? {
        if (value == null || value.isJsonNull) return null
        if (value is JsonArray) {
            val sides = array(value, 4, 4).map { int(it, 0, 64) }
            return Padding(sides[0], sides[1], sides[2], sides[3])
        }
        val all = int(value, 0, 64)
        return Padding(all, all, all, all)
    }

    private fun textStyle(json: JsonObject, maxFontSize: Int): TextStyle {
        val decoration = optionalChoice(json.get("textDecoration"), listOf("none", "underline", "lineThrough"), "none")
        return TextStyle(
            textColor = colorValue(json.get("textColor")),
            fontFamily = optionalString(json.get("fontFamily"), 100),
            fontSize = optionalInt(json.get("fontSize"), 12, maxFontSize),
            fontWeight = optionalChoice(json.get("fontWeight"), listOf("regular", "medium", "semibold", "bold"), "regular"),
            lineHeight = optionalNumber(json.get("lineHeight"), 1.0, 3.0)?.toFloat(),
            letterSpacing = optionalInt(json.get("letterSpacing"), -2, 20),
            uppercase = optionalChoice(json.get("textTransform"), listOf("none", "uppercase"), "none") == "uppercase",
            underline = decoration == "underline",
            lineThrough = decoration == "lineThrough"
        )
    }

    private fun effects(json: JsonObject) = Effects(
        borderWidth = optionalInt(json.get("borderWidth"), 0, 8),
        dashed = optionalChoice(json.get("borderStyle"), listOf("solid", "dashed"), "solid") == "dashed",
        shadow = choice(json.get("shadow"), listOf("none", "small", "medium", "large"), "none"),
        opacity = (optionalNumber(json.get("opacity"), 0.0, 1.0) ?: 1.0).toFloat()
    )

    private fun gradient(value: JsonElement?): Gradient? {
        if (value == null || value.isJsonNull) return null
        val json = jsonObject(value)
        // A later format's: only the look, so the background colour is drawn alone.
        if (string(json.get("type")) != "linear") return null
        // A stop placed before the previous one counts as at the same place, as in CSS.
        var previousPosition = 0
        return Gradient(
            angle = int(json.get("angle"), 0, 359),
            stops = array(json.get("stops"), 2, 5).map {
                val stop = jsonObject(it)
                (colorValue(stop.get("color")) ?: invalid()) to int(stop.get("at"), 0, 100).coerceAtLeast(previousPosition).also { position -> previousPosition = position }
            }
        )
    }

    /** A modal's or spotlight's cover from its colour and opacity, black at 0.5 when absent. */
    private fun overlay(color: JsonElement?, opacity: JsonElement?): Int {
        val hex = if (color == null || color.isJsonNull) "#000000" else string(color).takeIf { COLOR.matches(it) } ?: invalid()
        val alpha = if (opacity == null || opacity.isJsonNull) 0.5 else number(opacity, 0.0, 1.0)
        return ((Math.round(alpha * 255).toInt() and 0xFF) shl 24) or (argb(hex) and 0xFFFFFF)
    }

    // ---- The delivery --------------------------------------------------------------------------

    private fun message(json: JsonObject): Message {
        val display = jsonObject(json.get("display"))
        val mode = string(display.get("mode"))
        when (mode) {
            "modal", "fullscreen", "banner", "inline", "tooltip" -> Unit
            else -> unsupported(mode)
        }
        // Web only: a touch screen has no scroll position Kirora times by, nor a pointer leaving.
        if (display.get("scrollPercent")?.isJsonNull == false) unsupported("scrollPercent")
        if (flag(display.get("exitIntent"))) unsupported("exitIntent")
        val delayMs = display.get("delay")?.takeUnless { it.isJsonNull }?.let { duration(it, 0, 3_600_000L) }
        val trigger = json.get("trigger")?.takeUnless { it.isJsonNull }?.let { trigger(it) }
        val position = when (mode) {
            "banner" -> {
                val value = string(display.get("position"))
                // Corner banners are for wide web screens (format 5.3); on Android they are refused.
                if (value in CORNERS) unsupported("cornerBanner")
                // Required, so no default to use for one of a later format's (13.3).
                if (value !in listOf("top", "bottom")) unsupported(value)
                value
            }
            "tooltip" -> choice(display.get("position"), TOOLTIP_POSITIONS, "auto")
            else -> choice(display.get("position"), listOf("top", "center", "bottom"), "center")
        }
        val steps = array(json.get("steps"), 1, MAX_STEPS).map { step(jsonObject(it), mode) }
        val ids = steps.map { it.id }
        if (ids.toSet().size != ids.size || stepTargets.any { it !in ids } || steps.any { s -> s.next != null && s.next !in ids }) {
            invalid()
        }
        // What the customer types, or several choices, never reach a link or the app's own action (correction 25).
        if (passedOn.any { id -> questions[id].orEmpty().any { it.options == null || it.multiple } }) invalid()
        val animation = json.get("animation")?.takeUnless { it.isJsonNull }?.let { jsonObject(it) } ?: JsonObject()
        val enter = choice(animation.get("enter"), MOTIONS, "fade")
        return Message(
            language = string(json.get("language"), 35, 2),
            rtl = choice(json.get("direction"), listOf("ltr", "rtl"), "ltr") == "rtl",
            display = Display(
                mode = mode,
                position = position,
                placementId = if (mode == "inline") id(display.get("placementId")) else null,
                dismissible = mode == "inline" && flag(display.get("dismissible")),
                elementId = if (mode == "tooltip") id(display.get("elementId")) else null,
                spotlight = if (mode == "tooltip") display.get("spotlight")?.takeUnless { it.isJsonNull }?.let { spotlight(jsonObject(it)) } else null,
                dismissOnOutsideTap = mode == "modal" && flag(display.get("dismissOnOutsideTap")),
                maxWidth = if (mode == "modal") optionalInt(display.get("maxWidth"), 280, 960) ?: 400 else 400,
                overlay = if (mode == "modal") overlay(display.get("overlayColor"), display.get("overlayOpacity")) else 0x80000000.toInt(),
                autoDismissMs = if (mode == "modal" || mode == "banner") autoDismiss(display) else null,
                delayMs = delayMs
            ),
            trigger = trigger,
            pushPrimer = flag(json.get("pushPrimer")),
            animation = Animation(
                enter = enter,
                exit = choice(animation.get("exit"), MOTIONS, enter),
                step = choice(animation.get("step"), listOf("none", "fade", "slide"), "none")
            ),
            theme = theme(jsonObject(json.get("theme"))),
            progress = choice(json.get("progress"), listOf("none", "dots", "text"), "none"),
            steps = steps,
            pageRules = json.get("pageRules")?.takeUnless { it.isJsonNull }?.let { pageRules(jsonObject(it)) }
        )
    }

    private fun spotlight(json: JsonObject) = Spotlight(
        padding = optionalInt(json.get("padding"), 0, 24) ?: 8,
        borderRadius = optionalInt(json.get("borderRadius"), 0, 24) ?: 8,
        overlay = overlay(json.get("overlayColor"), json.get("overlayOpacity"))
    )

    private fun step(json: JsonObject, mode: String): Step {
        val root = resolve(json.get("root"), 1)
        // An answer on choosing stands for the step's submit: never beside another question.
        val questionsAsked = Message.questionsIn(root)
        if (questionsAsked.distinctBy { it.questionId }.size > 1 && questionsAsked.any { it is Component.ChoicePicker && it.submitOnChoose }) invalid()
        // Only these close by themselves, and never while they ask something (correction 25).
        val autoDismissMs = if (mode == "modal" || mode == "banner") autoDismiss(json) else null
        if (autoDismissMs != null && questionsAsked.isNotEmpty()) invalid()
        val next = json.get("next")?.takeUnless { it.isJsonNull }?.let { id(it) }
        val target = json.get("target")?.takeUnless { it.isJsonNull }?.let { jsonObject(it) }
        val pages = json.get("pageRules")?.takeUnless { it.isJsonNull }?.let { jsonObject(it) }
        // Only a tooltip points at an element; and a step's pages only include.
        if ((target != null && mode != "tooltip") || pages?.has("exclude") == true) invalid()
        return Step(
            id = id(json.get("id")),
            root = root,
            next = next,
            target = target?.let {
                StepTarget(id(it.get("elementId")), optionalChoice(it.get("position"), TOOLTIP_POSITIONS, "auto"))
            },
            screens = pages?.let { rules(it.get("include")) ?: invalid() }?.also { if (it.isEmpty()) invalid() },
            autoDismissMs = autoDismissMs
        )
    }

    private fun theme(json: JsonObject): Theme {
        val colors = LinkedHashMap<String, ColorPair>()
        for ((name, value) in jsonObject(json.get("colors")).entrySet()) {
            val pair = jsonObject(value)
            val light = string(pair.get("light"))
            val dark = string(pair.get("dark"))
            if (!NAME.matches(name) || !COLOR.matches(light) || !COLOR.matches(dark)) invalid()
            colors[name] = ColorPair(argb(light), argb(dark))
        }
        if (listOf("background", "text", "accent", "buttonText").any { it !in colors }) invalid()
        colors.getOrPut("error") { ColorPair(argb("#B42318"), argb("#FDA29B")) }
        return Theme(
            colors = colors,
            fontFamily = optionalString(json.get("fontFamily"), 100),
            baseFontSize = optionalInt(json.get("baseFontSize"), 14, 18) ?: 16,
            borderRadius = optionalInt(json.get("borderRadius"), 0, 64) ?: 8
        )
    }

    private fun pageRules(json: JsonObject): PageRules {
        // Domains are for the web, so Android only checks that each is a host name.
        json.get("domains")?.takeUnless { it.isJsonNull }?.let { list ->
            array(list, 1, 20).forEach { if (!DOMAIN.matches(string(it, 253))) invalid() }
        }
        return PageRules(include = rules(json.get("include")), exclude = rules(json.get("exclude")))
    }

    private fun rules(value: JsonElement?): List<PageRule>? {
        if (value == null || value.isJsonNull) return null
        return array(value, 0, 20).map {
            val rule = jsonObject(it)
            val platform = string(rule.get("platform"))
            // Never matched here, so whatever it holds is ignored.
            if (platform != "android" && platform != "any") return@map PageRule(platform, "", null)
            val pattern = string(rule.get("value"), 500, 1)
            val match = rule.get("match")?.takeUnless { it.isJsonNull }?.let { string(it) } ?: "wildcard"
            // A later format's: where the message shows can't be decided, so not read as the default.
            if (match !in listOf("wildcard", "regex")) unsupported(match)
            val isRegex = match == "regex"
            // The server only sends patterns that compile, so one that doesn't means a broken delivery (correction 16).
            PageRule(platform, pattern, if (isRegex) runCatching { Regex(pattern) }.getOrNull() ?: invalid() else null)
        }
    }

    private fun trigger(value: JsonElement): Trigger {
        val json = jsonObject(value)
        val where = json.get("where")?.takeUnless { it.isJsonNull }?.let { list ->
            array(list, 1, 5).map {
                val rule = jsonObject(it)
                val operator = string(rule.get("operator"))
                // A later format's: when the message shows can't be decided.
                if (operator !in listOf("equals", "lte", "gte")) unsupported(operator)
                val compared = rule.get("value") as? JsonPrimitive ?: invalid()
                if (operator != "equals" && !compared.isNumber) invalid()
                PropertyRule(string(rule.get("property"), 100, 1), operator, scalarOf(compared))
            }
        } ?: emptyList()
        return Trigger(string(json.get("event"), 100, 1), where)
    }

    // ---- Components ----------------------------------------------------------------------------

    /** A component, with each type this SDK can't draw replaced by its fallback (format 13.3). */
    private fun resolve(value: JsonElement?, depth: Int): Component {
        val json = jsonObject(value)
        return try {
            component(json, depth)
        } catch (unknown: Unknown) {
            val fallback = json.get("fallback")
            if (fallback == null || fallback.isJsonNull) unsupported(unknown.feature)
            resolve(fallback, depth)
        }
    }

    private fun component(json: JsonObject, depth: Int): Component {
        if (depth > MAX_DEPTH || ++components > MAX_COMPONENTS) invalid()
        val type = string(json.get("type"))
        val componentId = json.get("id")?.takeUnless { it.isJsonNull }?.let { id(it) }
        fun children(min: Int, max: Int) = array(json.get("children"), min, max).map { resolve(it, depth + 1) }
        // Actions need an id on their component (format 6.1).
        fun withActions(value: JsonElement? = json.get("actions")): List<Action>? {
            val list = actions(value)
            if (list != null && componentId == null) invalid()
            return list
        }
        fun spans(): List<Span>? = json.get("spans")?.takeUnless { it.isJsonNull }?.let { list ->
            array(list, 1, 20).map {
                val span = jsonObject(it)
                Span(
                    text = string(span.get("text"), 1000, 1),
                    bold = flag(span.get("bold")),
                    italic = flag(span.get("italic")),
                    textColor = colorValue(span.get("textColor")),
                    actions = withActions(span.get("actions"))
                )
            }
        }
        val radius = optionalInt(json.get("borderRadius"), 0, 999)
        return when (type) {
            "row", "column" -> {
                val actions = withActions()
                Component.Container(
                    id = componentId,
                    isRow = type == "row",
                    children = children(0, 30),
                    gap = optionalInt(json.get("gap"), 0, 64) ?: 0,
                    align = choice(json.get("align"), listOf("start", "center", "end", "stretch"), "stretch"),
                    justify = choice(json.get("justify"), listOf("start", "center", "end", "spaceBetween"), "start"),
                    padding = padding(json.get("padding")) ?: Padding.NONE,
                    width = size(json.get("width")) ?: Size.Fill,
                    height = size(json.get("height")) ?: Size.Fit,
                    backgroundColor = colorValue(json.get("backgroundColor")),
                    gradient = gradient(json.get("backgroundGradient")),
                    borderColor = colorValue(json.get("borderColor")),
                    borderRadius = radius ?: 0,
                    effects = effects(json),
                    actions = actions,
                    // Required with actions.
                    label = if (actions != null) string(json.get("label"), 200, 1) else optionalString(json.get("label"), 200),
                    // Only a row scrolls.
                    scrollable = if (type == "row") flag(json.get("scrollable")) else if (json.has("scrollable")) invalid() else false,
                    asksToFill = json.get("width")?.takeIf { it.isJsonPrimitive }?.asString == "fill"
                )
            }
            "progress" -> Component.Progress(
                id = componentId,
                value = number(json.get("value"), 0.0, Double.MAX_VALUE),
                max = number(json.get("max"), 0.0, Double.MAX_VALUE).takeIf { it > 0 } ?: invalid(),
                label = string(json.get("label"), 200, 1),
                color = colorValue(json.get("color")),
                trackColor = colorValue(json.get("trackColor")),
                fullColor = colorValue(json.get("fullColor")),
                height = optionalInt(json.get("height"), 4, 24) ?: 8
            )
            "tabs" -> {
                val around = tabsAround
                val block = tabBlocks++
                Component.Tabs(
                    id = componentId,
                    tabs = array(json.get("tabs"), 2, 4).mapIndexed { index, it ->
                        val tab = jsonObject(it)
                        tabsAround = around + (block to index)
                        Component.Tab(
                            label = string(tab.get("label"), 40, 1),
                            children = array(tab.get("children"), 1, 30).map { child -> resolve(child, depth + 1) }
                        )
                    }
                ).also { tabsAround = around }
            }
            "stack" -> Component.Stack(
                id = componentId,
                children = children(1, 5),
                align = choice(
                    json.get("align"),
                    listOf("topStart", "top", "topEnd", "start", "center", "end", "bottomStart", "bottom", "bottomEnd"),
                    "topStart"
                ),
                padding = padding(json.get("padding")) ?: Padding.NONE,
                backgroundColor = colorValue(json.get("backgroundColor")),
                gradient = gradient(json.get("backgroundGradient")),
                borderColor = colorValue(json.get("borderColor")),
                borderRadius = radius ?: 0,
                effects = effects(json)
            )
            "text" -> {
                val spans = spans()
                val text = optionalString(json.get("text"), 2000)
                // Exactly one of text and spans.
                if ((text == null) == (spans == null)) invalid()
                Component.Text(
                    id = componentId,
                    text = text,
                    spans = spans,
                    variant = choice(json.get("variant"), listOf("title", "heading", "body", "caption"), "body"),
                    style = textStyle(json, 72),
                    align = choice(json.get("align"), listOf("start", "center", "end"), "start"),
                    maxLines = optionalInt(json.get("maxLines"), 1, 20)
                )
            }
            "image" -> {
                if (++images > MAX_IMAGES) invalid()
                val alt = optionalString(json.get("alt"), 250)
                val decorative = flag(json.get("decorative"))
                // Exactly one of alt and decorative, and a decorative image has no actions.
                if ((alt == null) != decorative) invalid()
                val actions = withActions()
                if (decorative && actions != null) invalid()
                Component.Image(
                    id = componentId,
                    src = https(json.get("src")),
                    darkSrc = json.get("darkSrc")?.takeUnless { it.isJsonNull }?.let { https(it) },
                    width = int(json.get("width"), 1, 4096),
                    height = int(json.get("height"), 1, 4096),
                    displayWidth = size(json.get("displayWidth")) ?: Size.Fill,
                    displayHeight = optionalInt(json.get("displayHeight"), 1, 1000),
                    contain = choice(json.get("fit"), listOf("cover", "contain"), "cover") == "contain",
                    align = optionalChoice(json.get("align"), listOf("start", "center", "end"), "start"),
                    borderColor = colorValue(json.get("borderColor")),
                    borderRadius = radius ?: 0,
                    effects = effects(json),
                    alt = alt,
                    actions = actions,
                    tintColor = colorValue(json.get("tintColor"))
                )
            }
            "divider" -> Component.Divider(
                id = componentId,
                color = colorValue(json.get("color")),
                thickness = optionalInt(json.get("thickness"), 1, 8) ?: 1,
                width = size(json.get("width")) ?: Size.Fill,
                align = optionalChoice(json.get("align"), listOf("start", "center", "end"), "start")
            )
            "list" -> Component.Bullets(
                id = componentId,
                numbered = choice(json.get("style"), listOf("bulleted", "numbered"), "bulleted") == "numbered",
                items = array(json.get("items"), 1, 50).map { string(it, 500, 1) },
                style = textStyle(json, 72)
            )
            "spacer" -> Component.Spacer(componentId, int(json.get("height"), 1, 200))
            "countdown" -> {
                val endsAt = IsoTime.parse(string(json.get("endsAt"), 40, 1)) ?: invalid()
                val labels = jsonObject(json.get("labels"))
                val all = listOf("days", "hours", "minutes", "seconds")
                val units = json.get("units")?.takeUnless { it.isJsonNull }?.let { list ->
                    array(list, 1, 4).map { choice(it, all, "seconds") }
                } ?: all
                Component.Countdown(
                    id = componentId,
                    endsAt = endsAt,
                    // Largest first, each once, whatever order they came in.
                    units = all.filter { it in units },
                    labels = all.associateWith { string(labels.get(it), 30, 1) },
                    dismissAtZero = when (val atZero = optionalString(json.get("atZero"), 100) ?: "hide") {
                        "hide" -> false
                        "dismiss" -> true
                        // A later format's: what happens then can't be decided.
                        else -> throw Unknown(atZero)
                    },
                    align = choice(json.get("align"), listOf("start", "center", "end"), "start"),
                    style = textStyle(json, 72)
                )
            }
            "video" -> {
                if (++videos > MAX_VIDEOS) invalid()
                val src = https(json.get("src"))
                val (service, videoId, videoHash) = videoSource(src)
                val autoplay = flag(json.get("autoplay"))
                val loop = flag(json.get("loop"))
                if (componentId == null || (service != null && (autoplay || loop))) invalid()
                Component.Video(
                    id = componentId,
                    fileUrl = if (service == null) src else null,
                    service = service,
                    videoId = videoId,
                    videoHash = videoHash,
                    poster = https(json.get("poster")),
                    label = string(json.get("label"), 250, 1),
                    width = int(json.get("width"), 1, 4096),
                    height = int(json.get("height"), 1, 4096),
                    displayWidth = size(json.get("displayWidth")) ?: Size.Fill,
                    borderRadius = radius ?: 0,
                    autoplay = autoplay,
                    loop = loop
                )
            }
            "button" -> Component.Button(
                id = componentId,
                text = string(json.get("text"), 60, 1),
                actions = withActions() ?: invalid(),
                variant = choice(json.get("variant"), listOf("primary", "secondary", "link"), "primary"),
                borderRadius = radius,
                width = size(json.get("width")) ?: Size.Fit,
                backgroundColor = colorValue(json.get("backgroundColor")),
                borderColor = colorValue(json.get("borderColor")),
                padding = padding(json.get("padding")),
                style = textStyle(json, 32),
                effects = effects(json)
            )
            "choicePicker" -> choicePicker(json, componentId)
            "textField" -> textField(json, componentId)
            "checkbox" -> {
                val spans = spans()
                // Links only, such as to a privacy policy: a tap there never ticks the box.
                if (spans?.any { span -> span.actions?.any { it !is Action.OpenUrl } == true } == true) invalid()
                val fields = questionFields(json).also { notePlace(it.questionId) }
                Component.Checkbox(componentId, fields.questionId, fields.label, fields.showLabel, fields.required, fields.requiredMessage, fields.style, spans)
            }
            "html" -> {
                // Only where the app allows custom HTML; elsewhere the message isn't shown at all.
                if (!allowed.html) unsupported("html")
                Component.Html(
                    id = componentId ?: invalid(),
                    html = string(json.get("html"), 60_000, 1),
                    title = string(json.get("title"), 200, 1),
                    height = optionalInt(json.get("height"), 1, 2_000)
                )
            }
            else -> throw Unknown(type)
        }
    }

    private class QuestionFields(
        val questionId: String,
        val label: String,
        val showLabel: Boolean,
        val required: Boolean,
        val requiredMessage: String?,
        val style: TextStyle
    )

    /**
     * Notes a place [questionId] is asked, and answers how many there were before: none, except for
     * choices in different tabs of one block, whose options all differ (correction 25).
     */
    private fun notePlace(questionId: String, options: List<Option>? = null, multiple: Boolean = false): Int {
        val places = questions.getOrPut(questionId) { ArrayList(1) }
        val shares = options != null && places.all { place ->
            place.options != null && inSiblingTabs(place.tabs, tabsAround) &&
                place.options.none { earlier -> options.any { it.value == earlier.value } }
        }
        if (places.isNotEmpty() && !shares) invalid()
        places.add(QuestionPlace(options, multiple, tabsAround))
        return places.size - 1
    }

    /** Whether two places first part ways at the tabs of one block. */
    private fun inSiblingTabs(first: List<Pair<Int, Int>>, second: List<Pair<Int, Int>>): Boolean =
        first.zip(second).firstOrNull { (a, b) -> a != b }?.let { (a, b) -> a.first == b.first } == true

    /** What every question has (format 6.8, 6.9, 6.12). */
    private fun questionFields(json: JsonObject): QuestionFields {
        return QuestionFields(
            questionId = id(json.get("questionId")),
            label = string(json.get("label"), 300, 1),
            showLabel = flag(json.get("showLabel")),
            required = flag(json.get("required")),
            requiredMessage = optionalString(json.get("requiredMessage"), 200),
            style = textStyle(json, 32)
        )
    }

    private fun choicePicker(json: JsonObject, componentId: String?): Component.ChoicePicker {
        val displayStyle = choice(json.get("displayStyle"), listOf("list", "chips", "stars", "scale", "dropdown", "emoji"), "list")
        // Options in a fixed order: never shuffled, and no "Other".
        val ordered = displayStyle in setOf("stars", "scale", "emoji")
        val options = array(json.get("options"), 2, if (displayStyle == "dropdown") 250 else 20).map {
            val option = jsonObject(it)
            val raw = option.get("value") as? JsonPrimitive ?: invalid()
            val value: Any = when {
                raw.isString -> string(raw, 100, 1)
                raw.isNumber -> integer(raw, -MAX_SAFE_INTEGER, MAX_SAFE_INTEGER)
                else -> invalid()
            }
            val other = option.get("text")?.takeUnless { o -> o.isJsonNull }?.let { o -> jsonObject(o) }
            Option(
                value = value,
                label = string(option.get("label"), 100, 1),
                detail = option.get("detail")?.takeUnless { d -> d.isJsonNull }?.let { d -> string(d, 60, 1) },
                other = other?.let { o ->
                    OtherText(
                        questionId = id(o.get("questionId")),
                        placeholder = optionalString(o.get("placeholder"), 100),
                        maxLength = optionalInt(o.get("maxLength"), 1, 1000) ?: 1000
                    )
                }
            )
        }
        val fields = questionFields(json)
        // At most one "Other", never among faces, stars or numbers, its words' id unused by any question.
        val others = options.mapNotNull { it.other?.questionId }
        if (others.size > 1 || (others.isNotEmpty() && ordered)) invalid()
        val values = options.map { it.value }
        val multiple = flag(json.get("multiple"))
        val before = notePlace(fields.questionId, options, multiple)
        others.forEach { notePlace(it) }
        val minSelections = optionalInt(json.get("minSelections"), 1, 20)
        val maxSelections = optionalInt(json.get("maxSelections"), 1, 20)
        val limits = minSelections != null || maxSelections != null
        val atMost = maxSelections ?: options.size
        val numbersAscending = values.all { it is Long } &&
            values.zipWithNext().all { (a, b) -> (a as Long) < (b as Long) }
        if (values.toSet().size != values.size ||
            (multiple && displayStyle != "list" && displayStyle != "chips") ||
            // Faces from unhappy to happy: 3 or 5 of them.
            (displayStyle == "emoji" && options.size != 3 && options.size != 5) ||
            (limits && !multiple) ||
            (minSelections ?: 1) > atMost ||
            atMost > options.size ||
            ((displayStyle == "stars" || displayStyle == "scale") && !numbersAscending)
        ) invalid()
        return Component.ChoicePicker(
            id = componentId,
            questionId = fields.questionId,
            key = if (before == 0) fields.questionId else "${fields.questionId}\u0000$before",
            label = fields.label,
            showLabel = fields.showLabel,
            required = fields.required,
            requiredMessage = fields.requiredMessage,
            style = fields.style,
            options = options,
            displayStyle = displayStyle,
            placeholder = optionalString(json.get("placeholder"), 100),
            multiple = multiple,
            shuffle = flag(json.get("shuffleOptions")) && !ordered,
            minSelections = minSelections ?: 1,
            maxSelections = atMost,
            invalidMessage = optionalString(json.get("invalidMessage"), 200),
            minLabel = if (displayStyle == "scale") optionalString(json.get("minLabel"), 40) else null,
            maxLabel = if (displayStyle == "scale") optionalString(json.get("maxLabel"), 40) else null,
            submitOnChoose = flag(json.get("submitOnChoose")) && !multiple
        )
    }

    private fun textField(json: JsonObject, componentId: String?): Component.TextField {
        val inputType = choice(json.get("inputType"), listOf("text", "email", "phone", "number"), "text")
        val isText = inputType == "text"
        val isNumber = inputType == "number"
        fun limit(value: JsonElement?): Double? {
            if (value == null || value.isJsonNull) return null
            return (value as? JsonPrimitive)?.takeIf { it.isNumber }?.asDouble ?: invalid()
        }
        val minValue = limit(json.get("minValue"))
        val maxValue = limit(json.get("maxValue"))
        val lines = optionalInt(json.get("lines"), 1, 6) ?: 1
        // Only for a phone number, with the countries Kirora lists.
        val countries = if (flag(json.get("countryPicker"))) {
            array(json.get("countries"), 1, 300).map {
                val pair = it as? JsonArray ?: invalid()
                if (pair.size() != 2) invalid()
                val country = string(pair[0])
                val code = string(pair[1])
                if (!Regex("^[A-Z]{2}$").matches(country) || !Regex("^\\d{1,4}$").matches(code)) invalid()
                country to code
            }
        } else null
        val defaultCountry = json.get("defaultCountry")?.takeUnless { it.isJsonNull }?.let { string(it, 2, 2) }
        if ((countries != null && inputType != "phone") ||
            (defaultCountry != null && countries?.any { it.first == defaultCountry } != true)
        ) invalid()
        // One this SDK doesn't know is left out; a known one suits the answer.
        val autocomplete = json.stringField("autocomplete")?.takeIf { it in AUTOCOMPLETE }
        if (autocomplete != null && AUTOCOMPLETE[autocomplete] != inputType) invalid()
        if ((!isText && (lines > 1 || json.has("maxLength"))) ||
            (!isNumber && (minValue != null || maxValue != null || json.has("decimalPlaces"))) ||
            (minValue ?: Double.NEGATIVE_INFINITY) > (maxValue ?: Double.POSITIVE_INFINITY)
        ) invalid()
        val fields = questionFields(json).also { notePlace(it.questionId) }
        return Component.TextField(
            id = componentId,
            questionId = fields.questionId,
            label = fields.label,
            showLabel = fields.showLabel,
            required = fields.required,
            requiredMessage = fields.requiredMessage,
            style = fields.style,
            inputType = inputType,
            placeholder = optionalString(json.get("placeholder"), 100),
            lines = lines,
            maxLength = optionalInt(json.get("maxLength"), 1, 1000) ?: 500,
            minLength = if (isText) optionalInt(json.get("minLength"), 1, 1000) else null,
            minValue = minValue,
            maxValue = maxValue,
            decimalPlaces = optionalInt(json.get("decimalPlaces"), 0, 4) ?: 0,
            invalidMessage = optionalString(json.get("invalidMessage"), 200),
            autocomplete = autocomplete,
            countries = countries,
            defaultCountry = defaultCountry
        )
    }

    /**
     * Where a video plays: a YouTube or Vimeo address in that service's player, any other as an MP4
     * file (format 6.11). Answers the service, its video's id and an unlisted Vimeo video's hash,
     * or nulls for a file.
     */
    private fun videoSource(url: String): Triple<String?, String?, String?> {
        val uri = Uri.parse(url)
        val host = (uri.host ?: invalid()).lowercase().removePrefix("www.").removePrefix("m.")
        val path = uri.path ?: ""
        val youtube = when (host) {
            "youtu.be" -> path.removePrefix("/")
            "youtube.com", "youtube-nocookie.com" ->
                uri.getQueryParameter("v") ?: Regex("^/(?:embed|shorts)/([^/]+)").find(path)?.groupValues?.get(1)
            else -> null
        }
        if (youtube != null) {
            return if (Regex("^[\\w-]{1,64}$").matches(youtube)) Triple("youtube", youtube, null) else invalid()
        }
        if (host == "vimeo.com" || host == "player.vimeo.com") {
            // vimeo.com/ID/HASH, or the player's ?h=HASH.
            val (videoId, inPath) = Regex("/(\\d{1,20})(?:/([0-9a-zA-Z]{6,64}))?(?:/|$)").find(path)?.destructured ?: invalid()
            val hash = uri.getQueryParameter("h")?.takeIf { Regex("[0-9a-zA-Z]{1,64}").matches(it) } ?: inPath.ifEmpty { null }
            return Triple("vimeo", videoId, hash)
        }
        return Triple(null, null, null)
    }

    // ---- Actions and conditions ----------------------------------------------------------------

    /** A component's actions. One this SDK doesn't know makes the component unknown (format 13.3). */
    private fun actions(value: JsonElement?): List<Action>? {
        if (value == null || value.isJsonNull) return null
        return array(value, 1, 5).map { item ->
            val action = jsonObject(item)
            when (val type = string(action.get("type"))) {
                "openUrl" -> Action.OpenUrl(
                    url = string(action.get("url"), 2048, 1),
                    answers = action.get("answerParameters")?.takeUnless { it.isJsonNull }?.let { list ->
                        array(list, 1, 5).map {
                            val parameter = jsonObject(it)
                            string(parameter.get("name"), 100, 1) to passedOn(parameter.get("questionId"))
                        }
                    } ?: emptyList()
                )
                "dismiss" -> Action.Dismiss
                "track" -> Action.Track(
                    name = string(action.get("name"), 100, 1),
                    properties = action.get("properties")?.takeUnless { it.isJsonNull }?.let { jsonObject(it) }
                )
                "goToStep" -> {
                    val stepId = id(action.get("stepId"))
                    val branches = action.get("branches")?.takeUnless { it.isJsonNull }?.let { list ->
                        array(list, 0, 5).map {
                            val branch = jsonObject(it)
                            condition(branch.get("when")) to id(branch.get("stepId"))
                        }
                    } ?: emptyList()
                    stepTargets.add(stepId)
                    branches.forEach { stepTargets.add(it.second) }
                    Action.GoToStep(stepId, branches)
                }
                "back" -> Action.Back
                "submit" -> Action.Submit
                "requestReview" -> Action.RequestReview
                "complete" -> Action.Complete
                // Without push set up, an action this SDK doesn't recognise (format 9.7).
                "requestPushPermission" -> if (allowed.push) {
                    Action.RequestPushPermission(flag(action.get("marketingConsent")))
                } else throw Unknown(type)
                "setAttribute" -> {
                    if (action.get("value") !is JsonPrimitive) invalid()
                    string(action.get("name"), 100, 1)
                    Action.SetAttribute
                }
                "copyText" -> Action.CopyText(string(action.get("text"), 200, 1))
                "snooze" -> Action.Snooze(duration(action.get("for"), 3_600_000L, 30 * 86_400_000L))
                "showMessage" -> {
                    // Kirora reads which message from its own copy: the SDK names nothing.
                    string(action.get("templateId"), 36, 36)
                    Action.ShowMessage
                }
                "performAction" -> Action.PerformAction(
                    action = string(action.get("action"), 100, 1),
                    value = optionalString(action.get("value"), 1000),
                    valueQuestionId = action.get("valueQuestionId")?.takeUnless { it.isJsonNull }?.let { passedOn(it) }
                )
                else -> throw Unknown(type)
            }
        }
    }

    private fun passedOn(value: JsonElement?): String = id(value).also { passedOn.add(it) }

    /** A condition (format 10.3): one comparison, or a group of 2 to 5 of them. */
    private fun condition(value: JsonElement?, inGroup: Boolean = false): Condition {
        val json = jsonObject(value)
        for (key in listOf("all", "any")) {
            val list = json.get(key) ?: continue
            if (inGroup || json.size() != 1) invalid()
            val parts = array(list, 2, 5).map { condition(it, inGroup = true) }
            return if (key == "all") Condition.All(parts) else Condition.AnyOf(parts)
        }
        // A kind of group from a later minor version: a list under a name of its own.
        if (!json.has("operator") && !json.has("questionId")) {
            json.entrySet().singleOrNull()?.takeIf { it.value is JsonArray }?.let { throw Unknown(it.key) }
        }
        val operator = string(json.get("operator"))
        // An operator from a later minor version (format 13.3).
        if (operator !in listOf("exists", "equals", "lte", "gte", "contains")) throw Unknown(operator)
        val compared = json.get("value")
        val scalar = when {
            operator == "exists" -> if (compared == null || compared.isJsonNull) null else invalid()
            compared is JsonPrimitive -> scalarOf(compared)
            else -> invalid()
        }
        return Condition.Single(id(json.get("questionId")), operator, scalar)
    }
}

private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L
