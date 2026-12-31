package com.kirora.androidsdk.inapp.ui

import android.graphics.Bitmap
import android.icu.text.DateFormat
import android.icu.text.DisplayContext
import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.ULocale
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.kirora.androidsdk.inapp.CheckedInboxTheme
import com.kirora.androidsdk.inapp.ColorPair
import com.kirora.androidsdk.inapp.InAppWords
import com.kirora.androidsdk.inapp.InboxView
import com.kirora.androidsdk.inapp.InboxWords
import com.kirora.androidsdk.inapp.MessageReader
import com.kirora.androidsdk.inapp.Theme
import com.kirora.androidsdk.inapp.inboxLanguages
import com.kirora.androidsdk.model.KiroraColorScheme
import com.kirora.androidsdk.model.KiroraInboxMessage
import com.kirora.androidsdk.model.KiroraInboxTheme
import com.kirora.androidsdk.ui.InAppInboxUi
import com.kirora.androidsdk.utils.stringField
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What the inbox's controls ask the client to do. */
internal interface InboxActions {
    /** [onInApp] is called on the main thread when the app takes its link, or opens it in a screen of its own. */
    fun open(messageId: String, button: Int?, onInApp: () -> Unit = {})
    /** Changes the inbox: [failed] is called on the main thread when the change didn't save and was put back. */
    fun setRead(messageId: String, read: Boolean, failed: () -> Unit = {})
    fun readAll(failed: () -> Unit = {})
    fun delete(messageId: String, failed: () -> Unit = {})
    fun close()
    /** Tries Kirora again now, after the inbox failed to load. */
    fun retry()
    /** Loads the next older page, if there is one; [done] is called on the main thread either way. */
    fun loadMore(done: (loaded: Boolean) -> Unit)
}

/** The same, calling [close] when a link leads somewhere in the app, which the panel would cover. */
internal fun InboxActions.closingOnLinks(close: () -> Unit): InboxActions = object : InboxActions by this {
    override fun open(messageId: String, button: Int?, onInApp: () -> Unit) = this@closingOnLinks.open(messageId, button) {
        onInApp()
        close()
    }
}

/**
 * The workspace's inbox settings (template 5.3), with the SDK's own words where it has none, and
 * the app's `inboxTheme` ([app]) over its theme. Its words are in the nearest of [languages].
 */
internal class InboxLook(look: JsonObject?, app: CheckedInboxTheme? = null, languages: List<String> = emptyList()) {
    private val settings = look?.get("settings") as? JsonObject
    val theme: Theme = (MessageReader.theme(look?.get("theme")) ?: DEFAULT_THEME).let { app?.over(it) ?: it }
    /** The inbox's own, as the app's theme sets it; null when it follows the messages'. */
    val mode: KiroraColorScheme? = app?.mode
    /** The panel's shadow, where it doesn't fill the screen. */
    val shadow: KiroraInboxTheme.Shadow = app?.shadow ?: KiroraInboxTheme.Shadow.LARGE
    /** Text sizes as drawn, over the 16 they're written for. */
    val textScale: Float get() = theme.baseFontSize / 16f
    val words = InboxWords(settings?.get("labels") as? JsonObject, InAppWords.of(languages.firstOrNull() ?: "en"), languages)
    /** bell, envelope or an HTTPS image's address. */
    val icon: String = settings.text("icon") ?: "bell"
    val unreadColor: String = settings.text("unreadIndicatorColor") ?: "accent"
    val showUnreadCount: Boolean = (settings?.get("showUnreadCount") as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean ?: true

    private fun JsonObject?.text(name: String): String? = this?.stringField(name)

    companion object {
        /** Until Kirora sends the workspace's theme: the design's colours (2 Foundations). */
        private val DEFAULT_THEME = Theme(
            colors = mapOf(
                "background" to ColorPair(0xFFFFFFFF.toInt(), 0xFF14161B.toInt()),
                "text" to ColorPair(0xFF15181E.toInt(), 0xFFF2F4F7.toInt()),
                "accent" to ColorPair(0xFF2447D6.toInt(), 0xFF9DB2FF.toInt()),
                "buttonText" to ColorPair(0xFFFFFFFF.toInt(), 0xFF0B1433.toInt()),
                "error" to ColorPair(0xFFB42318.toInt(), 0xFFFDA29B.toInt()),
                "mutedText" to ColorPair(0xFF59616F.toInt(), 0xFFA8B0BD.toInt()),
                "accentSoft" to ColorPair(0xFFE5E9FA.toInt(), 0xFF2B3140.toInt())
            ),
            fontFamily = null,
            baseFontSize = 16,
            borderRadius = 12
        )
    }
}

/**
 * Kirora's inbox panel (format 5.6, template 5.3), drawn as the design's inbox: the whole screen on
 * a phone, up to 420 by 660 on a wider one. Each message shows its whole title and body.
 */
@Composable
internal fun InboxPanel(view: InboxView, actions: InboxActions) {
    val look = rememberInboxLook(view)
    val dark = isDark(look.mode)
    val palette = remember(look, dark) { Palette(look.theme, dark) }
    InboxStyle(look, palette) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .background(PANEL_COVER)
                // Not clickable: TalkBack would read the whole panel as one button. It has a Close button.
                .pointerInput(actions) { detectTapGestures { actions.close() } },
            contentAlignment = Alignment.Center
        ) {
            val wide = maxWidth >= 640.dp
            BarIconsOver(if (wide) PANEL_COVER else palette.background)
            val panel = if (wide) {
                val corners = RoundedCornerShape(look.theme.borderRadius.dp)
                Modifier.windowInsetsPadding(WindowInsets.safeDrawing).widthIn(max = 420.dp).heightIn(max = 660.dp).fillMaxWidth().shadow(look.shadow.elevation, corners).clip(corners)
            } else {
                Modifier.fillMaxSize()
            }
            InboxContent(
                view, look, actions,
                if (wide) Frame.CARD else Frame.SCREEN,
                panel
                    .background(palette.background)
                    .pointerInput(Unit) { detectTapGestures { } }
                    .semantics { paneTitle = look.words.title }
            )
        }
    }
}

/**
 * The inbox's list in the app's own screen, in the space [modifier] gives it: the panel's content
 * with nothing to close.
 */
@Composable
internal fun PlacedInbox(view: InboxView, actions: InboxActions, modifier: Modifier, list: LazyListState = rememberLazyListState()) {
    val look = rememberInboxLook(view)
    val dark = isDark(look.mode)
    val palette = remember(look, dark) { Palette(look.theme, dark) }
    InboxStyle(look, palette) {
        // Its title isn't shown, as the app's screen has its own; TalkBack still hears it.
        InboxContent(view, look, actions, Frame.PLACED, modifier.clipToBounds().background(palette.background).semantics { paneTitle = look.words.title }, list)
    }
}

/** Where the inbox is drawn: over the whole screen, as a card on a wide one, or in the app's own screen. */
private enum class Frame { SCREEN, CARD, PLACED }

@Composable
private fun InboxContent(view: InboxView, look: InboxLook, given: InboxActions, frame: Frame, modifier: Modifier, list: LazyListState = rememberLazyListState()) {
    val palette = LocalPalette.current
    val words = look.words
    val messages = view.state.messages
    // A change that didn't save is told at the top of this list, for 5 seconds, as on the web.
    var failures by remember { mutableIntStateOf(0) }
    var failedShown by remember { mutableStateOf(false) }
    LaunchedEffect(failures) {
        if (failures == 0) return@LaunchedEffect
        failedShown = true
        delay(CHANGE_FAILED_MS)
        failedShown = false
    }
    val actions = remember(given) { TellingFailures(given) { failures++ } }
    Box(modifier) {
        // The app's own screen keeps clear of the system bars itself.
        Column(Modifier.fillMaxSize().then(if (frame == Frame.SCREEN) Modifier.windowInsetsPadding(WindowInsets.safeDrawing) else Modifier)) {
            if (frame != Frame.PLACED) Header(view, words, actions, frame) else if (view.state.unreadCount > 0) ReadAllBar(words, actions)
            if (failedShown) {
                BasicText(
                    words.changeFailed,
                    style = wordsStyle.copy(color = palette.text, fontSize = 14.sp, lineHeight = 20.sp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.error.copy(alpha = 0.12f).compositeOver(palette.background))
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .semantics { liveRegion = LiveRegionMode.Assertive }
                )
            }
            if (view.offline && view.loaded) {
                BasicText(
                    words.offline,
                    style = wordsStyle.copy(color = palette.text, fontSize = 14.sp, lineHeight = 20.sp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.tile)
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                            // The pull down, for TalkBack.
                            customActions = listOf(CustomAccessibilityAction(words.refresh) { actions.retry(); true })
                        }
                )
            }
            when {
                messages.isEmpty() && !view.loaded && view.offline -> Failed(words, actions::retry)
                messages.isEmpty() && !view.loaded -> Loading(words)
                messages.isEmpty() && view.state.hasMore -> OnlyOlder(view, words, actions)
                messages.isEmpty() -> PullToRefresh(view, actions, frame) {
                    Notice(BELL, 24, words.emptyTitle, words.emptyText, Modifier.fillMaxSize())
                }
                else -> PullToRefresh(view, actions, frame) { Messages(view, look, words, actions, list) }
            }
        }
    }
}

private const val CHANGE_FAILED_MS = 5_000L

/** [actions], telling [failed] of each change that didn't save. */
private class TellingFailures(private val actions: InboxActions, private val failed: () -> Unit) : InboxActions by actions {
    override fun setRead(messageId: String, read: Boolean, failed: () -> Unit) = actions.setRead(messageId, read) { failed(); this.failed() }
    override fun readAll(failed: () -> Unit) = actions.readAll { failed(); this.failed() }
    override fun delete(messageId: String, failed: () -> Unit) = actions.delete(messageId) { failed(); this.failed() }
}

/** The line between rows, and the faint fill of icons, notes and loading shapes. */
private val Palette.line: Color get() = text.copy(alpha = 0.11f).compositeOver(background)

/**
 * The workspace's inbox look with the app's `inboxTheme` over it, made again when either of them or
 * the languages change. A low contrast it leads to is logged once for each.
 */
@Composable
internal fun rememberInboxLook(view: InboxView): InboxLook {
    val app = InAppInboxUi.theme.value
    val context = LocalContext.current
    val language = InAppInboxUi.language.value
    // The user can change their languages, or the app its own, while the inbox is open.
    val languages = remember(context, language, LocalConfiguration.current) { inboxLanguages(context, language) }
    val look = remember(view.look, app, languages) { InboxLook(view.look, app, languages) }
    LaunchedEffect(look) { InAppInboxUi.warnIfFaint(view.look, app, look.theme) }
    return look
}

/** The inbox's colours, font and text size for what [content] draws. */
@Composable
internal fun InboxStyle(look: InboxLook, palette: Palette, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val scaled = remember(density, look.textScale) { Density(density.density, density.fontScale * look.textScale) }
    CompositionLocalProvider(
        LocalPalette provides palette,
        LocalIndication provides Ripple(palette.text),
        LocalInboxFont provides fontFamily(look.theme.fontFamily),
        LocalDensity provides scaled,
        content = content
    )
}

/** The inbox's font: the theme's, or the system's. */
internal val LocalInboxFont = staticCompositionLocalOf<FontFamily?> { null }

/** For the inbox's own words: from the panel's start, read in their own direction, as English is in an Arabic app. */
private val wordsStyle: TextStyle
    @Composable get() = TextStyle(
        fontFamily = LocalInboxFont.current,
        textDirection = TextDirection.Content,
        textAlign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left
    )

private val KiroraInboxTheme.Shadow.elevation: Dp
    get() = when (this) {
        KiroraInboxTheme.Shadow.NONE -> 0.dp
        KiroraInboxTheme.Shadow.SMALL -> 6.dp
        KiroraInboxTheme.Shadow.LARGE -> 24.dp
    }

private val Palette.tile: Color get() = text.copy(alpha = 0.07f).compositeOver(background)

/** An unread message's faint tint of the accent. */
private val Palette.unreadFill: Color get() = accent.copy(alpha = 0.05f).compositeOver(background)

/** Back to the app on a phone, where the inbox is the whole screen; a close button on a wider one. */
@Composable
private fun Header(view: InboxView, words: InboxWords, actions: InboxActions, frame: Frame) {
    val palette = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .drawBehind { drawLine(palette.line, Offset(0f, size.height - 0.5.dp.toPx()), Offset(size.width, size.height - 0.5.dp.toPx()), 1.dp.toPx()) }
            .padding(start = if (frame == Frame.SCREEN) 6.dp else 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp)
            // As high without "Mark all as read".
            .heightIn(min = TOUCH),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (frame == Frame.SCREEN) IconButton(words.backToApp, actions::close) {
            Glyph(if (LocalLayoutDirection.current == LayoutDirection.Rtl) BACK_RIGHT_TO_LEFT else BACK, palette.text, 24.dp)
        }
        BasicText(
            words.title,
            style = wordsStyle.copy(color = palette.text, fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold),
            modifier = Modifier.weight(1f).semantics { heading() }
        )
        if (view.state.unreadCount > 0) ReadAll(words, actions)
        if (frame == Frame.CARD) IconButton(words.close, actions::close) { Glyph(CLOSE, palette.text.copy(alpha = 0.6f), 24.dp, width = 2f) }
    }
}

/** Above the list in the app's own screen, while any message is unread. */
@Composable
private fun ReadAllBar(words: InboxWords, actions: InboxActions) {
    val palette = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .drawBehind { drawLine(palette.line, Offset(0f, size.height - 0.5.dp.toPx()), Offset(size.width, size.height - 0.5.dp.toPx()), 1.dp.toPx()) }
            .padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.End
    ) { ReadAll(words, actions) }
}

@Composable
private fun ReadAll(words: InboxWords, actions: InboxActions) {
    val palette = LocalPalette.current
    Box(
        Modifier
            .height(TOUCH)
            .clip(RoundedCornerShape(10.dp))
            .semantics { role = Role.Button }
            .clickable { actions.readAll() }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        BasicText(words.markAllAsRead, style = wordsStyle.copy(color = palette.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold))
    }
}

/** A 48 square button named [label], drawing [icon]. */
@Composable
private fun IconButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: @Composable () -> Unit) {
    Box(
        modifier
            .size(TOUCH)
            .clip(CircleShape)
            .semantics {
                contentDescription = label
                role = Role.Button
            }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { icon() }
}

/** Empty, or failed to load: an icon, a title and a line, centred, with any [action] below. */
@Composable
private fun Notice(icon: String, iconSize: Int, title: String, text: String?, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    val palette = LocalPalette.current
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 40.dp, vertical = 150.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Glyph(icon, palette.muted, iconSize.dp)
        BasicText(
            title,
            style = wordsStyle.copy(color = palette.text, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center),
            modifier = Modifier.padding(top = 6.dp)
        )
        if (text != null) NoticeText(text)
        action?.invoke()
    }
}

@Composable
private fun Failed(words: InboxWords, retry: () -> Unit) {
    Notice(ALERT, 28, words.loadFailedTitle, words.loadFailedText, Modifier.semantics { liveRegion = LiveRegionMode.Assertive }) { TryAgain(words, retry) }
}

/** Under the messages, when the next older ones failed to load. */
@Composable
private fun OlderFailed(words: InboxWords, retry: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 20.dp).semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        NoticeText(words.loadFailedText)
        TryAgain(words, retry)
    }
}

@Composable
private fun NoticeText(text: String) = BasicText(
    text,
    style = wordsStyle.copy(color = LocalPalette.current.muted, fontSize = 15.sp, lineHeight = 22.sp, textAlign = TextAlign.Center)
)

@Composable
private fun TryAgain(words: InboxWords, retry: () -> Unit) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier
            .padding(top = 12.dp)
            .defaultMinSize(minHeight = TOUCH)
            .clip(shape)
            .background(palette.accent, shape)
            .semantics { role = Role.Button }
            .clickable(null, Ripple(palette.buttonText), onClick = retry)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center
    ) {
        BasicText(words.tryAgain, style = wordsStyle.copy(color = palette.buttonText, fontSize = 15.sp, fontWeight = FontWeight.SemiBold))
    }
}

/** Loads the next older page. False when it failed. */
private suspend fun InboxActions.loadOlder(): Boolean {
    val answer = CompletableDeferred<Boolean>()
    loadMore { answer.complete(it) }
    return answer.await()
}

/** None held, but older ones exist: they load, page by page, until one has a message to show. */
@Composable
private fun OnlyOlder(view: InboxView, words: InboxWords, actions: InboxActions) {
    val latest by rememberUpdatedState(view)
    var failed by remember { mutableStateOf(false) }
    var tries by remember { mutableIntStateOf(0) }
    // Again when asked, and when the connection is back.
    LaunchedEffect(tries, view.offline) {
        failed = false
        while (true) {
            val before = latest
            if (!actions.loadOlder()) break
            // What it brought is drawn a moment later.
            withTimeoutOrNull(PAGE_DRAWN_MS) { snapshotFlow { latest }.first { it !== before } }
        }
        failed = true
    }
    if (failed) Failed(words) { tries++ } else Loading(words)
}

private const val PAGE_DRAWN_MS = 1_000L

/** The messages, newest first; near the end, older ones load, a grey row showing while they do. */
@Composable
private fun Messages(view: InboxView, look: InboxLook, words: InboxWords, actions: InboxActions, list: LazyListState) {
    val messages = view.state.messages
    val latest by rememberUpdatedState(view)
    var failed by remember { mutableStateOf(false) }
    var tries by remember { mutableIntStateOf(0) }
    // Again when asked, and when the connection is back.
    LaunchedEffect(list, tries, view.offline) {
        /** Where the list is while it's near its end; null elsewhere, or while a page that came isn't laid out yet. */
        fun nearEnd(): List<Any>? {
            val info = list.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: return null
            val drawn = info.totalItemsCount == latest.state.messages.size + 1
            return if (latest.state.hasMore && drawn && last >= info.totalItemsCount - 3) listOf(latest, last, list.firstVisibleItemScrollOffset) else null
        }
        failed = false
        var asked: List<Any>? = null
        while (true) {
            // Only once the list has moved or changed since the last page.
            asked = snapshotFlow { nearEnd() }.first { it != null && it != asked }
            if (actions.loadOlder()) continue
            failed = true
            // Scrolled away and back: tried again.
            snapshotFlow { nearEnd() }.first { it == null }
            failed = false
            asked = null
        }
    }
    LazyColumn(Modifier.fillMaxSize(), state = list) {
        items(messages, key = { it.messageId }) { message ->
            // In its own direction, which may not be the app's.
            CompositionLocalProvider(LocalLayoutDirection provides direction(message.isRightToLeft)) {
                Entry(message, look, words, actions)
            }
        }
        if (view.state.hasMore) item(key = OLDER) { if (failed) OlderFailed(words) { tries++ } else Loading(words, rows = listOf(0.6f)) }
    }
}

private const val OLDER = "kirora:older"

/**
 * Pulling down from the top of [content]: when the list isn't current (offline), Kirora is asked
 * again now; otherwise the stream already keeps it so, and the pull just springs back. In the app's
 * own screen, what scrolls with the list there, such as a collapsing toolbar, moves first.
 */
@Composable
private fun PullToRefresh(view: InboxView, actions: InboxActions, frame: Frame, content: @Composable () -> Unit) {
    val palette = LocalPalette.current
    val scope = rememberCoroutineScope()
    val offline by rememberUpdatedState(view.offline)
    val pull = remember { Animatable(0f) }
    var refreshing by remember { mutableStateOf(false) }
    val reach = with(LocalDensity.current) { PULL_REACH.toPx() }
    fun refresh() {
        if (refreshing) return
        refreshing = true
        scope.launch {
            if (offline) {
                actions.retry()
                withTimeoutOrNull(REFRESH_WAIT_MS) { snapshotFlow { offline }.first { !it } }
            } else {
                delay(400)
            }
            refreshing = false
            pull.animateTo(0f)
        }
    }
    val connection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // Pushing back up takes the pull back first.
                if (available.y >= 0 || pull.value <= 0f || refreshing) return Offset.Zero
                val used = maxOf(available.y, -pull.value)
                scope.launch { pull.snapTo(pull.value + used) }
                return Offset(0f, used)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y <= 0 || source != NestedScrollSource.UserInput || refreshing) return Offset.Zero
                scope.launch { pull.snapTo(minOf(reach * 1.5f, pull.value + available.y / 2)) }
                return Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (pull.value <= 0f) return Velocity.Zero
                if (pull.value >= reach) {
                    pull.animateTo(reach)
                    refresh()
                } else {
                    pull.animateTo(0f)
                }
                return available
            }
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .nestedScroll(connection)
            .then(if (frame == Frame.PLACED) Modifier.nestedScroll(rememberNestedScrollInteropConnection()) else Modifier)
    ) {
        content()
        if (pull.value > 0f || refreshing) {
            val spin = rememberInfiniteTransition(label = "refresh")
            val turn by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "turn")
            val shown = (pull.value / reach).coerceIn(0f, 1f)
            Canvas(
                Modifier
                    .align(Alignment.TopCenter)
                    .offset { IntOffset(0, (pull.value - 40.dp.toPx()).toInt().coerceAtLeast(8.dp.roundToPx())) }
                    .size(36.dp)
                    .shadow(4.dp, CircleShape)
                    .background(palette.background, CircleShape)
                    .padding(9.dp)
                    .clearAndSetSemantics { }
            ) {
                val stroke = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round)
                if (refreshing) {
                    drawArc(palette.accent, turn, 270f, false, style = stroke)
                } else {
                    drawArc(palette.accent, -90f, 300f * shown, false, style = stroke, alpha = 0.4f + 0.6f * shown)
                }
            }
        }
    }
}

private val PULL_REACH = 72.dp
private const val REFRESH_WAIT_MS = 5_000L

/** Grey rows in the shape of messages, read as "Loading messages". */
@Composable
private fun Loading(words: InboxWords, rows: List<Float> = listOf(0.7f, 0.45f, 0.6f, 0.5f, 0.65f)) {
    val palette = LocalPalette.current
    Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = words.loading; liveRegion = LiveRegionMode.Polite }) {
        for (last in rows) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .drawBehind { drawLine(palette.line, Offset(0f, size.height - 0.5.dp.toPx()), Offset(size.width, size.height - 0.5.dp.toPx()), 1.dp.toPx()) }
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(Modifier.size(40.dp).background(palette.tile, RoundedCornerShape(10.dp)))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.fillMaxWidth(0.6f).height(14.dp).background(palette.tile, RoundedCornerShape(6.dp)))
                    Box(Modifier.fillMaxWidth(0.95f).height(12.dp).background(palette.tile, RoundedCornerShape(6.dp)))
                    Box(Modifier.fillMaxWidth(last).height(12.dp).background(palette.tile, RoundedCornerShape(6.dp)))
                }
            }
        }
    }
}

/**
 * One message: unread mark and tint, icon, whole title with when it was sent, body, picture,
 * buttons, and its options.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Entry(message: KiroraInboxMessage, look: InboxLook, words: InboxWords, actions: InboxActions) {
    val palette = LocalPalette.current
    val unreadColor = palette.color(look.unreadColor) ?: palette.accent
    // Worked out again with each update of the inbox, not each time the row is drawn.
    val sent = remember(message, words.language) { sentWhen(message.sentAt, words.language) }
    val toggle = if (message.read) words.markAsUnread else words.markAsRead
    // The unread dot and the options button are centred on the title's first line.
    var titleMiddle by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    fun Modifier.levelWithTitle(size: Dp) = offset { IntOffset(0, (titleMiddle - size.toPx() / 2).roundToInt()) }
    Box(
        Modifier
            .fillMaxWidth()
            .background(if (message.read) Color.Transparent else palette.unreadFill)
            .drawBehind { drawLine(palette.line, Offset(0f, size.height - 0.5.dp.toPx()), Offset(size.width, size.height - 0.5.dp.toPx()), 1.dp.toPx()) }
            .padding(vertical = 16.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = MESSAGE_CONTENT_END_PADDING), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.width(9.dp)) {
                if (!message.read) Box(Modifier.levelWithTitle(9.dp).size(9.dp).background(unreadColor, CircleShape))
            }
            Row(Modifier.weight(1f).padding(start = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                message.iconUrl?.let { url ->
                    val fill = message.iconBackgroundColor?.let { iconColor(palette, it) } ?: palette.tile
                    Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(fill)) {
                        Picture(url, 40.dp, Modifier.fillMaxSize(), tint = message.iconColor?.let { iconColor(palette, it) })
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            // With no body, what's next would start under the options button.
                            .padding(bottom = if (message.body == null) 4.dp else 0.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = listOfNotNull(if (message.read) message.title else words.unreadMessage(message.title), message.body, sent).joinToString(", ")
                                customActions = listOfNotNull(
                                    CustomAccessibilityAction(toggle) { actions.setRead(message.messageId, !message.read); true },
                                    if (message.deletable) CustomAccessibilityAction(words.delete) { actions.delete(message.messageId); true } else null
                                )
                            }
                            .clickable { actions.open(message.messageId, null) },
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        // Only this line makes room for the options button: what's below it goes under the button.
                        Row(Modifier.fillMaxWidth().padding(end = OPTIONS_BUTTON_END_PADDING + TOUCH + 4.dp - MESSAGE_CONTENT_END_PADDING), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BasicText(
                                message.title,
                                style = TextStyle(fontFamily = LocalInboxFont.current, color = palette.text, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = if (message.read) FontWeight.Medium else FontWeight.Bold),
                                onTextLayout = { titleMiddle = density.middleOfCapitals(it.firstBaseline, 16.sp) },
                                modifier = Modifier.weight(1f).alignByBaseline()
                            )
                            BasicText(sent, style = wordsStyle.copy(color = palette.muted, fontSize = 13.sp, lineHeight = 22.sp), modifier = Modifier.alignByBaseline())
                        }
                        message.body?.let {
                            BasicText(it, style = TextStyle(fontFamily = LocalInboxFont.current, color = palette.muted, fontSize = 15.sp, lineHeight = 22.sp))
                        }
                    }
                    message.imageUrl?.let { url ->
                        Picture(url, 600.dp, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(look.theme.borderRadius.dp)))
                    }
                    if (message.buttons.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            message.buttons.forEachIndexed { index, button ->
                                val primary = index == 0
                                val shape = RoundedCornerShape(10.dp)
                                Box(
                                    Modifier
                                        .defaultMinSize(minHeight = TOUCH)
                                        .clip(shape)
                                        .then(if (primary) Modifier.background(palette.accent, shape) else Modifier.border(1.dp, palette.accent, shape))
                                        .semantics { role = Role.Button }
                                        .clickable(null, Ripple(if (primary) palette.buttonText else palette.accent)) { actions.open(message.messageId, index) }
                                        .padding(horizontal = 16.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    BasicText(
                                        button.title,
                                        style = TextStyle(fontFamily = LocalInboxFont.current, color = if (primary) palette.buttonText else palette.accent, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        // Gone with its message, as when it's deleted on another device or someone else signs in.
        var isMenuOpen by remember { mutableStateOf(false) }
        Box(Modifier.align(Alignment.TopEnd).padding(end = OPTIONS_BUTTON_END_PADDING).levelWithTitle(TOUCH)) {
            IconButton(words.messageOptions(message.title), { isMenuOpen = true }) { Glyph(MORE, palette.muted, 20.dp, filled = true) }
            OptionsMenu(isMenuOpen, message, look, actions) { isMenuOpen = false }
        }
    }
}

/** From a message's text, picture and buttons to the end of its row, and from its options button. */
private val MESSAGE_CONTENT_END_PADDING = 16.dp
private val OPTIONS_BUTTON_END_PADDING = 4.dp

/**
 * A message's options, in a menu by its options button: mark read or unread, and delete. Back or a
 * tap outside closes it.
 */
@Composable
private fun OptionsMenu(isOpen: Boolean, message: KiroraInboxMessage, look: InboxLook, actions: InboxActions, close: () -> Unit) {
    val shown = remember { MutableTransitionState(false) }
    shown.targetState = isOpen
    if (!shown.currentState && !shown.targetState) return
    // As it was when the menu opened: what's tapped changes it while the menu fades.
    val isRead = remember { message.read }
    val palette = LocalPalette.current
    val words = look.words
    val context = LocalContext.current
    val reducedMotion = remember { prefersReducedMotion(context) }
    // A popup starts again from the phone's text size.
    val density = LocalDensity.current
    val besideButton = remember(density) { MenuPosition(screenMargin = with(density) { 8.dp.roundToPx() }) }
    Popup(besideButton, onDismissRequest = close, properties = PopupProperties(focusable = true)) {
        CompositionLocalProvider(LocalDensity provides density) {
            AnimatedVisibility(
                shown,
                enter = fadeIn(tween(MENU_ENTER_MS)) + if (reducedMotion) EnterTransition.None else scaleIn(tween(MENU_ENTER_MS), initialScale = 0.9f),
                exit = fadeOut(tween(MENU_EXIT_MS))
            ) {
                val shape = RoundedCornerShape(minOf(look.theme.borderRadius, 16).dp)
                Column(
                    Modifier
                        .widthIn(min = 160.dp, max = 280.dp)
                        .width(IntrinsicSize.Max)
                        .shadow(4.dp, shape)
                        .background(palette.background, shape)
                        // A shadow hardly shows in dark mode.
                        .border(1.dp, palette.line, shape)
                        .clip(shape)
                        .semantics { paneTitle = words.messageOptions(message.title) }
                        // In a short space, as in a small window.
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 8.dp)
                ) {
                    @Composable
                    fun MenuItem(label: String, color: Color, onClick: () -> Unit) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .semantics { role = Role.Button }
                                .clickable(enabled = isOpen) { close(); onClick() }
                                .defaultMinSize(minHeight = TOUCH)
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            BasicText(label, style = wordsStyle.copy(color = color, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium))
                        }
                    }
                    MenuItem(if (isRead) words.markAsUnread else words.markAsRead, palette.text) { actions.setRead(message.messageId, !isRead) }
                    if (message.deletable) MenuItem(words.delete, palette.error) { actions.delete(message.messageId) }
                }
            }
        }
    }
}

private const val MENU_ENTER_MS = 120
private const val MENU_EXIT_MS = 75

/** Below the button and level with its end, or above it where there's no room, [screenMargin] from the window's sides. */
internal class MenuPosition(private val screenMargin: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = if (layoutDirection == LayoutDirection.Ltr) anchorBounds.right - popupContentSize.width else anchorBounds.left
        val fitsBelow = anchorBounds.bottom + popupContentSize.height + screenMargin <= windowSize.height
        val y = if (fitsBelow) anchorBounds.bottom else anchorBounds.top - popupContentSize.height
        return IntOffset(
            x.coerceIn(screenMargin, maxOf(screenMargin, windowSize.width - popupContentSize.width - screenMargin)),
            y.coerceIn(screenMargin, maxOf(screenMargin, windowSize.height - popupContentSize.height - screenMargin))
        )
    }
}

/** Behind the panel. */
private val PANEL_COVER = Color(0x80000000)

/**
 * A decorative picture, at most [size] a side: its place is kept while it loads, so the rows below
 * don't move, and given up when it fails (format 5.6).
 */
@Composable
private fun Picture(url: String, size: Dp, modifier: Modifier, tint: Color? = null) {
    val maxPx = with(LocalDensity.current) { size.roundToPx() }
    var failed by remember(url) { mutableStateOf(false) }
    val bitmap by produceState<Bitmap?>(InAppImages.cached(url, maxPx), url, maxPx) {
        value = InAppImages.load(url, maxPx)
        failed = value == null
    }
    if (failed) return
    val loaded = bitmap ?: return Box(modifier.background(LocalPalette.current.tile))
    Image(
        loaded.asImageBitmap(),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier,
        colorFilter = tint?.let { ColorFilter.tint(it, BlendMode.SrcIn) }
    )
}

/** An icon colour (format 6.21): a hex or a name, the two optional names falling back as everywhere else. */
private fun iconColor(palette: Palette, value: String): Color? = when (value) {
    "accentSoft" -> palette.soft
    "mutedText" -> palette.muted
    "divider" -> palette.color("divider") ?: palette.text.copy(alpha = 0.15f).compositeOver(palette.background)
    else -> palette.color(value)
}

/** One of the design's 24-grid icons, stroked 1.8 with round ends, or [filled]. */
@Composable
internal fun Glyph(path: String, color: Color, size: androidx.compose.ui.unit.Dp, filled: Boolean = false, width: Float = 1.8f) {
    val shape = remember(path) { PathParser().parsePathString(path).toPath() }
    Canvas(Modifier.size(size)) {
        val scale = this.size.width / 24f
        withTransform({ scale(scale, scale, Offset.Zero) }) {
            if (filled) drawPath(shape, color)
            else drawPath(shape, color, style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

// The design's inbox icons (3 Inbox boards), on a 24 grid.
private const val BACK = "M20 12H4.5M11 5l-7 7 7 7"
private const val BACK_RIGHT_TO_LEFT = "M4 12h15.5M13 5l7 7-7 7"
private const val CLOSE = "M7 7l10 10M17 7L7 17"
private const val BELL = "M6 9a6 6 0 0 1 12 0c0 6 2.5 7 2.5 7h-17S6 15 6 9M10 20a2.2 2.2 0 0 0 4 0"
private const val ALERT = "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18M12 7.5v5M12 16.2v.3"
private const val MORE = "M10.2 5.5a1.8 1.8 0 1 0 3.6 0a1.8 1.8 0 1 0-3.6 0M10.2 12a1.8 1.8 0 1 0 3.6 0a1.8 1.8 0 1 0-3.6 0M10.2 18.5a1.8 1.8 0 1 0 3.6 0a1.8 1.8 0 1 0-3.6 0"

/**
 * When a message was sent, short, in [language], as Android words it: "Now", "5 min. ago",
 * "3 hr. ago", "Yesterday", then the day ("Mon"), the date ("2 Dec"), and the year when it isn't this one.
 */
internal fun sentWhen(sentAt: Long, language: String, now: Long = System.currentTimeMillis()): String {
    val locale = Locale.forLanguageTag(language)
    val minutes = ((now - sentAt) / 60_000L).toInt()
    val sent = Calendar.getInstance().apply { timeInMillis = sentAt }
    val today = Calendar.getInstance().apply { timeInMillis = now }
    fun dayOf(calendar: Calendar) = Calendar.getInstance().apply {
        clear()
        set(calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH), calendar.get(Calendar.DAY_OF_MONTH))
    }.timeInMillis
    // Rounded: the day the clocks change has 23 or 25 hours.
    val days = ((dayOf(today) - dayOf(sent)) / 86_400_000.0).roundToInt()
    val relative = RelativeDateTimeFormatter.getInstance(
        ULocale.forLocale(locale), null, RelativeDateTimeFormatter.Style.SHORT, DisplayContext.CAPITALIZATION_FOR_BEGINNING_OF_SENTENCE
    )
    fun ago(count: Int, unit: RelativeDateTimeFormatter.RelativeUnit) = relative.format(count.toDouble(), RelativeDateTimeFormatter.Direction.LAST, unit)
    fun pattern(skeleton: String) = DateFormat.getInstanceForSkeleton(skeleton, locale).format(Date(sentAt))
    return when {
        minutes < 1 -> relative.format(RelativeDateTimeFormatter.Direction.PLAIN, RelativeDateTimeFormatter.AbsoluteUnit.NOW)
        minutes < 60 -> ago(minutes, RelativeDateTimeFormatter.RelativeUnit.MINUTES)
        days == 0 -> ago(minutes / 60, RelativeDateTimeFormatter.RelativeUnit.HOURS)
        days == 1 -> relative.format(RelativeDateTimeFormatter.Direction.LAST, RelativeDateTimeFormatter.AbsoluteUnit.DAY)
        days < 7 -> pattern("EEE")
        sent.get(Calendar.YEAR) == today.get(Calendar.YEAR) -> pattern("dMMM")
        else -> pattern("dMMMyyyy")
    }
}
