package com.kirora.androidsdk.model

import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes

private const val DEFAULT_API_URL = "https://api.kirora.io"

/**
 * SDK configuration: [clientKey], then any options by name.
 *
 * Not a `data class`, so options can be added. The constructors' shapes are part of the binary
 * API (checked against `api/`): every shape a released version made, including Kotlin's hidden
 * one for default arguments, must still be made.
 */
public class KiroraOptions private constructor(
    /** The workspace's public key (`kirora_pk_…`), safe to ship. */
    public val clientKey: String,
    /**
     * Asks the app's server for a signed user token. Called by `identify()` without a token and
     * when Kirora refuses an expired one. One that hasn't answered after 30 seconds counts as failed.
     */
    public val fetchUserToken: (suspend () -> String?)?,
    /** Registers this device for push. Off when null. */
    public val push: KiroraPushOptions?,
    /** Collect no behavioural events, session state or influenced app opens until `setTrackingConsent(true)`. */
    public val requireTrackingConsent: Boolean,
    /** `Session Started` when a visit begins, `context.sessionId` on every event. */
    public val trackSessions: Boolean,
    /** `Application Installed`, `Application Opened`, `Application Updated` and `Application Backgrounded`. */
    public val trackAppLifecycle: Boolean,
    public val logLevel: LogLevel,
    /** Staging or a private deployment. */
    public val apiUrl: String,
    /**
     * Redacts or drops a behavioural event before it is stored or sent. Runs once per event,
     * synchronously, on a background thread, after the event's properties and context are
     * assembled. Return the event (changed or not), or null to drop it. A hook that throws, or
     * answers something that is not JSON, drops the event; only the kind of failure is logged.
     * Tracking from inside the hook is refused.
     */
    public val beforeSend: ((BeforeSendEvent) -> BeforeSendEvent?)?,
    /**
     * Called with a push's link when it is tapped (the notification's, or the tapped button's), and
     * with an in-app or inbox message's link once [linkSchemes] allows it.
     * Return `true` when the app opened it itself. Otherwise the SDK opens it: an app link or a
     * custom scheme of this app in the app, anything else with the system. Only screens that accept
     * browsable links open, as from a web page. Runs on the main thread.
     * Never called for blocked schemes (`javascript`, `file`, `content`, `intent`, `data`).
     */
    public val handleDeepLink: ((url: String) -> Boolean)?,
    /**
     * Called when Kirora can't keep the signed-in user authenticated in the background: a token
     * refresh failed ([AuthFailureReason.FETCH_FAILED]) or Kirora refused the token
     * ([AuthFailureReason.REFUSED]). Never for a failure `identify()` already throws. Events stay
     * queued; sign the user in again with `identify()`. Runs on the main thread, once per failure:
     * again only after a call with the user's token has succeeded or `identify()` was called.
     */
    public val onAuthenticationFailed: ((reason: AuthFailureReason) -> Unit)?,
    /**
     * In-app messages and the inbox. On by default, following the workspace's in-app setting;
     * [KiroraInAppOptions.enabled] `false` turns them off in this app.
     */
    public val inApp: KiroraInAppOptions,
    /**
     * `true` lets messages with custom HTML show here, in a sandboxed web view that loads only
     * HTTPS images and fonts. Without it, such a message is reported `unsupported`. The app's
     * developer decides, not the dashboard.
     */
    public val allowCustomHtml: Boolean,
    /**
     * Called when a message runs an app action, such as opening the app's chat.
     * Without it the action fails, the SDK writes to its debug log, and the message stays open
     * unless it closes itself. Runs on the main thread.
     */
    public val handleInAppAction: ((action: KiroraInAppAction) -> Unit)?,
    /**
     * Schemes an in-app message's links may open besides `https`, such as `exampleapp` or
     * `mailto`, as registered on the app's source in Kirora. `http`, `javascript`,
     * `data`, `file`, `blob`, `content` and `intent` are refused even when listed. A link with
     * another scheme is not opened, and its action fails.
     */
    public val linkSchemes: Set<String>,
    /**
     * Restyles Kirora's inbox button and panel in code, over the workspace's theme and inbox
     * settings: what's set wins, and what's left out keeps them. Change it later with
     * `Kirora.setInboxTheme`. It never changes in-app messages.
     */
    public val inboxTheme: KiroraInboxTheme?,
    /**
     * Whether in-app messages and the inbox are drawn light, dark or as the device is set. For an app
     * with its own dark-mode switch: change it later with `Kirora.setColorScheme`. An [inboxTheme]
     * with a `mode` keeps it for the inbox.
     */
    public val colorScheme: KiroraColorScheme,
    /**
     * The language your app is shown in, for the inbox's own words, such as "Mark all as read": a BCP 47
     * tag, such as `fr` or `pt-BR`. Without Kirora's words in it, they're in English. Left out, they
     * follow the languages your app declares with `android:localeConfig`, or are in English when it
     * declares none. Set it if your app translates in its own code, and change it later with
     * `Kirora.setLanguage`. An invalid tag is ignored, with a warning logged.
     */
    public val language: String?,
    @Suppress("UNUSED_PARAMETER") all: Unit
) {
    /**
     * The options 0.1.0 had, with their defaults: kept as it was, so code compiled against 0.1.0
     * still runs. Kotlin picks it when no newer option is named.
     */
    @JvmOverloads
    public constructor(
        clientKey: String,
        fetchUserToken: (suspend () -> String?)? = null,
        push: KiroraPushOptions? = null,
        requireTrackingConsent: Boolean = false,
        trackSessions: Boolean = true,
        trackAppLifecycle: Boolean = false,
        logLevel: LogLevel = LogLevel.ERROR,
        apiUrl: String = DEFAULT_API_URL,
        beforeSend: ((BeforeSendEvent) -> BeforeSendEvent?)? = null,
        handleDeepLink: ((url: String) -> Boolean)? = null,
        onAuthenticationFailed: ((reason: AuthFailureReason) -> Unit)? = null
    ) : this(
        clientKey, fetchUserToken, push, requireTrackingConsent, trackSessions, trackAppLifecycle, logLevel, apiUrl,
        beforeSend, handleDeepLink, onAuthenticationFailed, KiroraInAppOptions(), false, null, emptySet(), null,
        KiroraColorScheme.SYSTEM, null, Unit
    )

    /**
     * Every option, by name; Java uses [Builder]. Once 0.2.0 is released this shape is fixed too,
     * so an option added later needs a constructor of its own.
     */
    public constructor(
        clientKey: String,
        fetchUserToken: (suspend () -> String?)? = null,
        push: KiroraPushOptions? = null,
        requireTrackingConsent: Boolean = false,
        trackSessions: Boolean = true,
        trackAppLifecycle: Boolean = false,
        logLevel: LogLevel = LogLevel.ERROR,
        apiUrl: String = DEFAULT_API_URL,
        beforeSend: ((BeforeSendEvent) -> BeforeSendEvent?)? = null,
        handleDeepLink: ((url: String) -> Boolean)? = null,
        onAuthenticationFailed: ((reason: AuthFailureReason) -> Unit)? = null,
        inApp: KiroraInAppOptions = KiroraInAppOptions(),
        allowCustomHtml: Boolean = false,
        handleInAppAction: ((action: KiroraInAppAction) -> Unit)? = null,
        linkSchemes: Set<String> = emptySet(),
        inboxTheme: KiroraInboxTheme? = null,
        colorScheme: KiroraColorScheme = KiroraColorScheme.SYSTEM,
        language: String? = null
    ) : this(
        clientKey, fetchUserToken, push, requireTrackingConsent, trackSessions, trackAppLifecycle, logLevel, apiUrl,
        beforeSend, handleDeepLink, onAuthenticationFailed, inApp, allowCustomHtml, handleInAppAction, linkSchemes,
        inboxTheme, colorScheme, language, Unit
    )

    internal fun withClientKey(key: String) = KiroraOptions(
        clientKey = key,
        fetchUserToken = fetchUserToken,
        push = push,
        requireTrackingConsent = requireTrackingConsent,
        trackSessions = trackSessions,
        trackAppLifecycle = trackAppLifecycle,
        logLevel = logLevel,
        apiUrl = apiUrl,
        beforeSend = beforeSend,
        handleDeepLink = handleDeepLink,
        onAuthenticationFailed = onAuthenticationFailed,
        inApp = inApp,
        allowCustomHtml = allowCustomHtml,
        handleInAppAction = handleInAppAction,
        linkSchemes = linkSchemes,
        inboxTheme = inboxTheme,
        colorScheme = colorScheme,
        language = language
    )

    /** For Java: set only the options you need. Each setter returns the builder. */
    public class Builder(private val clientKey: String) {
        private var fetchUserToken: (suspend () -> String?)? = null
        private var push: KiroraPushOptions? = null
        private var requireTrackingConsent = false
        private var trackSessions = true
        private var trackAppLifecycle = false
        private var logLevel = LogLevel.ERROR
        private var apiUrl = DEFAULT_API_URL
        private var beforeSend: ((BeforeSendEvent) -> BeforeSendEvent?)? = null
        private var handleDeepLink: ((url: String) -> Boolean)? = null
        private var onAuthenticationFailed: ((reason: AuthFailureReason) -> Unit)? = null
        private var inApp = KiroraInAppOptions()
        private var allowCustomHtml = false
        private var handleInAppAction: ((action: KiroraInAppAction) -> Unit)? = null
        private var linkSchemes: Set<String> = emptySet()
        private var inboxTheme: KiroraInboxTheme? = null
        private var colorScheme = KiroraColorScheme.SYSTEM
        private var language: String? = null

        public fun fetchUserToken(fetch: (suspend () -> String?)?): Builder = apply { fetchUserToken = fetch }
        public fun push(options: KiroraPushOptions?): Builder = apply { push = options }
        public fun requireTrackingConsent(required: Boolean): Builder = apply { requireTrackingConsent = required }
        public fun trackSessions(track: Boolean): Builder = apply { trackSessions = track }
        public fun trackAppLifecycle(track: Boolean): Builder = apply { trackAppLifecycle = track }
        public fun logLevel(level: LogLevel): Builder = apply { logLevel = level }
        public fun apiUrl(url: String): Builder = apply { apiUrl = url }
        public fun beforeSend(hook: ((BeforeSendEvent) -> BeforeSendEvent?)?): Builder = apply { beforeSend = hook }
        public fun handleDeepLink(handler: ((url: String) -> Boolean)?): Builder = apply { handleDeepLink = handler }
        public fun onAuthenticationFailed(callback: ((reason: AuthFailureReason) -> Unit)?): Builder =
            apply { onAuthenticationFailed = callback }
        public fun inApp(options: KiroraInAppOptions): Builder = apply { inApp = options }
        public fun allowCustomHtml(allow: Boolean): Builder = apply { allowCustomHtml = allow }
        public fun handleInAppAction(handler: ((action: KiroraInAppAction) -> Unit)?): Builder = apply { handleInAppAction = handler }
        public fun linkSchemes(schemes: Set<String>): Builder = apply { linkSchemes = schemes }
        public fun inboxTheme(theme: KiroraInboxTheme?): Builder = apply { inboxTheme = theme }
        public fun colorScheme(scheme: KiroraColorScheme): Builder = apply { colorScheme = scheme }
        public fun language(tag: String?): Builder = apply { language = tag }

        public fun build(): KiroraOptions = KiroraOptions(
            clientKey = clientKey,
            fetchUserToken = fetchUserToken,
            push = push,
            requireTrackingConsent = requireTrackingConsent,
            trackSessions = trackSessions,
            trackAppLifecycle = trackAppLifecycle,
            logLevel = logLevel,
            apiUrl = apiUrl,
            beforeSend = beforeSend,
            handleDeepLink = handleDeepLink,
            onAuthenticationFailed = onAuthenticationFailed,
            inApp = inApp,
            allowCustomHtml = allowCustomHtml,
            handleInAppAction = handleInAppAction,
            linkSchemes = linkSchemes,
            inboxTheme = inboxTheme,
            colorScheme = colorScheme,
            language = language
        )
    }
}

/** An app action a message ran, as [KiroraOptions.handleInAppAction] receives it. */
public class KiroraInAppAction(
    /** The name agreed with the marketer, 1 to 100 characters. */
    public val action: String,
    /** The detail sent with it, up to 1,000 characters, or null. */
    public val value: String?,
    public val messageId: String,
    public val dispatchId: String
) {
    override fun toString(): String = "KiroraInAppAction(action=$action, messageId=$messageId)"
}

/**
 * In-app messages and the inbox. With [enabled] (the default), the SDK
 * keeps a stream open to Kirora while a user is signed in and the app is in the foreground,
 * unless the workspace has in-app messages off.
 */
public class KiroraInAppOptions @JvmOverloads constructor(
    /** `false` turns in-app messages and the inbox off in this app: no stream, nothing shown. */
    public val enabled: Boolean = true,
    /**
     * Starts with messages paused, so nothing covers a splash screen, until `resumeInApp()`.
     * Messages still arrive; none is shown.
     */
    public val startPaused: Boolean = false
)

/**
 * Turns push on. Kirora chooses the push app unless the workspace has several and [pushAppId]
 * names one. Everything else about push comes from Kirora; the rest here is how a notification
 * looks on this device.
 */
public class KiroraPushOptions @JvmOverloads constructor(
    public val pushAppId: String? = null,
    @DrawableRes public val smallIconResId: Int? = null,
    @ColorInt public val accentColor: Int? = null,
    public val defaultChannelId: String = "kirora_default",
    public val defaultChannelName: String = "Notifications",
    /**
     * Decides whether a push is drawn while the app is in the foreground. Return `true` to show it
     * (the default), `false` to hold it back.
     */
    public val onForegroundNotification: ((data: Map<String, String>) -> Boolean)? = null,
    /**
     * When set, Kirora only opens links whose scheme is in this set (case-insensitive, e.g.
     * `setOf("https", "myapp")`); anything else opens the app instead. Null (the default) allows
     * every scheme except the blocked ones. Does not limit what `handleDeepLink` is given.
     */
    public val allowedLinkSchemes: Set<String>? = null
)
