package com.kirora.androidsdk.model

/** What happened to an in-app message, as `addInAppListener` hears it. */
public enum class KiroraInAppEventType {
    /** It has been in view for a second, or the customer used it sooner. */
    SHOWN,

    /** The customer activated a component with actions; [KiroraInAppEvent.componentId] names it. */
    CLICKED,

    /** The customer closed it, or it closed by itself. */
    DISMISSED,

    /**
     * It can't be shown, or closed because it failed; [KiroraInAppEvent.reason] is `invalid`,
     * `htmlFailed` or `unsupported`.
     */
    FAILED
}

/**
 * A signal about an in-app message: never its content or the customer's answers. Kirora's
 * listeners can't change what the SDK does: links go to `handleDeepLink`, app actions to
 * `handleInAppAction`.
 */
public class KiroraInAppEvent internal constructor(
    public val type: KiroraInAppEventType,
    public val messageId: String,
    public val dispatchId: String,
    /** The component activated, for [KiroraInAppEventType.CLICKED]. */
    public val componentId: String?,
    /** Why it failed, for [KiroraInAppEventType.FAILED]. */
    public val reason: String?,
    /** Keys and words the marketer set for the app's own code; empty when it has none. */
    public val extras: Map<String, String>
) {
    override fun toString(): String = "KiroraInAppEvent(type=$type, messageId=$messageId, componentId=$componentId, reason=$reason)"
}
