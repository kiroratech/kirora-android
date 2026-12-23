package com.kirora.androidsdk.ui

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.LayoutModifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.kirora.androidsdk.inapp.InboxView
import com.kirora.androidsdk.inapp.ui.InboxActions
import com.kirora.androidsdk.inapp.ui.PlacedInbox

/**
 * Kirora's inbox list, for the app's own screen or tab: the same list as the SDK's inbox panel,
 * filling the space [modifier] gives it. More than one can be on screen; they show the same inbox.
 * It scrolls by itself, so don't put it inside something that scrolls the same way. It draws
 * nothing, and takes no space, when nobody is signed in or in-app is off.
 */
@Composable
public fun KiroraInbox(modifier: Modifier = Modifier) {
    val view = InAppInboxUi.view.value
    // Set only with nobody signed in or in-app off; a signed-in user's inbox is always its own view.
    if (view === InboxView.EMPTY) return
    val screen = LocalConfiguration.current
    val most = with(LocalDensity.current) { Bounded(screen.screenWidthDp.dp.roundToPx(), screen.screenHeightDp.dp.roundToPx()) }
    // Kept with the app's screen, so a rotation leaves the list where it was.
    val list = rememberLazyListState()
    Guarded("inbox", modifier.then(most).fillMaxSize()) {
        // Read again here: this draws apart from the app's screen.
        val current = InAppInboxUi.view.value
        if (current !== InboxView.EMPTY) PlacedInbox(current, ActiveClient, Modifier.fillMaxSize(), list)
    }
}

/** [KiroraInbox], for layouts built with views. Give it a height, or the rest of its parent's. */
public class KiroraInboxView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {
    init {
        addView(ComposeView(context).apply { setContent { KiroraInbox() } }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Compose can't draw off the window, and would crash the app. No size until it's there.
        if (isAttachedToWindow) super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        else setMeasuredDimension(resolveSize(0, widthMeasureSpec), resolveSize(0, heightMeasureSpec))
    }

    override fun onAttachedToWindow() {
        InAppViewOwners.ensure(this)
        super.onAttachedToWindow()
        requestLayout()
    }
}

/**
 * At most the screen's size where the parent sets no limit, as one that scrolls does, and no
 * intrinsic size: a list in either would otherwise crash the app's screen.
 */
private data class Bounded(val width: Int, val height: Int) : LayoutModifier {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(
            constraints.copy(
                maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else maxOf(width, constraints.minWidth),
                maxHeight = if (constraints.hasBoundedHeight) constraints.maxHeight else maxOf(height, constraints.minHeight)
            )
        )
        return layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int) = 0
    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int) = 0
    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int) = 0
    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int) = 0
}

/** The active client at each call, as the app may replace it while the list is on screen. */
private object ActiveClient : InboxActions {
    private val client: InboxActions? get() = InAppInboxUi.actions?.invoke()

    override fun open(messageId: String, button: Int?, onInApp: () -> Unit) { client?.open(messageId, button, onInApp) }
    override fun setRead(messageId: String, read: Boolean, failed: () -> Unit) { client?.setRead(messageId, read, failed) }
    override fun readAll(failed: () -> Unit) { client?.readAll(failed) }
    override fun delete(messageId: String, failed: () -> Unit) { client?.delete(messageId, failed) }
    override fun close() = Unit
    override fun retry() { client?.retry() }
    override fun loadMore(done: (loaded: Boolean) -> Unit) { client?.loadMore(done) ?: done(false) }
}
