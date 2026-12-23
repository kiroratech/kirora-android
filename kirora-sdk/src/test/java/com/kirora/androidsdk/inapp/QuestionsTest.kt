package com.kirora.androidsdk.inapp

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a typed entry comes to, with the web SDK's own cases (format 6.8, 6.9). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class QuestionsTest {
    private fun field(inputType: String, more: String = ""): Component.TextField {
        val json = deliveryJson {
            add("steps", JsonParser.parseString("""[ { "id": "main", "root": { "type": "column", "children": [
                { "type": "textField", "questionId": "q", "label": "Q", "inputType": "$inputType"$more } ] } } ]"""))
        }
        val root = (DeliveryCheck.check(json.toString()) as Checked.Ok).delivery.message.steps.single().root as Component.Container
        return root.children.single() as Component.TextField
    }

    /** The answer, null for one that isn't valid. */
    private fun answer(field: Component.TextField, entry: String, language: String = "en"): Any? =
        when (val outcome = Questions.outcome(field, entry, language)) {
            is Outcome.Answered -> outcome.value
            Outcome.Empty -> "empty"
            Outcome.Invalid -> null
        }

    @Test
    fun aNumberIsReadInTheMessagesLanguageAndALoneSeparatorThatCantGroupIsTheDecimalOne() {
        val before = java.util.Locale.getDefault()
        try {
            for (device in listOf(java.util.Locale.US, java.util.Locale.GERMANY)) {
                java.util.Locale.setDefault(device)
                val expected = mapOf(
                    "en" to mapOf(
                        "25,000" to "25000", "3,500" to "3500", "3,5" to "3.5", "1234,567" to "1234.567", "3.5" to "3.5",
                        "1,234,567.8" to "1234567.8", "12,34,567" to "1234567", "-3,5" to "-3.5", "\u22123.5" to "-3.5",
                        "1.234,5" to null, "1,23,4" to null, "1,,234" to null, "3,5,1" to null, "3." to null, ",5" to null, "1 000" to null, "abc" to null
                    ),
                    "de" to mapOf("3.5" to "3.5", "3,5" to "3.5", "25.000" to "25000", "1.234,5" to "1234.5", "1,234.5" to null),
                    "fr" to mapOf("25 000,5" to "25000.5", "25\u202F000" to "25000", "3.5" to "3.5", "3,5" to "3.5")
                )
                for ((language, numbers) in expected) for ((text, number) in numbers) {
                    assertEquals("$text in $language on a device in $device", number, Questions.parseNumber(text, language))
                }
            }
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test
    fun arabicAndPersianDigitsAreReadAsZeroToNine() {
        assertEquals(123.0, answer(field("number"), "\u0661\u0662\u0663"))
        assertEquals("09123456789", answer(field("phone"), "\u06F0\u06F9\u06F1\u06F2\u06F3\u06F4\u06F5\u06F6\u06F7\u06F8\u06F9", "fa"))
        assertEquals(
            "its leading 0 goes too", "+966501234567",
            Questions.phoneNumber("\u0660\u0665\u0660 \u0661\u0662\u0663 \u0664\u0665\u0666\u0667", "SA" to "966")
        )
    }

    @Test
    fun aPhoneNumberJoinsItsCountrysCode() {
        assertEquals("+447700900123", Questions.phoneNumber(" (07700) 900-123 ", "GB" to "44"))
        assertEquals("a space that doesn't break", "+447700900123", Questions.phoneNumber("07700\u00A0900123", "GB" to "44"))
        assertEquals("Italy keeps its 0", "+390612345678", Questions.phoneNumber("06 1234 5678", "IT" to "39"))
        assertEquals("a + of its own", "+12025550100", Questions.phoneNumber("+1 202 555 0100", "GB" to "44"))
        assertEquals("00 is a + too", "+2348035550100", Questions.phoneNumber("00 234 803 555 0100", "GB" to "44"))
        assertEquals("even in Italy", "+2348035550100", Questions.phoneNumber("(00) 234 803 555 0100", "IT" to "39"))
        assertEquals("without a country", "07700 900123", Questions.phoneNumber("07700 900123", null))
    }

    @Test
    fun aPhoneNumbersDigitsAreCountedWithItsCountrysCode() {
        val phone = field("phone")
        fun sent(typed: String) = answer(phone, Questions.phoneNumber(typed, "GB" to "44"))
        assertEquals("+4412345", sent("12345"))
        assertEquals(null, sent("1234"))
        assertEquals("+441234567890123", sent("1234567890123"))
        assertEquals(null, sent("12345678901234"))
        assertEquals("+442079460958", answer(phone, "+44 (20) 7946-0958"))
    }

    @Test
    fun aNumberIsReadAsItsLanguageWritesIt() {
        assertEquals(25_000.0, answer(field("number"), "25,000"))
        assertEquals(1234.5, answer(field("number", """, "decimalPlaces": 1"""), "1.234,5", "de"))
        assertEquals(null, answer(field("number"), "2.5"))
    }

    @Test
    fun cuttingTextNeverLeavesHalfAnEmoji() {
        assertEquals("ab", Questions.within("ab\uD83D\uDC4D", 3))
        assertEquals("ab\uD83D\uDC4D", Questions.within("ab\uD83D\uDC4D", 4))
        assertEquals("abc", Questions.within("abcd", 3))
    }
}
