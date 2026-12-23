package com.kirora.androidsdk.inapp

import com.kirora.androidsdk.identity.Identity
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * What in-app saved in [directory] while it was on, in an app that has it off now. The customer's
 * unsent answers wait for it to be on again; the rest has no use and is deleted. Sends nothing.
 */
internal class InAppLeftovers(
    private val directory: File,
    identity: Identity,
    private val scope: CoroutineScope,
    io: CoroutineDispatcher,
    trackingAllowed: () -> Boolean,
    clock: () -> Long
) {
    private val reports = InAppReports(
        file = JsonFile(File(directory, InAppManager.REPORTS_FILE)),
        api = { null },
        identity = identity,
        scope = scope,
        io = io,
        trackingAllowed = trackingAllowed,
        onAuthFailure = { _, _ -> },
        clock = clock
    ).apply { stop() }

    /** At start. */
    fun clean() {
        scope.launch { deleteAllButReports() }
        reports.keepOnlyAnswers()
    }

    /** Signed out: nothing stays, answers included. */
    fun signedOut() {
        reports.forgetAll()
        scope.launch { deleteAllButReports() }
    }

    /** Tracking consent was withdrawn, or refused at start. */
    fun trackingRefused() = reports.forgetTracking()

    private fun deleteAllButReports() {
        // By prefix: an atomic file has a second one beside it while it's written.
        directory.listFiles()?.forEach { if (!it.name.startsWith(InAppManager.REPORTS_FILE)) it.deleteRecursively() }
    }
}
