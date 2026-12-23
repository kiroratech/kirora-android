package com.kirora.androidsdk.inapp

import android.net.Uri
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonPrimitive
import java.text.DecimalFormatSymbols
import java.util.Locale

/*
 * What a customer entered in a question, and the answer it gives (format 6.8, 6.9, 6.12, 10.1,
 * 10.2), as the web SDK's `questions.ts` decides it.
 */

/** What an entry comes to: an answer, nothing, or an entry that isn't valid. */
internal sealed class Outcome {
    /** [value] is a String, a Long (an option's), a Double (a number), a Boolean, or a List of option values. */
    class Answered(val value: Any) : Outcome()
    object Empty : Outcome()
    object Invalid : Outcome()
}

internal object Questions {
    /**
     * The outcome of [entry] in [question]: a List of option values for a choicePicker, a String
     * for a textField, a Boolean for a checkbox. Numbers are read as [language] writes them.
     */
    fun outcome(question: Component.Question, entry: Any?, language: String): Outcome = when (question) {
        // A box on the path is always answered, ticked or not (format 10.1).
        is Component.Checkbox -> Outcome.Answered(entry == true)
        is Component.ChoicePicker -> {
            val selected = (entry as? List<*>)?.filterNotNull() ?: emptyList()
            when {
                selected.isEmpty() -> Outcome.Empty
                !question.multiple -> Outcome.Answered(selected.first())
                selected.size < question.minSelections -> Outcome.Invalid
                // In option order, whatever the order they were chosen in.
                else -> Outcome.Answered(question.options.map { it.value }.filter { it in selected })
            }
        }
        is Component.TextField -> textOutcome(question, (entry as? String)?.trim().orEmpty(), language)
    }

    private fun textOutcome(question: Component.TextField, text: String, language: String): Outcome {
        if (text.isEmpty()) return Outcome.Empty
        return when (question.inputType) {
            // Counted as people see characters, so an emoji is one.
            "text" -> if (text.codePointCount(0, text.length) < (question.minLength ?: 0)) Outcome.Invalid else Outcome.Answered(text)
            "email" -> {
                // Up to 254 characters, no white space, one @, and a domain of two or more parts.
                val parts = text.split('@')
                val domain = parts.getOrNull(1)?.split('.') ?: emptyList()
                if (text.length <= 254 && !text.any { it.isWhitespace() } && parts.size == 2 && parts[0].isNotEmpty() &&
                    domain.size >= 2 && domain.all { it.isNotEmpty() }
                ) Outcome.Answered(text) else Outcome.Invalid
            }
            "phone" -> {
                val digits = dialled(latinDigits(text))
                if (Regex("^\\+?[0-9]{7,15}$").matches(digits)) Outcome.Answered(digits) else Outcome.Invalid
            }
            else -> {
                val number = parseNumber(text, language) ?: return Outcome.Invalid
                val decimals = number.substringAfter('.', "").length
                val value = number.toDouble()
                // Too long to be a number (hundreds of digits): JSON can't hold an infinite one.
                if (decimals <= question.decimalPlaces && value.isFinite() &&
                    value >= (question.minValue ?: Double.NEGATIVE_INFINITY) &&
                    value <= (question.maxValue ?: Double.POSITIVE_INFINITY)
                ) Outcome.Answered(value) else Outcome.Invalid
            }
        }
    }

    /** [text] with digits of any script, such as Arabic or Hindi ones, as 0 to 9. */
    private fun latinDigits(text: String): String = buildString(text.length) {
        text.forEach { char -> append(Character.digit(char, 10).let { if (it < 0) char else '0' + it }) }
    }

    /**
     * [text] as a plain decimal number such as `-1234.5` (format 6.9), or null when it isn't one.
     * It's read in [language], never the device's, so every SDK sends the same answer: 25,000 is
     * 25000 in English. A lone comma or dot that can't be grouping is the decimal separator
     * whatever the language, as in 3,5, since the keyboard may offer only that one.
     */
    fun parseNumber(text: String, language: String): String? {
        val symbols = DecimalFormatSymbols.getInstance(Locale.forLanguageTag(language))
        // A narrow or ordinary space for a space-like separator, as people type either.
        fun plain(char: Char) = if (char.isWhitespace() || char == '\u00A0' || char == '\u202F') ' ' else char
        val group = Regex.escape(plain(symbols.groupingSeparator).toString())
        val decimal = Regex.escape(plain(symbols.decimalSeparator).toString())
        val typed = latinDigits(text).map(::plain).joinToString("").replace(Regex("^\u2212"), "-")
        val sign = if (typed.startsWith("-")) "-" else ""
        val number = typed.removePrefix("-")
        val whole = "[0-9]+|[0-9]{1,3}(?:$group[0-9]{2,3})*$group[0-9]{3}"
        val (integer, fraction) = Regex("($whole)(?:$decimal([0-9]+))?").matchEntire(number)?.destructured
            ?: Regex("([0-9]+)[.,]([0-9]+)").matchEntire(number)?.destructured
            ?: return null
        return sign + integer.filter { it in '0'..'9' } + if (fraction.isEmpty()) "" else ".$fraction"
    }

    /**
     * A phone number as typed, with the country chosen beside it: the country's code goes before it,
     * without what's dialled only at home (sdk-interface.md, "Reading a typed phone number"). With a
     * + or 00 of its own it's already whole; without a country, it's as typed, and Kirora reads it
     * in the workspace's country.
     */
    fun phoneNumber(typed: String, country: Pair<String, String>?): String {
        val number = latinDigits(typed.trim())
        if (country == null) return number
        val digits = dialled(number)
        if (digits.isEmpty() || digits.startsWith("+")) return digits
        if (digits.startsWith("00")) return "+${digits.drop(2)}"
        val (letters, code) = country
        return "+$code${withoutHomePrefix(letters, code, digits)}"
    }

    private fun withoutHomePrefix(country: String, code: String, digits: String): String = when (country) {
        // The 0 is part of the number.
        "IT", "SM", "VA", "BJ", "CG", "CI", "GA" -> digits
        "HU" -> digits.removePrefix("06")
        // The number itself may start with an 8 too, so only where there are more digits than it has.
        "RU", "KZ" -> if (digits.length == 11) digits.removePrefix("8") else digits
        "TM" -> if (digits.length == 9) digits.removePrefix("8") else digits
        "BY" -> if (digits.length == 11) digits.removePrefix("80") else digits
        "AR" -> argentineMobile(digits.removePrefix("0"))
        // The US, Canada and the others that share the code 1, which people dial at home too.
        else -> if (code == "1" && digits.length == 11 && digits.startsWith("1")) digits.drop(1) else digits.removePrefix("0")
    }

    /** A mobile dialled at home has a 15 after its area code; from abroad, a 9 before it instead. */
    private fun argentineMobile(digits: String): String {
        if (digits.length != 12) return digits
        val area = when {
            digits.startsWith("11") -> 2
            digits.startsWith("15", 3) -> 3
            else -> 4
        }
        return if (digits.startsWith("15", area)) "9" + digits.removeRange(area, area + 2) else digits
    }

    /** [number] without the spaces (of any kind), dots, dashes and brackets people write in it. */
    private fun dialled(number: String): String = number.filterNot { it.isWhitespace() || it in ".()-" }

    /** [text] cut to [max] UTF-16 units, as Kirora counts, without leaving half an emoji. */
    fun within(text: String, max: Int): String {
        val cut = text.take(max)
        return if (cut.length < text.length && cut.lastOrNull()?.isHighSurrogate() == true) cut.dropLast(1) else cut
    }

    /**
     * The message to show for [question], or null when it doesn't block the step: an entry that
     * isn't valid, or a required one with nothing entered (format 10.2). Without the message's own
     * words, the SDK's, in the message's language where it has them (format 6.1).
     */
    fun problem(question: Component.Question, outcome: Outcome, words: InAppWords): String? {
        if (outcome is Outcome.Invalid) {
            if (question is Component.Checkbox) return null
            return when (question) {
                is Component.ChoicePicker -> question.invalidMessage ?: words.chooseAtLeast(question.minSelections)
                is Component.TextField -> question.invalidMessage ?: when (question.inputType) {
                    "email" -> words.invalidEmail
                    "phone" -> words.invalidPhone
                    "number" -> words.invalidNumber
                    else -> words.atLeastCharacters(question.minLength ?: 1)
                }
                else -> null
            }
        }
        val missing = outcome is Outcome.Empty || (question is Component.Checkbox && (outcome as? Outcome.Answered)?.value == false)
        if (question.required && missing) {
            return question.requiredMessage ?: if (question is Component.Checkbox) words.tickToContinue else words.answerThis
        }
        return null
    }

    /** Whether [condition] holds for [answers]; a comparison with no answer is false (format 10.3). */
    fun holds(condition: Condition, answers: Map<String, Any>): Boolean = when (condition) {
        is Condition.All -> condition.conditions.all { holds(it, answers) }
        is Condition.AnyOf -> condition.conditions.any { holds(it, answers) }
        is Condition.Single -> {
            val answer = answers[condition.questionId]
            val value = condition.value
            when (condition.operator) {
                "exists" -> answer != null
                "equals" -> answer != null && value != null && sameScalar(answer, value)
                "lte" -> answer.number()?.let { a -> (value as? Double)?.let { a <= it } } == true
                "gte" -> answer.number()?.let { a -> (value as? Double)?.let { a >= it } } == true
                "contains" -> (answer as? List<*>)?.any { it != null && value != null && sameScalar(it, value) } == true
                else -> false
            }
        }
    }

    /** The same type and value, numbers compared as numbers (an option's 3 equals 3.0). */
    private fun sameScalar(answer: Any, value: Any): Boolean = when {
        answer is Boolean || value is Boolean -> answer == value
        answer is String || value is String -> answer == value
        else -> answer.number() != null && answer.number() == value.number()
    }

    private fun Any?.number(): Double? = when (this) {
        is Long -> toDouble()
        is Int -> toDouble()
        is Double -> this
        else -> null
    }

    /**
     * [url] with [parameters] added to its query, after its own and before its fragment, encoded as
     * UTF-8 with a space as `%20` (correction 25).
     */
    fun link(url: String, parameters: List<Pair<String, String>>): String {
        if (parameters.isEmpty()) return url
        val address = url.substringBefore('#')
        val separator = when {
            '?' !in address -> "?"
            address.last() in "?&" -> ""
            else -> "&"
        }
        val added = parameters.joinToString("&") { (name, value) -> "${Uri.encode(name)}=${Uri.encode(value)}" }
        return address + separator + added + url.substring(address.length)
    }

    /** An answer as JSON: a whole number without a fraction, an option list as an array. */
    fun json(answer: Any): JsonElement = when (answer) {
        is List<*> -> JsonArray().apply { answer.filterNotNull().forEach { add(json(it)) } }
        is Boolean -> JsonPrimitive(answer)
        is Long -> JsonPrimitive(answer)
        is Double -> if (answer == Math.floor(answer) && Math.abs(answer) < 9.007199254740991E15) JsonPrimitive(answer.toLong()) else JsonPrimitive(answer)
        else -> JsonPrimitive(answer.toString())
    }
}
