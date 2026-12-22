package com.kirora.androidsdk.utils

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** How long a React Native or Flutter app has to say whether it handled a link. */
internal const val WRAPPER_ANSWER_MS = 1_500L

/** Asks the plugin's link [handler] across its async bridge: false when it declines, fails or doesn't answer in time. */
internal suspend fun askWrapper(handler: suspend (String) -> Boolean, url: String): Boolean =
    withTimeoutOrNull(WRAPPER_ANSWER_MS) {
        try {
            handler(url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            KiroraLogger.e("Error in the wrapper's deep link handler", e)
            false
        }
    } ?: false
