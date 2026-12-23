package com.kirora.androidsdk.inapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** A visit is one Kirora session, kept across relaunches (sdk-interface.md, "In-app messages" → "Visits"). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
internal class InAppVisitTest {
    @get:Rule
    val folder = TemporaryFolder()

    private var session: String? = "session-1"
    private val file: File by lazy { File(folder.root, "visit.json") }

    /** One run of the app. */
    private fun run() = InAppVisit(JsonFile(file), { session })

    @Test
    fun aBannerIsShownOnceInASession() {
        val visit = run()
        assertFalse(visit.hasShown("banner"))
        visit.noteShown("banner")
        assertTrue(visit.hasShown("banner"))
    }

    @Test
    fun aRelaunchInsideTheSessionIsTheSameVisit() {
        run().noteShown("banner")
        assertTrue(run().hasShown("banner"))
    }

    @Test
    fun theMainThreadNeverReadsTheSavedVisitAndLosesNothingOfIt() {
        run().noteShown("banner")
        val relaunched = run()
        relaunched.checkIfLoaded()
        relaunched.timingChanged()
        assertTrue(relaunched.hasShown("banner"))
    }

    @Test
    fun aRelaunchWaitsForTheSessionToBeRestored() {
        run().noteShown("banner")
        session = null
        val relaunched = run()
        assertFalse("not known yet", relaunched.hasShown("banner"))
        session = "session-1"
        assertTrue(relaunched.hasShown("banner"))
    }

    @Test
    fun aRelaunchInANewSessionIsANewVisit() {
        run().noteShown("banner")
        session = "session-2"
        assertFalse(run().hasShown("banner"))
    }

    @Test
    fun theInactivityTimeoutStartsANewVisit() {
        val visit = run()
        visit.noteShown("banner")
        session = "session-2"
        assertTrue("a new visit", visit.check())
        assertFalse(visit.hasShown("banner"))
    }

    @Test
    fun givingConsentCarriesTheRunsVisitOn() {
        session = null
        val visit = run()
        visit.noteShown("banner")
        session = "session-1"
        assertFalse(visit.check())
        assertTrue(visit.hasShown("banner"))
        // And it's kept with that session from now on.
        assertTrue(run().hasShown("banner"))
    }

    @Test
    fun withdrawingConsentCarriesTheVisitOn() {
        val visit = run()
        visit.noteShown("banner")
        // Withdrawing ends the SDK's session.
        session = null
        assertFalse(visit.check())
        assertTrue(visit.hasShown("banner"))
        assertFalse("nothing stays on the device", file.exists())
        // Given again, a new session starts: still the same visit.
        session = "session-2"
        assertFalse(visit.check())
        assertTrue(visit.hasShown("banner"))
    }

    @Test
    fun signingOutStartsANewVisit() {
        val visit = run()
        visit.noteShown("banner")
        visit.ended()
        assertFalse(visit.hasShown("banner"))
        assertFalse(run().hasShown("banner"))
    }

    private class FakeTiming : VisitTiming {
        var clocks: com.google.gson.JsonObject? = null
        override fun snapshot() = clocks
        override fun restore(saved: com.google.gson.JsonObject) {
            clocks = saved
        }
        override fun clear() {
            clocks = null
        }
    }

    @Test
    fun theTimingIsKeptWithTheSession() {
        val first = FakeTiming()
        val visit = InAppVisit(JsonFile(file), { session }, timing = first)
        visit.load()
        first.clocks = com.google.gson.JsonParser.parseString("""{"m1":{"counted":2000,"triggered":true}}""").asJsonObject
        visit.timingChanged()
        val second = FakeTiming()
        InAppVisit(JsonFile(file), { session }, timing = second).check()
        assertTrue(second.clocks.toString().contains("\"counted\":2000"))
        // Another session: nothing restored.
        session = "session-2"
        val third = FakeTiming()
        InAppVisit(JsonFile(file), { session }, timing = third).check()
        assertTrue(third.clocks == null)
    }

    @Test
    fun aNewVisitClearsTheTimingBeforeSavingIt() {
        val timing = FakeTiming()
        val visit = InAppVisit(JsonFile(file), { session }, timing = timing)
        visit.load()
        timing.clocks = com.google.gson.JsonParser.parseString("""{"m1":{"counted":5}}""").asJsonObject
        visit.timingChanged()
        session = "session-2"
        assertTrue(visit.check())
        assertTrue(timing.clocks == null)
        assertFalse(file.readText().contains("m1"))
    }

    @Test
    fun withSessionsOffEachRunIsAVisit() {
        session = null
        val first = run()
        first.noteShown("banner")
        assertTrue(first.hasShown("banner"))
        assertFalse(run().hasShown("banner"))
    }
}
