package com.kirora.androidsdk.utils

import android.os.Handler
import android.os.Looper

/** Runs [block] on the main thread: now when already there, else posted. A failure is logged as [failure]. */
internal fun runOnMain(failure: String, block: () -> Unit) {
    val run = {
        try {
            block()
        } catch (e: Throwable) {
            KiroraLogger.w(failure, e)
        }
    }
    if (Looper.myLooper() == Looper.getMainLooper()) run() else Handler(Looper.getMainLooper()).post { run() }
}
