package com.kirora.androidsdk.net

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.kirora.androidsdk.net.models.AppOpenRequest
import com.kirora.androidsdk.net.models.BatchEventsRequest
import com.kirora.androidsdk.net.models.DataEnvelope
import com.kirora.androidsdk.net.models.DeviceAnswer
import com.kirora.androidsdk.net.models.DeviceRegistrationRequest
import com.kirora.androidsdk.net.models.PushApp
import com.kirora.androidsdk.net.models.PushConsentRequest
import com.kirora.androidsdk.net.models.PushTrackingRequest
import okhttp3.Headers.Companion.headersOf
import okhttp3.MediaType
import okhttp3.ResponseBody
import okio.BufferedSource
import okio.Pipe
import okio.buffer
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Response
import java.util.concurrent.CopyOnWriteArrayList

/** Kirora as the SDK sees it: records every call and answers as the server does unless told otherwise. */
internal open class FakeKiroraApiService : KiroraApiService {
    val batchRequests = CopyOnWriteArrayList<BatchEventsRequest>()
    val batchAuthorizations = CopyOnWriteArrayList<String?>()
    val deviceRegistrations = CopyOnWriteArrayList<Pair<String, DeviceRegistrationRequest>>()
    val registrationAuthorizations = CopyOnWriteArrayList<String?>()
    val deviceDeletions = CopyOnWriteArrayList<Pair<String, String?>>()
    val deletionLastSeenAt = CopyOnWriteArrayList<String?>()
    val pushConsentRequests = CopyOnWriteArrayList<PushConsentRequest>()
    val pushConsentAuthorizations = CopyOnWriteArrayList<String?>()
    val pushAppQueries = CopyOnWriteArrayList<String?>()
    val trackingReports = CopyOnWriteArrayList<Pair<String, PushTrackingRequest>>()
    val appOpens = CopyOnWriteArrayList<Pair<String, AppOpenRequest>>()
    val inAppConnects = CopyOnWriteArrayList<JsonObject>()
    val inAppConfirms = CopyOnWriteArrayList<Pair<String, JsonObject>>()
    val inAppReports = CopyOnWriteArrayList<JsonObject>()
    val inAppReportAuthorizations = CopyOnWriteArrayList<String?>()
    val inAppSdkDetails = CopyOnWriteArrayList<JsonObject>()

    /** Answers Connect: by default the workspace has in-app off, so other tests hold no stream. */
    @Volatile var connectResponder: (suspend (JsonObject) -> Response<ResponseBody>)? = null
    @Volatile var confirmResponder: (suspend (String, JsonObject) -> Response<JsonElement>)? = null
    @Volatile var reportsResponder: (suspend (JsonObject) -> Response<JsonElement>)? = null

    @Volatile var batchResponder: (suspend (BatchEventsRequest, String?) -> Response<JsonElement>)? = null
    @Volatile var pushAppResponder: (suspend () -> Unit)? = null
    @Volatile var deviceResponder: (suspend (DeviceRegistrationRequest) -> Response<DataEnvelope<DeviceAnswer>>)? = null
    @Volatile var deleteResponder: (suspend () -> Response<Unit>)? = null
    @Volatile var appOpenResponder: (() -> Response<Unit>)? = null
    @Volatile var trackingResponder: (suspend () -> Response<Unit>)? = null
    @Volatile var consentResponder: (() -> Response<Unit>)? = null
    @Volatile var pushApp: PushApp? = PushApp(pushAppId = "11111111-1111-1111-1111-111111111111", name = "Android", targetKind = "fcm_token")

    override suspend fun getPushApp(platform: String, pushAppId: String?, authorization: String?): Response<DataEnvelope<PushApp>> {
        pushAppQueries.add(pushAppId)
        pushAppResponder?.invoke()
        val app = pushApp ?: return error(404, "NOT_FOUND")
        return Response.success(DataEnvelope(if (pushAppId != null) app.copy(pushAppId = pushAppId) else app))
    }

    override suspend fun registerDevice(
        externalInstallationId: String,
        request: DeviceRegistrationRequest,
        authorization: String?
    ): Response<DataEnvelope<DeviceAnswer>> {
        deviceRegistrations.add(externalInstallationId to request)
        registrationAuthorizations.add(authorization)
        return deviceResponder?.invoke(request)
            ?: Response.success(DataEnvelope(DeviceAnswer(lastSeenAt = "2026-11-16T10:00:00.000Z")))
    }

    override suspend fun deleteDevice(externalInstallationId: String, lastSeenAt: String?, authorization: String?): Response<Unit> {
        deviceDeletions.add(externalInstallationId to authorization)
        deletionLastSeenAt.add(lastSeenAt)
        return deleteResponder?.invoke() ?: Response.success(204, Unit)
    }

    override suspend fun updatePushConsent(request: PushConsentRequest, authorization: String?): Response<Unit> {
        pushConsentRequests.add(request)
        pushConsentAuthorizations.add(authorization)
        return consentResponder?.invoke() ?: Response.success(204, Unit)
    }

    override suspend fun sendEventBatch(request: BatchEventsRequest, authorization: String?): Response<JsonElement> {
        batchRequests.add(request)
        batchAuthorizations.add(authorization)
        return batchResponder?.invoke(request, authorization) ?: accepted(request)
    }

    override suspend fun postAppOpen(externalInstallationId: String, request: AppOpenRequest, authorization: String?): Response<Unit> {
        appOpens.add(externalInstallationId to request)
        return appOpenResponder?.invoke() ?: Response.success(204, Unit)
    }

    override suspend fun reportPush(url: String, body: PushTrackingRequest): Response<Unit> {
        trackingReports.add(url to body)
        return trackingResponder?.invoke() ?: Response.success(204, Unit)
    }

    override suspend fun connectInApp(body: JsonObject, authorization: String?): Response<ResponseBody> {
        inAppConnects.add(body)
        return connectResponder?.invoke(body) ?: error(403, "IN_APP_DISABLED")
    }

    override suspend fun confirmInApp(messageId: String, body: JsonObject, authorization: String?): Response<JsonElement> {
        inAppConfirms.add(messageId to body)
        return confirmResponder?.invoke(messageId, body) ?: confirmAnswer("show")
    }

    /** Each follow-on request, by the message it came from. */
    val followOnRequests = CopyOnWriteArrayList<Pair<String, JsonObject>>()

    override suspend fun followOnInApp(messageId: String, body: JsonObject, authorization: String?): Response<JsonElement> {
        followOnRequests.add(messageId to body)
        return confirmAnswer("doNotShow")
    }

    /** Answers `POST /in-app/show`; doNotShow when unset. */
    @Volatile var showResponder: ((JsonObject) -> Response<JsonElement>)? = null

    /** Each `POST /in-app/show`, with its authorization. */
    val showRequests = CopyOnWriteArrayList<Pair<JsonObject, String?>>()

    override suspend fun showInAppOnDemand(body: JsonObject, authorization: String?): Response<JsonElement> {
        showRequests.add(body to authorization)
        return showResponder?.invoke(body) ?: confirmAnswer("doNotShow")
    }

    override suspend fun sendInAppReports(body: JsonObject, authorization: String?): Response<JsonElement> {
        inAppReports.add(body)
        inAppReportAuthorizations.add(authorization)
        return reportsResponder?.invoke(body) ?: reportsRead(body)
    }

    override suspend fun putInAppSdkDetails(body: JsonObject, authorization: String?): Response<Unit> {
        inAppSdkDetails.add(body)
        return Response.success(204, Unit)
    }

    /** Inbox calls, in order: `read <id> <true|false>`, `read-all`, `delete <id>`. */
    val inboxCalls = java.util.Collections.synchronizedList(mutableListOf<String>())
    /** The unread count the inbox calls answer. */
    @Volatile var inboxUnreadCount = 0
    /** The authorization of "read-all" and "delete" calls, when set. */
    @Volatile var inboxAuths: MutableList<String?>? = null
    /** Answers inbox calls instead, when set: given the call as [inboxCalls] names it. */
    @Volatile var inboxResponder: ((String) -> Response<*>?)? = null

    private fun unreadAnswer(): Response<JsonElement> =
        Response.success(com.google.gson.JsonParser.parseString("{\"data\":{\"unreadCount\":$inboxUnreadCount}}"))

    @Suppress("UNCHECKED_CAST")
    override suspend fun setInboxRead(messageId: String, body: JsonObject, authorization: String?): Response<JsonElement> {
        val call = "read $messageId ${body.get("read")}"
        inboxCalls.add(call)
        return (inboxResponder?.invoke(call) as Response<JsonElement>?) ?: unreadAnswer()
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun readAllInbox(authorization: String?): Response<JsonElement> {
        inboxCalls.add("read-all")
        inboxAuths?.add(authorization)
        return (inboxResponder?.invoke("read-all") as Response<JsonElement>?) ?: unreadAnswer()
    }

    @Suppress("UNCHECKED_CAST")
    /** Answers each `GET /inbox` page by its cursor; an empty last page by default. */
    @Volatile var inboxPageResponder: ((cursor: String) -> Response<JsonElement>)? = null

    override suspend fun listInbox(cursor: String, limit: Int, authorization: String?): Response<JsonElement> {
        inboxCalls.add("page $cursor $limit")
        return inboxPageResponder?.invoke(cursor)
            ?: Response.success(com.google.gson.JsonParser.parseString("""{"data":[],"meta":{"pagination":{"limit":$limit,"nextCursor":null}}}"""))
    }

    override suspend fun deleteInboxMessage(messageId: String, authorization: String?): Response<Unit> {
        val call = "delete $messageId"
        inboxCalls.add(call)
        inboxAuths?.add(authorization)
        return (inboxResponder?.invoke(call) as Response<Unit>?) ?: Response.success(204, Unit)
    }

    /** The reports sent so far, in order. */
    val sentInAppReports: List<JsonObject>
        get() = inAppReports.flatMap { body -> body.getAsJsonArray("reports").map { it.asJsonObject } }

    val sentEventNames: List<String>
        get() = batchRequests.flatMap { r -> r.events.map { it.name } }

    /** The last event named [name] that was sent. */
    fun sentEvent(name: String) = batchRequests.flatMap { it.events }.last { it.name == name }

    companion object {
        /** Confirm's answer, as Kirora gives it. */
        fun confirmAnswer(decision: String, retryAt: String? = null, delivery: JsonObject? = null, serverTime: String = "2026-12-20T10:00:00.000Z"): Response<JsonElement> =
            Response.success(JsonObject().apply {
                add("data", JsonObject().apply {
                    addProperty("decision", decision)
                    retryAt?.let { addProperty("retryAt", it) }
                    delivery?.let { add("delivery", it) }
                    addProperty("serverTime", serverTime)
                })
            })

        /** Every report read, as Kirora answers a good batch. */
        fun reportsRead(body: JsonObject): Response<JsonElement> = Response.success(JsonObject().apply {
            add("data", JsonObject().apply {
                add("reportIds", JsonArray().apply { body.getAsJsonArray("reports").forEach { add(it.asJsonObject.get("reportId")) } })
            })
        })

        /** Every event recorded, as Kirora answers a good batch; [refuse] names events answered with an error code. */
        fun accepted(
            request: BatchEventsRequest,
            refuse: Map<String, String> = emptyMap(),
            retryAfterSeconds: Long? = null
        ): Response<JsonElement> {
            val results = JsonArray()
            request.events.forEach { event ->
                results.add(JsonObject().apply {
                    addProperty("idempotencyKey", event.idempotencyKey)
                    val code = refuse[event.name]
                    if (code == null) {
                        addProperty("replayed", false)
                        add("event", JsonObject().apply { addProperty("id", "evt") })
                    } else {
                        add("error", JsonObject().apply {
                            addProperty("code", code)
                            addProperty("message", "refused")
                        })
                    }
                })
            }
            val body: JsonElement = JsonObject().apply { add("data", JsonObject().apply { add("results", results) }) }
            return Response.success(body, raw(200, retryAfterSeconds))
        }

        private fun raw(status: Int, retryAfterSeconds: Long?): okhttp3.Response = okhttp3.Response.Builder()
            .code(status)
            .message("x")
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .request(okhttp3.Request.Builder().url("https://api.kirora.io/").build())
            .headers(if (retryAfterSeconds != null) headersOf("Retry-After", retryAfterSeconds.toString()) else headersOf())
            .build()

        fun <T> error(status: Int, code: String = "ERROR", retryAfterSeconds: Long? = null): Response<T> =
            errorWithBody(status, """{"error":{"code":"$code","message":"x"}}""", retryAfterSeconds)

        /** A stream the test writes server-sent events into, and the response that carries it. */
        fun stream(): FakeStream = FakeStream()

        /** An answer of [status] with [json] as its error body. */
        fun <T> errorWithBody(status: Int, json: String, retryAfterSeconds: Long? = null): Response<T> {
            val body = json.toResponseBody("application/json".toMediaType())
            return Response.error(body, raw(status, retryAfterSeconds))
        }
    }
}

/** An in-app stream as Kirora writes it: the test sends events, pings and the end. */
internal class FakeStream {
    private val pipe = Pipe(1L shl 20)
    private val sink = pipe.sink.buffer()
    @Volatile var closedByClient = false
        private set

    val response: Response<ResponseBody>
        get() = Response.success(object : ResponseBody() {
            private val source: BufferedSource = pipe.source.buffer()
            override fun contentType(): MediaType? = "text/event-stream".toMediaType()
            override fun contentLength(): Long = -1
            override fun source(): BufferedSource = source
            override fun close() {
                closedByClient = true
                // As a socket closed under a blocked read: the read fails at once (an okio Pipe's
                // source, closed alone, leaves its reader waiting).
                pipe.cancel()
                super.close()
            }
        })

    fun send(event: String, data: String) = write("event: $event\ndata: $data\n\n")

    fun ping() = write(": ping\n\n")

    /** The server ends the stream. */
    fun end() {
        try {
            sink.close()
        } catch (_: Exception) {
        }
    }

    @Synchronized
    private fun write(text: String) {
        sink.timeout().timeout(2, TimeUnit.SECONDS)
        sink.writeUtf8(text)
        sink.flush()
    }
}
