package com.kirora.androidsdk.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import com.kirora.androidsdk.utils.KiroraLogger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Draws the SDK's [content] apart from the app's own: an error while it composes, measures, lays
 * out, draws, handles a touch or runs an effect removes it and calls [failed], instead of
 * crashing the app. Compose can't catch an error in a composition, so it has a recomposer of its
 * own: timed by [timing], the frames of the Compose screen around it, or else a window's, which
 * rests while [lifecycle] is stopped and follows the system's animation speed.
 */
@OptIn(ExperimentalComposeUiApi::class)
@SuppressLint("ViewConstructor")
internal class GuardedComposeView(
    context: Context,
    private val what: String,
    private val failed: (Throwable) -> Unit,
    private val timing: (() -> CoroutineContext)? = null,
    /** Null for that of the view tree. */
    private val lifecycle: Lifecycle? = null,
    content: @Composable () -> Unit
) : FrameLayout(context) {
    private val compose = Content(context, content)
    private var recomposer: Recomposer? = null
    private var broken = false

    /** False leaves touches to what's behind. */
    var touchable: Boolean = true

    init {
        addView(compose, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** Composes first when measured, which is guarded, not when attached. */
    private class Content(context: Context, private val content: @Composable () -> Unit) : AbstractComposeView(context) {
        init {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        }

        override val shouldCreateCompositionOnAttachedToWindow: Boolean get() = false

        @Composable
        override fun Content() = content()
    }

    override fun onAttachedToWindow() {
        // Before the content attaches.
        super.onAttachedToWindow()
        if (broken) return
        val guard = CoroutineExceptionHandler { _, error -> fail(error) }
        recomposer = (timing?.let { inStep(it().minusKey(Job) + guard) } ?: createLifecycleAwareWindowRecomposer(guard, lifecycle))
            .also(compose::setParentCompositionContext)
    }

    private fun inStep(context: CoroutineContext): Recomposer = Recomposer(context).also { recomposer ->
        CoroutineScope(context + SupervisorJob()).launch { recomposer.runRecomposeAndApplyChanges() }
    }

    override fun onDetachedFromWindow() {
        // After the content has let go of its composition.
        super.onDetachedFromWindow()
        recomposer?.cancel()
        recomposer = null
    }

    private inline fun <T> guarded(otherwise: T, block: () -> T): T = try {
        if (broken) otherwise else block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        fail(e)
        otherwise
    } catch (e: StackOverflowError) {
        fail(e)
        otherwise
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (guarded(false) { super.onMeasure(widthMeasureSpec, heightMeasureSpec); true }) return
        setMeasuredDimension(0, 0)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        guarded(Unit) { super.onLayout(changed, left, top, right, bottom) }
    }

    override fun dispatchDraw(canvas: Canvas) {
        val saved = canvas.saveCount
        guarded(Unit) { super.dispatchDraw(canvas) }
        // An error part way through mustn't leave the app's drawing moved or clipped.
        if (canvas.saveCount > saved) canvas.restoreToCount(saved)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean = touchable && guarded(false) { super.dispatchTouchEvent(event) }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = guarded(false) { super.dispatchKeyEvent(event) }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean = touchable && guarded(false) { super.dispatchHoverEvent(event) }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean = touchable && guarded(false) { super.dispatchGenericMotionEvent(event) }

    private fun fail(error: Throwable) {
        // The app's to handle: out of memory, say. Deep recursion in a message is the message's.
        if (error is Error && error !is StackOverflowError) {
            val thread = Thread.currentThread()
            thread.uncaughtExceptionHandler?.uncaughtException(thread, error) ?: throw error
            return
        }
        if (broken) return
        broken = true
        KiroraLogger.e("Kirora's $what could not be drawn, so it was removed", error)
        recomposer?.cancel()
        post {
            removeAllViews()
            visibility = GONE
            runCatching { failed(error) }.onFailure { KiroraLogger.e("Kirora's $what could not be closed", it) }
        }
    }
}

/** [content] in a [GuardedComposeView], for the SDK's parts of the app's own Compose screens. */
@Composable
internal fun Guarded(what: String, modifier: Modifier, failed: () -> Unit = {}, content: @Composable () -> Unit) {
    val latest = rememberUpdatedState(content)
    val onFailed = rememberUpdatedState(failed)
    // The screen's own frames, so it draws in step with the app and its tests.
    val screen = rememberCoroutineScope().coroutineContext
    AndroidView(
        factory = { GuardedComposeView(it, what, { onFailed.value() }, { screen }) { latest.value() } },
        modifier = modifier
    )
}
