package com.kirora.androidsdk.inapp

import com.google.gson.JsonObject
import com.kirora.androidsdk.net.KiroraApiClient
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * The real HTTP client against a local server that answers at once, then says nothing for a
 * while: every call but the in-app stream gives up at the client's read timeout.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class InAppClientTest {
    private lateinit var server: ServerSocket
    private val requests = CopyOnWriteArrayList<List<String>>()

    @Before
    fun setUp() {
        // On the address called: with all of them, another program's server on this port could answer.
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: Exception) {
                    return@thread
                }
                thread(isDaemon = true) {
                    socket.use {
                        val reader = BufferedReader(InputStreamReader(it.getInputStream()))
                        val head = generateSequence { reader.readLine()?.takeIf { line -> line.isNotEmpty() } }.toList()
                        val length = head.firstOrNull { line -> line.startsWith("Content-Length:", ignoreCase = true) }
                            ?.substringAfter(':')?.trim()?.toInt() ?: 0
                        repeat(length) { reader.read() }
                        requests.add(head)
                        val out = it.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n".toByteArray())
                        out.flush()
                        // Silent for longer than the read timeout, then one event.
                        Thread.sleep(800)
                        val event = "event: ready\ndata: {\"stateVersion\":1}\n\n"
                        out.write("${Integer.toHexString(event.length)}\r\n$event\r\n0\r\n\r\n".toByteArray())
                        out.flush()
                    }
                }
            }
        }
    }

    @After
    fun tearDown() {
        server.close()
    }

    private val api by lazy {
        KiroraApiClient.create(
            baseUrl = "http://127.0.0.1:${server.localPort}",
            clientKeyProvider = { "kirora_pk_test" },
            userTokenProvider = { "token" },
            readTimeoutMs = 300L
        )
    }

    @Test
    fun theStreamOutlastsTheReadTimeout() = runBlocking {
        val response = api.connectInApp(JsonObject(), "Bearer token")
        val events = ArrayList<StreamEvent>()
        response.body()!!.use { body -> readEvents(body.source(), onActivity = {}) { events.add(it) } }
        assertEquals(listOf("ready"), events.map { it.name })
        // The marker never leaves the device; the usual headers go as on every call.
        val head = requests.single()
        assertTrue(head.none { it.startsWith("Kirora-Stream", ignoreCase = true) })
        assertTrue(head.any { it.startsWith("Kirora-SDK:", ignoreCase = true) })
        assertTrue(head.any { it.startsWith("Kirora-Client-Key:", ignoreCase = true) })
    }

    @Test
    fun otherCallsKeepTheReadTimeout() = runBlocking {
        try {
            api.confirmInApp("11111111-1111-4111-8111-111111111111", JsonObject(), "Bearer token").body()
            fail("expected the read to time out")
        } catch (_: SocketTimeoutException) {
        }
    }
}
