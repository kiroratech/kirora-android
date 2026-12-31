package com.kirora.androidsdk.ui

import android.content.Context
import android.graphics.Bitmap
import android.util.AttributeSet
import android.widget.FrameLayout
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kirora.androidsdk.inapp.CheckedInboxTheme
import com.kirora.androidsdk.inapp.InboxView
import com.kirora.androidsdk.inapp.Theme
import com.kirora.androidsdk.inapp.ui.InAppImages
import com.kirora.androidsdk.inapp.ui.InboxActions
import com.kirora.androidsdk.inapp.ui.InboxStyle
import com.kirora.androidsdk.inapp.ui.LocalInboxFont
import com.kirora.androidsdk.inapp.ui.Palette
import com.kirora.androidsdk.inapp.ui.isDark
import com.kirora.androidsdk.inapp.ui.rememberInboxLook
import com.kirora.androidsdk.utils.KiroraLogger

/**
 * Kirora's inbox button: the workspace's icon, with the unread count when its inbox settings show
 * it. Activating it opens the SDK's inbox panel, as `openInbox()` does. It is only ever where the
 * app places it.
 */
@Composable
public fun KiroraInboxButton(modifier: Modifier = Modifier) {
    // Nobody signed in, or in-app off: there's no inbox to open.
    if (InAppInboxUi.view.value === InboxView.EMPTY) return
    Guarded("inbox button", modifier) { InboxButton() }
}

@Composable
private fun InboxButton() {
    val modifier = Modifier
    val view = InAppInboxUi.view.value
    val look = rememberInboxLook(view)
    val dark = isDark(look.mode)
    val palette = remember(look, dark) { Palette(look.theme, dark) }
    val unread = view.state.unreadCount
    val name = if (unread > 0) "${look.words.title}, ${look.words.unreadCount(unread)}" else look.words.title
    InboxStyle(look, palette) { Box(
        modifier
            .defaultMinSize(48.dp, 48.dp)
            .clip(CircleShape)
            .semantics {
                contentDescription = name
                role = Role.Button
            }
            .clickable { InAppInboxUi.open?.invoke() },
        contentAlignment = Alignment.Center
    ) {
        Icon(look.icon, palette.text)
        if (unread > 0) {
            val color = palette.color(look.unreadColor) ?: palette.accent
            if (look.showUnreadCount) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = (-4).dp, y = 6.dp)
                        .defaultMinSize(18.dp, 18.dp)
                        .background(color, CircleShape)
                        .padding(horizontal = 5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    BasicText(
                        if (unread > 99) "99+" else unread.toString(),
                        style = TextStyle(fontFamily = LocalInboxFont.current, color = palette.buttonText, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    )
                }
            } else {
                Box(Modifier.align(Alignment.TopEnd).offset(x = (-10).dp, y = 10.dp).size(9.dp).background(color, CircleShape))
            }
        }
    } }
}

/** A bell, an envelope, or the workspace's own HTTPS image. */
@Composable
private fun Icon(icon: String, color: Color) {
    if (icon.startsWith("https://")) {
        val density = LocalDensity.current
        val px = with(density) { 24.dp.roundToPx() * 2 }
        val bitmap by produceState<Bitmap?>(InAppImages.cached(icon, px), icon) { value = InAppImages.load(icon, px) }
        bitmap?.let {
            Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.size(24.dp))
            return
        }
    }
    Canvas(Modifier.size(24.dp)) {
        val unit = size.width / 24f
        val stroke = Stroke(width = 2 * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
        if (icon == "envelope") {
            val outline = Path().apply {
                moveTo(4 * unit, 5 * unit); lineTo(20 * unit, 5 * unit); lineTo(21 * unit, 6 * unit)
                lineTo(21 * unit, 18 * unit); lineTo(20 * unit, 19 * unit); lineTo(4 * unit, 19 * unit)
                lineTo(3 * unit, 18 * unit); lineTo(3 * unit, 6 * unit); close()
            }
            drawPath(outline, color, style = stroke)
            val flap = Path().apply { moveTo(21 * unit, 6 * unit); lineTo(12 * unit, 13 * unit); lineTo(3 * unit, 6 * unit) }
            drawPath(flap, color, style = stroke)
        } else {
            val bell = Path().apply {
                moveTo(6 * unit, 9 * unit)
                cubicTo(6 * unit, 5.7f * unit, 8.7f * unit, 3 * unit, 12 * unit, 3 * unit)
                cubicTo(15.3f * unit, 3 * unit, 18 * unit, 5.7f * unit, 18 * unit, 9 * unit)
                cubicTo(18 * unit, 15 * unit, 20.5f * unit, 16 * unit, 20.5f * unit, 16 * unit)
                lineTo(3.5f * unit, 16 * unit)
                cubicTo(3.5f * unit, 16 * unit, 6 * unit, 15 * unit, 6 * unit, 9 * unit)
                close()
            }
            drawPath(bell, color, style = stroke)
            drawLine(color, Offset(10 * unit, 20 * unit), Offset(14 * unit, 20 * unit), 2 * unit, StrokeCap.Round)
        }
    }
}

/** [KiroraInboxButton], for layouts built with views. */
public class KiroraInboxButtonView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {
    init {
        addView(ComposeView(context).apply { setContent { KiroraInboxButton() } }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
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

/** What Kirora's button, panel and list draw: the active client's inbox, set on the main thread. */
internal object InAppInboxUi {
    val view = mutableStateOf(InboxView.EMPTY)

    /** The active client's `inboxTheme`, checked; null for the workspace's theme alone. */
    val theme = mutableStateOf<CheckedInboxTheme?>(null)

    /** The active client's `language`, checked; null for the app's declared languages. */
    val language = mutableStateOf<String?>(null)

    /** The look and theme last checked for contrast, so each is logged once. */
    private var faintChecked: Pair<Any?, Any?>? = null

    /** Logs when [theme], the app's over the workspace's, has text hard to read on its background. */
    fun warnIfFaint(look: Any?, app: CheckedInboxTheme?, theme: Theme) {
        app ?: return
        val key = look to app
        if (faintChecked?.let { it.first === look && it.second === app } == true) return
        faintChecked = key
        CheckedInboxTheme.faint(theme).forEach { KiroraLogger.w(it) }
    }

    /** What the list in the app's own screen does; null without a client that has in-app on. */
    @Volatile
    var actions: (() -> InboxActions)? = null

    /** Opens the panel; null without a client that has in-app on. */
    @Volatile
    var open: (() -> Unit)? = null
}
