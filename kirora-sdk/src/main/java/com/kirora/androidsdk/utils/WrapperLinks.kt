package com.kirora.androidsdk.utils

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** How long a React Native or Flutter app has to answer: whether it handled a link, or scrolled to an element. */
internal const val WRAPPER_ANSWER_MS = 1_500L

/** Asks the plugin's [handler] about [value] across its async bridge: false when it declines, fails or doesn't answer in time. */
internal suspend fun askWrapper(handler: suspend (String) -> Boolean, value: String): Boolean =
    withTimeoutOrNull(WRAPPER_ANSWER_MS) {
        try {
            handler(value)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            KiroraLogger.e("Error in the wrapper's handler", e)
            false
        }
    } ?: false
