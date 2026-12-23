package com.kirora.androidsdk.inapp

import com.google.gson.JsonObject
import com.kirora.androidsdk.identity.Identity
import com.kirora.androidsdk.jwt
import com.kirora.androidsdk.model.AuthFailureReason
import com.kirora.androidsdk.net.FakeKiroraApiService
import com.kirora.androidsdk.waitUntil
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which reports are sent again, dropped or kept, by what Kirora answers (format 15.4). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class InAppReportsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fake = FakeKiroraApiService()
    private val identity = Identity(null)
    private val failures = CopyOnWriteArrayList<AuthFailureReason>()
    private val now = java.time.Instant.parse("2026-12-20T10:00:00Z").toEpochMilli()
    private lateinit var file: File

    @Before
    fun setUp() = runBlocking {
        file = File(folder.root, "reports.json")
        identity.signIn(jwt("user-a")) { _, _ -> }
    }

    @After
    fun tearDown() = scope.cancel()

    private fun reports() = InAppReports(JsonFile(file), { fake }, identity, scope, Dispatchers.IO, { true }, { reason, _ -> failures.add(reason) }, { now })

    private fun report(id: String, type: String = "answered") = JsonObject().apply {
        addProperty("reportId", id)
        addProperty("type", type)
        addProperty("occurredAt", "2026-12-20T09:00:00.000Z")
    }

    private fun save(vararg entries: Pair<String, JsonObject>) =
        file.writeText(entries.joinToString(",", "[", "]") { (owner, report) -> """{"owner":"$owner","report":$report}""" })

    private suspend fun InAppReports.ids() = waiting().map { it.get("reportId").asString }

    private fun aboutReports(status: Int, field: String = "reports") = FakeKiroraApiService.errorWithBody<com.google.gson.JsonElement>(
        status, """{"error":{"code":"VALIDATION_FAILED","message":"x","errors":[{"in":"body","field":"$field"}]}}"""
    )

    @Test
    fun aRefusalThatIsntAboutTheReportsKeepsTheAnswers() = runBlocking {
        fake.reportsResponder = { FakeKiroraApiService.error(403) }
        val reports = reports()
        reports.add(identity.user!!, report("r1"))
        waitUntil(message = "tried") { fake.inAppReports.size == 1 }
        delay(100)
        assertEquals(listOf("r1"), reports.ids())
    }

    @Test
    fun tooManyWaitingReportsNeverCostTheCustomersAnswers() = runBlocking {
        fake.reportsResponder = { FakeKiroraApiService.error(503) }
        save(*(1..InAppReports.MAX_WAITING).map { "user-a" to report("r$it", if (it <= 2) "answered" else "displayed") }.toTypedArray())
        val reports = reports()
        reports.add(identity.user!!, report("new"))
        waitUntil(message = "added") { "new" in reports.ids() }
        val ids = reports.ids()
        assertEquals(InAppReports.MAX_WAITING, ids.size)
        assertTrue("the answers stay", ids.containsAll(listOf("r1", "r2")))
        assertTrue("the oldest of the rest goes", "r3" !in ids && "r4" in ids)
    }

    @Test
    fun reportsFromBeforeConsentWasWithdrawnNeverGoEvenIfItsGivenAgainAtOnce() = runBlocking {
        // Consent goes and comes back while a refused token is replaced, with the batch ready to go.
        lateinit var reports: InAppReports
        val identity = Identity({ reports.forgetTracking(); jwt("user-a", nonce = "fresh") })
        identity.signIn(jwt("user-a")) { _, _ -> }
        fake.reportsResponder = { if (fake.inAppReports.size == 1) FakeKiroraApiService.error(401) else retrofit2.Response.success(JsonObject()) }
        save("user-a" to report("seen", "displayed"), "user-a" to report("answer"))
        reports = InAppReports(JsonFile(file), { fake }, identity, scope, Dispatchers.IO, { true }, { reason, _ -> failures.add(reason) }, { now })
        reports.send()
        waitUntil(message = "the answer sent") { reports.ids().isEmpty() }
        // The first was refused, before consent was withdrawn.
        val sent = fake.inAppReports.drop(1).flatMap { body -> body.getAsJsonArray("reports").map { it.asJsonObject.get("reportId").asString } }
        assertEquals(listOf("answer"), sent)

        reports.add(identity.user!!, report("after", "displayed"))
        waitUntil(message = "what came after goes") { fake.sentInAppReports.any { it.get("reportId").asString == "after" } }
    }

    @Test
    fun aSaveCutShortOnOlderAndroidLeavesTheReportsBefore() {
        save("user-a" to report("kept"))
        // As Android 10 and earlier leave it: moved to its backup, and the new one not written.
        assertTrue(file.renameTo(File(file.path + ".bak")))
        assertTrue("kept" in JsonFile(file).load().toString())
        assertEquals(null, JsonFile(File(file.path + "-none")).load())
    }

    @Test
    fun aFailedTokenFetchIsTriedAgainWithoutASignIn() = runBlocking {
        val fetches = java.util.concurrent.atomic.AtomicInteger()
        val identity = Identity({ if (fetches.incrementAndGet() == 1) throw java.io.IOException("down") else jwt("user-a", nonce = "fresh") })
        identity.signIn(jwt("user-a")) { _, _ -> }
        fake.reportsResponder = { if (fetches.get() < 2) FakeKiroraApiService.error<com.google.gson.JsonElement>(401) else retrofit2.Response.success(com.google.gson.JsonObject()) }
        val reports = InAppReports(JsonFile(file), { fake }, identity, scope, Dispatchers.IO, { true }, { reason, _ -> failures.add(reason) }, { now })
        reports.add(identity.user!!, report("r1"))
        waitUntil(timeoutMs = 10_000, message = "sent") { fetches.get() == 2 && runBlocking { reports.ids().isEmpty() } }
        assertEquals(listOf(AuthFailureReason.FETCH_FAILED), failures.toList())
    }

    @Test
    fun onlyTheReportKiroraRefusesIsDropped() = runBlocking {
        save(*(1..5).map { "user-a" to report("r$it") }.toTypedArray())
        val taken = CopyOnWriteArrayList<String>()
        fake.reportsResponder = { body ->
            val ids = body.getAsJsonArray("reports").map { it.asJsonObject.get("reportId").asString }
            if ("r3" in ids) aboutReports(400, "reports.${ids.indexOf("r3")}.type") else FakeKiroraApiService.reportsRead(body).also { taken.addAll(ids) }
        }
        val reports = reports()
        reports.send()
        waitUntil(message = "all settled") { reports.waiting().isEmpty() }
        assertEquals(listOf("r1", "r2", "r4", "r5"), taken.sorted())
    }

    @Test
    fun aBatchTooLargeIsSentInParts() = runBlocking {
        save(*(1..4).map { "user-a" to report("r$it") }.toTypedArray())
        fake.reportsResponder = { body ->
            if (body.getAsJsonArray("reports").size() > 1) FakeKiroraApiService.error(413) else FakeKiroraApiService.reportsRead(body)
        }
        val reports = reports()
        reports.send()
        waitUntil(message = "sent") { reports.waiting().isEmpty() }
    }

    @Test
    fun aRefusalOfATokenReplacedMeanwhileTellsTheAppNothing() = runBlocking {
        val fresh = jwt("user-a", nonce = "2")
        fake.reportsResponder = {
            // identify() gives a new token while the call with the old one is on its way.
            if (identity.user!!.token != fresh) {
                identity.signIn(fresh) { _, _ -> }
                FakeKiroraApiService.error(401)
            } else FakeKiroraApiService.reportsRead(it)
        }
        val reports = reports()
        reports.add(identity.user!!, report("r1"))
        waitUntil(message = "sent with the new token") { reports.waiting().isEmpty() }
        assertEquals("Bearer $fresh", fake.inAppReportAuthorizations.last())
        assertTrue(failures.isEmpty())
    }

    @Test
    fun anotherUsersReportsAndThoseOver30DaysOldGo() = runBlocking {
        val old = report("old").apply { addProperty("occurredAt", "2026-11-01T09:00:00.000Z") }
        save("user-b" to report("theirs"), "user-a" to old, "user-a" to report("mine"))
        val reports = reports()
        reports.keepOnlyOf("user-a")
        assertEquals(listOf("mine"), reports.ids())
        waitUntil(message = "file sorted") { file.readText().let { "mine" in it && "theirs" !in it && "\"old\"" !in it } }
    }
}
