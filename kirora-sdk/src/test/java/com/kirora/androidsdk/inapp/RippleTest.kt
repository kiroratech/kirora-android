package com.kirora.androidsdk.inapp

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import com.kirora.androidsdk.inapp.ui.Ripple
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class RippleTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    @Test
    fun aPressIsTintedAllOverUntilItIsLetGo() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val view = ComposeView(activity)
        activity.setContentView(view.apply {
            setContent { Box(Modifier.fillMaxSize().background(Color.White).testTag("button").clickable(null, Ripple(Color.Black)) { }) }
        })
        rule.waitForIdle()
        /** How light the start corner is, from 0 to 255. */
        fun cornerLightness(): Int {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            return android.graphics.Color.red(bitmap.getPixel(2, 2))
        }
        val button = rule.onNodeWithTag("button")
        assertEquals(255, cornerLightness())
        button.performTouchInput { down(center) }
        rule.waitForIdle()
        assertEquals("tinted by 12%", 224, cornerLightness(), 2)
        button.performTouchInput { up() }
        rule.waitForIdle()
        assertEquals("gone once let go", 255, cornerLightness())
        button.performTouchInput { click() }
        rule.waitForIdle()
        assertEquals("gone after a quick tap", 255, cornerLightness())
    }

    private fun assertEquals(message: String, expected: Int, actual: Int, within: Int) =
        assertEquals(message, expected.toFloat(), actual.toFloat(), within.toFloat())
}
