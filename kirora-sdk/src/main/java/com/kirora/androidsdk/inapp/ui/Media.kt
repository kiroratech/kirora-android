package com.kirora.androidsdk.inapp.ui

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import androidx.core.content.ContextCompat
import android.content.IntentFilter
import android.content.Intent
import android.content.BroadcastReceiver
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.MediaController
import android.widget.VideoView
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.LayoutModifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.google.gson.JsonParser
import com.kirora.androidsdk.inapp.Component
import com.kirora.androidsdk.inapp.Size
import com.kirora.androidsdk.ui.activity
import com.kirora.androidsdk.utils.AppLifecycle
import com.kirora.androidsdk.ui.InAppElements
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger

// ---- image (format 6.5) ----------------------------------------------------------------------

/** The most pixels a side a message's picture is decoded to: the widest message, and never too large to draw. */
private fun Density.pictureMax(): Int = minOf(1000.dp.roundToPx(), 2_048)

private sealed class Loaded {
    object Loading : Loaded()
    class Ready(val bitmap: Bitmap) : Loaded()
    object Failed : Loaded()
}

/**
 * A picture's drawn size, from the message alone: the same before its file loads, after, and
 * whatever the file's real size (format 6.5). Compose would otherwise size a column that fits its
 * content by the file. In pixels: as wide as the space up to [maxPictureWidth] (null: all of it) and [fixedHeight]
 * high, or in the proportions of [width] by [height].
 */
private data class PictureSize(val maxPictureWidth: Int?, val fixedHeight: Int?, val width: Int, val height: Int) : LayoutModifier {
    private fun heightFor(drawn: Int) = fixedHeight ?: (drawn.toLong() * height / width).toInt()

    private fun widthIn(space: Int) = if (space == Constraints.Infinity) maxPictureWidth ?: width else minOf(space, maxPictureWidth ?: space)

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        var drawnWidth = widthIn(constraints.maxWidth)
        var drawnHeight = heightFor(drawnWidth)
        if (constraints.hasBoundedHeight && drawnHeight > constraints.maxHeight) {
            // Too tall for its place: smaller in proportion, unless its height was set.
            drawnHeight = constraints.maxHeight
            if (fixedHeight == null) drawnWidth = (drawnHeight.toLong() * width / height).toInt()
        }
        val placeable = measurable.measure(Constraints.fixed(drawnWidth, drawnHeight))
        return layout(drawnWidth, drawnHeight) { placeable.place(0, 0) }
    }

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int) = 0

    // One that fills takes the width its neighbours give the column, as on the web.
    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int) = maxPictureWidth ?: 0
    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int) = heightFor(widthIn(width))
    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int) = heightFor(widthIn(width))
}

/** The drawn size is kept before the image loads; one that fails shows its alt text or nothing. */
@Composable
internal fun MessageImage(image: Component.Image, modifier: Modifier) {
    val palette = LocalPalette.current
    val display = LocalDisplay.current
    val density = LocalDensity.current
    val url = if (palette.dark) image.darkSrc ?: image.src else image.src
    val maxPx = with(density) { pictureMax() }
    val loaded by key(image.src, image.darkSrc) {
        produceState<Loaded>(InAppImages.cached(url, maxPx)?.let { Loaded.Ready(it) } ?: Loaded.Loading, url) {
            // Switched between light and dark, the picture shown stays when the other can't be loaded.
            value = InAppImages.load(url, maxPx)?.let { Loaded.Ready(it) } ?: value as? Loaded.Ready ?: Loaded.Failed
        }
    }
    LaunchedEffect(loaded is Loaded.Failed) {
        if (loaded is Loaded.Failed) display.imageFailed()
    }
    val alignment = when (image.align) {
        "center" -> Alignment.Center
        "end" -> Alignment.CenterEnd
        else -> Alignment.CenterStart
    }
    Box(modifier, contentAlignment = alignment) {
        val maxPictureWidth = when (val width = image.displayWidth) {
            is Size.Units -> with(density) { width.value.dp.roundToPx() }
            is Size.Fit -> with(density) { image.width.dp.roundToPx() }
            is Size.Fill -> null
        }
        val size = with(density) { PictureSize(maxPictureWidth, image.displayHeight?.dp?.roundToPx(), image.width.dp.roundToPx(), image.height.dp.roundToPx()) }
        var drawn = Modifier.then(size)
            .box(palette, image.borderRadius, null, null, image.borderColor, image.effects)
        val actions = image.actions
        drawn = when {
            image.alt == null -> drawn.clearAndSetSemantics {}
            actions != null -> drawn.semantics {
                contentDescription = image.alt
                role = Role.Button
            }
            else -> drawn.semantics {
                contentDescription = image.alt
                role = Role.Image
            }
        }
        if (actions != null && image.id != null) drawn = drawn.clickable { display.activate(image.id, actions) }
        // Faintly filled until it loads; one that fails shows its description on accentSoft,
        // or stays faint without one (the Blocks board).
        val fill = when {
            loaded is Loaded.Ready -> Color.Transparent
            loaded is Loaded.Failed && image.alt != null -> palette.soft
            else -> palette.text.copy(alpha = 0.08f)
        }
        Box(drawn.background(fill), contentAlignment = Alignment.Center) {
            when (val state = loaded) {
                is Loaded.Ready -> Image(
                    bitmap = state.bitmap.asImageBitmap(),
                    contentDescription = null,
                    // A one-colour icon in the theme's colour, keeping its transparency (format 6.21).
                    colorFilter = image.tintColor?.let { palette.color(it) }?.let { ColorFilter.tint(it, BlendMode.SrcIn) },
                    contentScale = if (image.displayHeight != null && image.contain) ContentScale.Fit else ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                is Loaded.Failed -> image.alt?.let {
                    BasicText(it, style = composeText(com.kirora.androidsdk.inapp.TextStyle(null, null, null, null, null, null, false, false), 14, androidx.compose.ui.text.font.FontWeight.Normal, 1.43f, palette.muted, palette.theme.fontFamily).copy(textAlign = TextAlign.Center), modifier = Modifier.padding(16.dp))
                }
                else -> Unit
            }
        }
    }
}

// ---- video (format 6.11) ---------------------------------------------------------------------

/** The customer asked for less motion, or the device saves data: nothing starts by itself (format 6.11, 12.2). */
internal fun prefersReducedMotion(context: Context): Boolean {
    val reduced = runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    val saving = runCatching {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        connectivity?.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
    }.getOrDefault(false)
    return reduced || saving
}

@Composable
internal fun MessageVideo(video: Component.Video, modifier: Modifier) {
    val palette = LocalPalette.current
    val display = LocalDisplay.current
    val context = LocalContext.current
    var started by remember(video.id) { mutableStateOf(false) }
    var failed by remember(video.id) { mutableStateOf(false) }
    var pausedByCustomer by remember(video.id) { mutableStateOf(false) }
    var halfVisible by remember(video.id) { mutableStateOf(false) }
    val view = LocalView.current
    val ratio = video.width.toFloat() / video.height
    var box = when (val width = video.displayWidth) {
        is Size.Units -> Modifier.widthIn(max = width.value.dp).fillMaxWidth()
        else -> Modifier.fillMaxWidth()
    }
    box = box.aspectRatio(ratio).clip(shape(video.borderRadius)).background(Color.Black)
        .onGloballyPositioned { coordinates ->
            val bounds = coordinates.boundsInWindow()
            val height = coordinates.size.height.toFloat()
            val window = InAppElements.visibleFrameInWindow(view)
            val top = maxOf(bounds.top, window.top.toFloat())
            val bottom = minOf(bounds.bottom, window.bottom.toFloat())
            halfVisible = height > 0 && (bottom - top) >= height / 2
        }
    // Autoplay, silent, only for a file, only at least half in view, never after a pause, never when calm (format 6.11).
    // Android 7's player always takes the sound from other apps, silent or not, so there it waits to be played.
    val autoplay = video.autoplay && video.fileUrl != null && !pausedByCustomer && !failed && !prefersReducedMotion(context) &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
    LaunchedEffect(autoplay, halfVisible) {
        if (autoplay && halfVisible) started = true
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        Box(box, contentAlignment = Alignment.Center) {
            if (!started || failed) {
                Poster(video, playable = !failed) { started = true }
            } else if (video.fileUrl != null) {
                FilePlayer(
                    video = video,
                    muted = video.autoplay && !pausedByCustomer,
                    visible = halfVisible || !video.autoplay,
                    onPaused = { pausedByCustomer = true },
                    onFailed = {
                        failed = true
                        display.videoFailed()
                    }
                )
            } else {
                ServicePlayer(video) {
                    failed = true
                    display.videoFailed()
                }
            }
        }
    }
    // A service's player reports nothing back: its first play is the customer's tap.
    LaunchedEffect(started) {
        if (started && video.fileUrl == null) display.video(video.id, started = true)
    }
}

/** The poster with a play button; no video is downloaded until it's played (format 6.11). */
@Composable
private fun Poster(video: Component.Video, playable: Boolean, play: () -> Unit) {
    val palette = LocalPalette.current
    val display = LocalDisplay.current
    val density = LocalDensity.current
    val maxPx = with(density) { pictureMax() }
    val loaded by produceState<Bitmap?>(InAppImages.cached(video.poster, maxPx), video.poster) {
        value = InAppImages.load(video.poster, maxPx)
    }
    var modifier = Modifier.fillMaxSize()
    modifier = if (playable) {
        modifier.semantics {
            contentDescription = "${display.words.play}: ${video.label}"
            role = Role.Button
        }.clickable(onClick = play)
    } else {
        modifier.semantics { contentDescription = video.label }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        loaded?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        if (playable) {
            // A circle 56 wide in the accent colour, its symbol in buttonText (format 8.4).
            Box(Modifier.size(56.dp).background(palette.accent, CircleShape), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(22.dp)) {
                    val path = Path().apply {
                        moveTo(size.width * 0.25f, size.height * 0.1f)
                        lineTo(size.width * 0.95f, size.height * 0.5f)
                        lineTo(size.width * 0.25f, size.height * 0.9f)
                        close()
                    }
                    drawPath(path, palette.buttonText)
                }
            }
        }
    }
}

/** Plays an MP4 file with controls to pause, turn the sound on and off, and view it full screen. */
@Composable
private fun FilePlayer(video: Component.Video, muted: Boolean, visible: Boolean, onPaused: () -> Unit, onFailed: () -> Unit) {
    val palette = LocalPalette.current
    val display = LocalDisplay.current
    val hostView = LocalView.current
    val lifecycle = remember(hostView) { screenLifecycle(hostView) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var silent by remember { mutableStateOf(muted) }
    var playing by remember { mutableStateOf(true) }
    var position by remember { mutableIntStateOf(0) }
    val latestVisible by rememberUpdatedState(visible)
    val holder = remember { arrayOfNulls<VideoView>(1) }
    val audio = remember(hostView) { hostView.context.getSystemService(AudioManager::class.java) }
    /** Its full-screen window, which goes with the message. */
    val large = remember { arrayOfNulls<LargeVideo>(1) }
    val focus = remember {
        AudioManager.OnAudioFocusChangeListener { change ->
            // Another app has the sound now: silent here until the customer turns it on again.
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                silent = true
                player?.let { runCatching { it.setVolume(0f, 0f) } }
                large[0]?.silence()
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            holder[0] = null
            large[0]?.dismiss()
            @Suppress("DEPRECATION")
            audio?.abandonAudioFocus(focus)
        }
    }
    fun volume() = player?.let { runCatching { it.setVolume(if (silent) 0f else 1f, if (silent) 0f else 1f) } }
    // Asked for here, not by the player, to hear when another app takes it. A silent video leaves it alone (format 6.11).
    // Given back while it's paused, out of view or in the background, so the other app's sound returns.
    fun soundFocus(foreground: Boolean = true) {
        @Suppress("DEPRECATION")
        if (silent || !playing || !foreground || !(latestVisible || large[0] != null)) audio?.abandonAudioFocus(focus)
        else audio?.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
    }
    LaunchedEffect(silent, playing, visible) { soundFocus() }
    // Headphones unplugged: silent, rather than out loud.
    DisposableEffect(silent) {
        if (silent) return@DisposableEffect onDispose { }
        val unplugged = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                silent = true
                volume()
                large[0]?.silence()
            }
        }
        val app = hostView.context.applicationContext
        ContextCompat.registerReceiver(app, unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { app.unregisterReceiver(unplugged) }
    }
    AndroidView(
        factory = { context ->
            PlayerView(context, onHidden = { position = it }).apply {
                holder[0] = this
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE)
                setOnPreparedListener { mp ->
                    player = mp
                    mp.setVolume(if (silent) 0f else 1f, if (silent) 0f else 1f)
                    if (position > 0) seekTo(position)
                    if (playing && latestVisible && large[0] == null) start()
                }
                // Started once its first picture shows, not when asked to play (format 15.2).
                setOnInfoListener { _, what, _ ->
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) display.video(video.id, started = true)
                    false
                }
                // Looped here rather than by the player, which never says it reached the end.
                setOnCompletionListener {
                    display.video(video.id, started = false)
                    if (video.loop) {
                        seekTo(0)
                        start()
                    } else {
                        hasEnded = true
                        playing = false
                    }
                }
                setOnErrorListener { _, _, _ ->
                    onFailed()
                    true
                }
                setVideoURI(android.net.Uri.parse(video.fileUrl))
            }
        },
        modifier = Modifier.fillMaxSize(),
        onRelease = { it.stopPlayback() }
    )
    // Stopped when it scrolls mostly out of view, when the app goes to the background, and when it goes.
    LaunchedEffect(visible) {
        val view = holder[0] ?: return@LaunchedEffect
        if (!visible && view.isPlaying) view.pause() else if (visible && playing && player != null && !view.isPlaying) view.start()
    }
    DisposableEffect(lifecycle) {
        if (lifecycle == null) return@DisposableEffect onDispose { }
        val observer = LifecycleEventObserver { _, event ->
            val view = holder[0] ?: return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    if (view.isPlaying) view.pause()
                    soundFocus(foreground = false)
                }
                // Back in the foreground: on again, if the customer hadn't paused it and it's in view.
                Lifecycle.Event.ON_START -> {
                    if (playing && latestVisible && player != null && large[0] == null && !view.isPlaying) view.start()
                    soundFocus()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    Row(
        Modifier.fillMaxSize().padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalAlignment = Alignment.Bottom
    ) {
        VideoButton(if (playing) display.words.pause else display.words.play, if (playing) "\u275A\u275A" else "\u25B6") {
            val view = holder[0] ?: return@VideoButton
            if (view.isPlaying) {
                view.pause()
                playing = false
                onPaused()
            } else {
                view.start()
                playing = true
            }
        }
        VideoButton(if (silent) display.words.soundOn else display.words.soundOff, if (silent) "\uD83D\uDD07" else "\uD83D\uDD0A") {
            silent = !silent
            volume()
        }
        VideoButton(display.words.fullScreen, "\u26F6") {
            val view = holder[0] ?: return@VideoButton
            position = view.currentPosition
            view.pause()
            display.covered(true)
            large[0] = openFullScreenVideo(
                view.context, video, position, silent, display.words.exitFullScreen,
                onEnded = { display.video(video.id, started = false) },
                onFailed = onFailed
            ) { leftAt, wasPlaying ->
                large[0] = null
                display.covered(false)
                position = leftAt
                if (holder[0] == null) return@openFullScreenVideo
                view.seekTo(leftAt)
                playing = wasPlaying
                if (wasPlaying) view.start() else onPaused()
            }
        }
    }
}

/** A round control over the video, named for TalkBack, 48 across (format 16). */
@Composable
private fun VideoButton(label: String, glyph: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(TOUCH)
            .background(Color.Black.copy(alpha = 0.55f), CircleShape)
            .semantics {
                contentDescription = label
                role = Role.Button
            }
            .clip(CircleShape)
            .clickable(null, Ripple(Color.White), onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        BasicText(
            glyph,
            style = androidx.compose.ui.text.TextStyle(color = Color.White)
        )
    }
}

/** A player that says where it was as it's hidden: Android forgets the place when the app goes to the background. */
private class PlayerView(context: Context, private val onHidden: (Int) -> Unit) : VideoView(context) {
    /** Asked to play and not paused since, by its own controls or in code. */
    var shouldPlay = true

    /** It played to its end, and hasn't been started or moved since. */
    var hasEnded = false

    override fun start() {
        shouldPlay = true
        hasEnded = false
        super.start()
    }

    override fun pause() {
        shouldPlay = false
        super.pause()
    }

    override fun seekTo(position: Int) {
        hasEnded = false
        super.seekTo(position)
    }

    /** Where to go on from: the start again once it has ended; null while no video is ready, whose length is then -1. */
    fun resumePosition(): Int? = if (duration < 0) null else if (hasEnded) 0 else currentPosition

    override fun onWindowVisibilityChanged(visibility: Int) {
        if (visibility != View.VISIBLE) resumePosition()?.let(onHidden)
        super.onWindowVisibilityChanged(visibility)
    }
}

/**
 * Android's own video controls. Their window leaves the focus to the video's: otherwise, while they
 * stay up over a paused video, they'd take every Back and the customer couldn't leave.
 */
private class VideoControls(context: Context) : MediaController(context) {
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val params = rootView.layoutParams as? WindowManager.LayoutParams ?: return
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        context.getSystemService(WindowManager::class.java)?.updateViewLayout(rootView, params)
    }
}

/** A video's full-screen window. */
internal class LargeVideo(private val dialog: Dialog) {
    var player: MediaPlayer? = null
    var silent = false

    fun volume() = player?.let { runCatching { it.setVolume(if (silent) 0f else 1f, if (silent) 0f else 1f) } }

    fun silence() {
        silent = true
        volume()
    }

    fun dismiss() = dialog.dismiss()
}

/**
 * The video on its own over the whole screen, from [position]. [onEnded] is told each time it
 * reaches its end, and [onFailed] once it has closed because it can't play; [onClosed] gets where it
 * was left, and whether it was still playing.
 */
internal fun openFullScreenVideo(
    context: Context,
    video: Component.Video,
    position: Int,
    silent: Boolean,
    closeLabel: String,
    onEnded: () -> Unit,
    onFailed: () -> Unit,
    onClosed: (Int, Boolean) -> Unit
): LargeVideo {
    val dialog = Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
    val large = LargeVideo(dialog).also { it.silent = silent }
    var from = position
    val player = PlayerView(context, onHidden = { from = it })
    val frame = FrameLayout(context).apply {
        addView(player, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, android.view.Gravity.CENTER))
        contentDescription = video.label
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) player.setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE)
    player.setMediaController(VideoControls(context).apply { setAnchorView(frame) })
    player.setOnPreparedListener { mp ->
        large.player = mp
        large.volume()
        player.seekTo(from)
        // Prepared again as the app comes back: a pause is kept.
        if (player.shouldPlay) player.start()
    }
    // Looped here, as in the message: a looping player never says it reached the end.
    player.setOnCompletionListener {
        onEnded()
        from = 0
        if (video.loop) {
            player.seekTo(0)
            player.start()
        } else {
            player.hasEnded = true
            player.shouldPlay = false
        }
    }
    // Without this, Android shows an error dialog of its own.
    player.setOnErrorListener { _, _, _ ->
        dialog.dismiss()
        onFailed()
        true
    }
    player.setVideoURI(android.net.Uri.parse(video.fileUrl))
    dialog.setContentView(frame)
    dialog.setOnDismissListener {
        val leftAt = player.resumePosition() ?: from
        player.stopPlayback()
        onClosed(leftAt, player.shouldPlay)
    }
    dialog.window?.decorView?.contentDescription = closeLabel
    dialog.show()
    return large
}

/** The app's screen's, or the whole app's: a modal's window has its own, which goes on in the background. */
private fun screenLifecycle(view: View): Lifecycle =
    (view.context.activity() as? LifecycleOwner)?.lifecycle ?: AppLifecycle.get()

/** A YouTube or Vimeo video in that service's own player, contacted only once it's played (format 6.11). */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ServicePlayer(video: Component.Video, onFailed: () -> Unit) {
    val url = when (video.service) {
        "youtube" -> "https://www.youtube-nocookie.com/embed/${video.videoId}?autoplay=1&playsinline=1"
        else -> "https://player.vimeo.com/video/${video.videoId}?autoplay=1${video.videoHash?.let { "&h=$it" }.orEmpty()}"
    }
    val hostView = LocalView.current
    val lifecycle = remember(hostView) { screenLifecycle(hostView) }
    val display = LocalDisplay.current
    val holder = remember { arrayOfNulls<WebView>(1) }
    val large = remember { arrayOfNulls<Dialog>(1) }
    // Its sound stops when the app goes to the background.
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> holder[0]?.onPause()
                Lifecycle.Event.ON_START -> holder[0]?.onResume()
                else -> Unit
            }
        }
        lifecycle?.addObserver(observer)
        onDispose {
            lifecycle?.removeObserver(observer)
            large[0]?.dismiss()
        }
    }
    AndroidView(
        factory = { context ->
            WebView(context).apply {
                holder[0] = this
                settings.javaScriptEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.domStorageEnabled = true
                settings.setSupportMultipleWindows(false)
                contentDescription = video.label
                webViewClient = object : WebViewClient() {
                    // The player stays on its own page: a link out opens nothing here.
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = request.isForMainFrame

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) onFailed()
                    }

                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                        if (request.isForMainFrame) onFailed()
                    }

                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        holder.release(view)
                        onFailed()
                        return true
                    }
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                        large[0]?.dismiss()
                        large[0] = Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
                            setContentView(view)
                            setOnDismissListener {
                                large[0] = null
                                display.covered(false)
                                callback.onCustomViewHidden()
                            }
                            show()
                        }
                        display.covered(true)
                    }

                    override fun onHideCustomView() {
                        large[0]?.dismiss()
                    }
                }
                // YouTube refuses a player that doesn't say which app it's in.
                loadUrl(url, mapOf("Referer" to "https://${context.packageName}"))
            }
        },
        modifier = Modifier.fillMaxSize(),
        onRelease = { holder.release(it) }
    )
}

/**
 * Destroys [view], once. Also when its renderer crashed or was ended for its memory: Android ends
 * the app unless the view is given up.
 */
private fun Array<WebView?>.release(view: WebView) {
    if (this[0] !== view) return
    this[0] = null
    (view.parent as? ViewGroup)?.removeView(view)
    view.stopLoading()
    view.destroy()
}

// ---- html (format 6.10, 17.4) ----------------------------------------------------------------

/** What a document may load: images and fonts over HTTPS, nothing else (format 17.4). */
private const val CONTENT_POLICY = "default-src 'none'; img-src https: data:; font-src https: data:; style-src 'unsafe-inline'; script-src 'unsafe-inline'; form-action 'none'"

/**
 * A web view that knows when the customer last used it: a tap, Enter or Space on a keyboard, or an
 * accessibility service such as TalkBack, none of which the document can make up.
 */
private class HtmlView private constructor(private val themed: ContextThemeWrapper, private var dark: Boolean) : WebView(themed) {
    constructor(context: Context, dark: Boolean) : this(ContextThemeWrapper(context, themeFor(dark)), dark)

    /**
     * What the document's `prefers-color-scheme` answers, which a web view takes from its theme: as
     * the message around it is drawn, or a page with no background of its own couldn't be read.
     */
    fun follow(dark: Boolean) {
        if (this.dark == dark) return
        this.dark = dark
        themed.setTheme(themeFor(dark))
        // The web view reads its theme again.
        dispatchConfigurationChanged(resources.configuration)
    }

    @Volatile private var usedAt = 0L

    /** Within the last second, so what the document asks for now comes from it (format 17.4). */
    val usedJustNow: Boolean get() = usedAt != 0L && SystemClock.uptimeMillis() - usedAt < 1_000L

    private fun used() {
        usedAt = SystemClock.uptimeMillis()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) used()
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode in ACTIVATING) used()
        return super.dispatchKeyEvent(event)
    }

    private var pageNodes: AccessibilityNodeProvider? = null
    private var nodes: AccessibilityNodeProvider? = null

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider? {
        val page = super.getAccessibilityNodeProvider()
        if (page !== pageNodes) {
            pageNodes = page
            nodes = page?.let(::Nodes)
        }
        return nodes
    }

    /** The page's own nodes, noting a click on one. */
    private inner class Nodes(private val page: AccessibilityNodeProvider) : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(id: Int): AccessibilityNodeInfo? = page.createAccessibilityNodeInfo(id)

        override fun performAction(id: Int, action: Int, arguments: Bundle?): Boolean {
            if (action == AccessibilityNodeInfo.ACTION_CLICK) used()
            return page.performAction(id, action, arguments)
        }

        override fun findAccessibilityNodeInfosByText(text: String, id: Int): List<AccessibilityNodeInfo>? =
            page.findAccessibilityNodeInfosByText(text, id)

        override fun findFocus(focus: Int): AccessibilityNodeInfo? = page.findFocus(focus)

        @RequiresApi(Build.VERSION_CODES.O)
        override fun addExtraDataToAccessibilityNodeInfo(id: Int, info: AccessibilityNodeInfo, key: String, arguments: Bundle?) =
            page.addExtraDataToAccessibilityNodeInfo(id, info, key, arguments)
    }

    private companion object {
        fun themeFor(dark: Boolean) = if (dark) android.R.style.Theme_DeviceDefault else android.R.style.Theme_DeviceDefault_Light

        val ACTIVATING = setOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_DPAD_CENTER)
    }
}

/**
 * A custom HTML document in its sandbox (format 17.4): no network but HTTPS images and fonts, fetched
 * without cookies; no storage, files or navigation; and `kirora.perform(action)` its only bridge.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun HtmlDocument(html: Component.Html, modifier: Modifier) {
    val display = LocalDisplay.current
    val density = LocalDensity.current
    var contentHeight by remember(html.id) { mutableIntStateOf(0) }
    val height = html.height?.dp ?: with(density) { contentHeight.toDp() }.coerceAtLeast(1.dp)
    val latestDisplay by rememberUpdatedState(display)
    val holder = remember { arrayOfNulls<WebView>(1) }
    val dark = LocalPalette.current.dark
    AndroidView(
        factory = { context ->
            HtmlView(context, dark).apply {
                holder[0] = this
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.javaScriptCanOpenWindowsAutomatically = false
                settings.setSupportMultipleWindows(false)
                settings.cacheMode = WebSettings.LOAD_NO_CACHE
                settings.setGeolocationEnabled(false)
                settings.textZoom = (context.resources.configuration.fontScale * 100).toInt()
                isVerticalScrollBarEnabled = html.height != null
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                contentDescription = html.title
                addJavascriptInterface(object {
                    private val waitingActions = AtomicInteger()
                    private val waitingHeight = AtomicInteger(NO_HEIGHT)

                    @JavascriptInterface
                    fun perform(json: String) {
                        // A script that calls it without end mustn't keep the app's main thread busy.
                        if (waitingActions.get() >= HTML_WAITING_ACTIONS) return
                        waitingActions.incrementAndGet()
                        val tapped = usedJustNow
                        val action = runCatching { JsonParser.parseString(json) }.getOrNull()
                        post {
                            waitingActions.decrementAndGet()
                            latestDisplay.htmlAction(html.id, action, tapped)
                        }
                    }

                    @JavascriptInterface
                    fun height(value: Int) {
                        // Only the latest counts, set once for any that came meanwhile.
                        if (waitingHeight.getAndSet(value.coerceIn(0, HTML_MAX_HEIGHT)) != NO_HEIGHT) return
                        post { contentHeight = with(density) { waitingHeight.getAndSet(NO_HEIGHT).dp.roundToPx() } }
                    }
                }, "KiroraBridge")
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        // The document itself, which the web view asks for as data. It can't go anywhere else.
                        if (request.isForMainFrame && request.url.scheme in setOf("about", "data")) return null
                        return fetchAsset(request) ?: WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        latestDisplay.htmlLoaded(html.id)
                    }

                    // The web view would show its own error page.
                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) latestDisplay.htmlFailed()
                    }

                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                        if (request.isForMainFrame) latestDisplay.htmlFailed()
                    }

                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        holder.release(view)
                        latestDisplay.htmlFailed()
                        return true
                    }
                }
                loadDataWithBaseURL("about:blank", sandboxed(html.html), "text/html", "utf-8", null)
            }
        },
        modifier = modifier.fillMaxWidth().height(height),
        update = { webView -> if (holder[0] === webView) webView.follow(dark) },
        onRelease = { webView ->
            if (holder[0] === webView) webView.removeJavascriptInterface("KiroraBridge")
            holder.release(webView)
        }
    )
}

/**
 * Reports the document's height, and again as it changes: where its lowest element ends, as one
 * whose page is as tall as its view (`height: 100%`) would stay as short as that starts. What an
 * element's `overflow` hides doesn't count, such as a closed section; the page's own does.
 *
 * One sized by its view (`100vh`) and a little more would grow for ever, by as much each time its
 * view does: it stops after three. One shorter only because its view is (`90vh`) would shrink for
 * ever, so that isn't reported.
 */
private const val HEIGHT_SCRIPT = "addEventListener('load',function(){" +
    "var viewChanged=false,width=innerWidth,shown=0,grew=0,echoes=0;" +
    "var report=function(){" +
    "var page=document.documentElement,lowest=0;" +
    "(function measure(element,limit){" +
    "var end=Math.min(limit,element.getBoundingClientRect().bottom+scrollY);lowest=Math.max(lowest,end);" +
    // A closed <details> still gives its hidden content a size.
    "var hides=element!==page&&element!==document.body&&(getComputedStyle(element).overflowY!=='visible'||" +
    "element.tagName==='DETAILS'&&!element.open);" +
    "for(var child of element.children)measure(child,hides?end:limit);" +
    "})(page,1/0);" +
    "var height=Math.min(page.scrollHeight,Math.ceil(lowest)),growth=height-shown;" +
    // Within 1, as the view's height is rounded to whole pixels.
    "echoes=(viewChanged||echoes>2)&&growth>0&&Math.abs(growth-grew)<=1?echoes+1:0;" +
    "if((height>0||shown>0)&&echoes<3&&!(viewChanged&&growth<0)){shown=height;grew=growth;KiroraBridge.height(height);}};" +
    "report();" +
    "addEventListener('resize',function(){viewChanged=width===innerWidth;width=innerWidth;" +
    "requestAnimationFrame(function(){setTimeout(function(){viewChanged=false;});});});" +
    "if(window.ResizeObserver){new ResizeObserver(report).observe(document.documentElement);}});"

/** The document with its content policy first, and the bridge and height report added. */
internal fun sandboxed(document: String): String {
    val head = "<meta http-equiv=\"Content-Security-Policy\" content=\"$CONTENT_POLICY\">" +
        "<script>window.kirora={perform:function(a){KiroraBridge.perform(JSON.stringify(a));}};" +
        HEIGHT_SCRIPT + "</script>"
    // First, before anything of the document's own: the parser puts it in the head, so the policy
    // holds before any of the document's scripts run. After a doctype only, which must stay first:
    // one with none gets the usual one, or it would be laid out by the rules of old pages.
    val doctype = Regex("^\\uFEFF?\\s*<!doctype[^>]*>", RegexOption.IGNORE_CASE).find(document)?.value
        ?: return "<!doctype html>$head$document"
    return doctype + head + document.removePrefix(doctype)
}

/** How many actions of a document may wait for the main thread at once; any more are ignored. */
private const val HTML_WAITING_ACTIONS = 20

private const val NO_HEIGHT = -1

/** As tall as a document may be, in dp: the most the format lets one ask for. */
private const val HTML_MAX_HEIGHT = 2_000

/** The largest image or font custom HTML may load. */
private const val HTML_ASSET_MAX = 2L shl 20

/** An HTTPS image or font, fetched without cookies; anything else is refused. */
private fun fetchAsset(request: WebResourceRequest): WebResourceResponse? {
    val url = request.url.toString()
    if (request.method != "GET" || !url.startsWith("https://", ignoreCase = true)) return null
    return try {
        val (mediaType, bytes) = InAppImages.fetchAtMost(url, HTML_ASSET_MAX) ?: return null
        val type = mediaType?.let { "${it.type}/${it.subtype}" } ?: return null
        val asset = type.startsWith("image/") || type.startsWith("font/") || type.contains("font")
        // Allowed for any page: a font is refused otherwise, as the document has no address of its own.
        if (asset) WebResourceResponse(type, null, 200, "OK", mapOf("Access-Control-Allow-Origin" to "*"), ByteArrayInputStream(bytes)) else null
    } catch (_: Exception) {
        null
    }
}

