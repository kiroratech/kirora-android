package com.kirora.androidsdk.inapp

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.kirora.androidsdk.inapp.ui.openFullScreenVideo
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A video's full-screen player with Android's real player and controls, on a 3-second clip. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
internal class FullScreenVideoDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val told = CopyOnWriteArrayList<String>()

    private fun open(file: String = "kirora_test_clip", loop: Boolean = false, check: (ActivityScenario<ComponentActivity>) -> Unit) {
        val url = "android.resource://${instrumentation.context.packageName}/raw/$file"
        val video = Component.Video("v", url, null, null, null, "https://example.com/a.png", "Tour", 320, 180, Size.Fill, 0, false, loop)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                openFullScreenVideo(activity, video, 0, true, "Exit", { told += "ended" }, { told += "failed" }) { _, isPlaying -> told += "closed, playing $isPlaying" }
            }
            check(scenario)
        }
    }

    private fun videoIn(view: View): VideoView? = view as? VideoView
        ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { videoIn(group.getChildAt(it)) } }

    private fun <T> onPlayer(use: (VideoView?) -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching { use(WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull(::videoIn)) } }
        return result!!.getOrThrow()
    }

    private fun waitUntil(what: String, isTrue: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 10_000
        while (!isTrue() && SystemClock.elapsedRealtime() < until) Thread.sleep(50)
        assertTrue("$what: $told", isTrue())
    }

    @Test
    fun aPausedVideoStaysPausedAfterTheBackgroundAndBackClosesIt() = open { scenario ->
        waitUntil("plays") { onPlayer { it!!.isPlaying && it.currentPosition > 0 } }
        onPlayer { it!!.pause() }
        scenario.moveToState(Lifecycle.State.CREATED)
        waitUntil("let go in the background") { onPlayer { it!!.duration < 0 } }
        scenario.moveToState(Lifecycle.State.RESUMED)
        waitUntil("ready again") { onPlayer { it!!.duration > 0 } }
        // Its controls come up over a paused video, and stay.
        Thread.sleep(1_000)
        assertFalse(onPlayer { it!!.isPlaying })
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        waitUntil("closed by one Back") { told.isNotEmpty() }
        assertEquals(listOf("closed, playing false"), told.toList())
    }

    @Test
    fun aLoopingVideoEndsAndStartsAgain() = open(loop = true) {
        waitUntil("ended twice") { told.count { it == "ended" } >= 2 }
        waitUntil("plays again") { onPlayer { it!!.isPlaying } }
    }

    @Test
    fun aVideoThatCannotPlayCloses() = open(file = "no_such_clip") {
        waitUntil("failed") { "failed" in told }
        waitUntil("closed") { onPlayer { it == null } }
    }
}
