package com.kirora.androidsdk.inapp

import android.app.Activity
import android.graphics.Rect
import android.media.MediaPlayer
import android.view.View
import android.view.ViewGroup
import android.widget.VideoView
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonParser
import com.kirora.androidsdk.inapp.ui.openFullScreenVideo
import com.kirora.androidsdk.ui.InAppElements
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/** A video's full-screen player, and the part of a window that's in view. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
internal class FullScreenVideoTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val told = ArrayList<String>()
    private val mediaPlayer = MediaPlayer()

    /** Opens a video full screen from its 5th second, prepared and playing. */
    private fun open(loop: Boolean = false): VideoView {
        val json = deliveryJson {
            add("steps", JsonParser.parseString("""[ { "id": "main", "root": { "type": "video", "id": "v", "src": "https://example.com/a.mp4",
                "poster": "https://example.com/a.png", "width": 16, "height": 9, "label": "Tour", "loop": $loop } } ]"""))
        }
        val video = (DeliveryCheck.check(json.toString()) as Checked.Ok).delivery.message.steps[0].root as Component.Video
        openFullScreenVideo(activity, video, 5_000, false, "Exit", onEnded = { told += "ended" }, onFailed = { told += "failed" }) { at, isPlaying -> told += "back at $at, playing $isPlaying" }
        val player = videoIn(ShadowDialog.getLatestDialog().window!!.decorView)!!
        shadowOf(player).setDuration(20_000)
        shadowOf(player).onPreparedListener.onPrepared(mediaPlayer)
        return player
    }

    private fun videoIn(view: View): VideoView? = view as? VideoView
        ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { videoIn(group.getChildAt(it)) } }

    private fun leave() {
        ShadowDialog.getLatestDialog().dismiss()
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun aPauseInFullScreenIsKeptWhenItIsLeftOrPreparedAgain() {
        val player = open()
        assertTrue(player.isPlaying)
        player.pause()
        // As when the app comes back from the background.
        shadowOf(player).onPreparedListener.onPrepared(MediaPlayer())
        assertFalse(player.isPlaying)
        leave()
        assertEquals(1, told.size)
        assertTrue("$told", told[0].endsWith("playing false"))
    }

    @Test
    fun aVideoStillPlayingGoesOnWhenItIsLeft() {
        open()
        leave()
        assertTrue("$told", told.single().endsWith("playing true"))
    }

    @Test
    fun aLoopingVideoSaysItEndedAndStartsAgain() {
        val player = open(loop = true)
        assertFalse("a looping player never says it ended", mediaPlayer.isLooping)
        player.pause()
        shadowOf(player).onCompletionListener.onCompletion(MediaPlayer())
        assertEquals(listOf("ended"), told)
        assertTrue(player.isPlaying)
    }

    @Test
    fun aVideoThatEndedIsLeftAtItsStartAndStopped() {
        val player = open()
        shadowOf(player).onCompletionListener.onCompletion(MediaPlayer())
        leave()
        assertEquals(listOf("ended", "back at 0, playing false"), told)
    }

    @Test
    fun theStartAndAPlaceNearTheEndAreKeptWhenItIsLeft() {
        for (place in listOf(0, 19_900)) {
            told.clear()
            val player = open()
            player.pause()
            player.seekTo(place)
            leave()
            assertEquals(listOf("back at $place, playing false"), told)
        }
    }

    @Test
    fun aVideoThatFailsClosesAndSaysSo() {
        val player = open()
        assertTrue("handled here, not by Android's dialog", shadowOf(player).onErrorListener.onError(MediaPlayer(), 1, 0))
        ShadowLooper.idleMainLooper()
        assertFalse(ShadowDialog.getLatestDialog().isShowing)
        assertTrue("$told", "failed" in told)
    }

    /** In the bottom half of a split screen, the window starts 1200 down the screen. */
    @Test
    fun aWindowsVisibleFrameIsInItsOwnCoordinates() {
        val view = object : View(activity) {
            override fun getWindowVisibleDisplayFrame(outRect: Rect) = outRect.set(0, 1_200, 1_080, 2_300)
            override fun getLocationOnScreen(outLocation: IntArray) {
                outLocation[0] = 20
                outLocation[1] = 1_300
            }
            override fun getLocationInWindow(outLocation: IntArray) {
                outLocation[0] = 20
                outLocation[1] = 100
            }
        }
        assertEquals(Rect(0, 0, 1_080, 1_100), InAppElements.visibleFrameInWindow(view))
    }
}
