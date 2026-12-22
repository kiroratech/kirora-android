package com.kirora.androidsdk.net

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
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming
import retrofit2.http.Url

/**
 * The client API (`/client/v1`). `authorization` overrides the SDK's current user token, so work
 * for one user (a sign-out's flush and detachment) always goes with that user's own token.
 */
internal interface KiroraApiService {

    @GET("client/v1/push-app")
    suspend fun getPushApp(
        @Query("platform") platform: String = "android",
        @Query("pushAppId") pushAppId: String? = null,
        @Header("Authorization") authorization: String? = null
    ): Response<DataEnvelope<PushApp>>

    @PUT("client/v1/devices/{externalInstallationId}")
    suspend fun registerDevice(
        @Path("externalInstallationId") externalInstallationId: String,
        @Body request: DeviceRegistrationRequest,
        @Header("Authorization") authorization: String? = null
    ): Response<DataEnvelope<DeviceAnswer>>

    /**
     * Sign-out. With [lastSeenAt] (that of the device's last successful registration), only the
     * outgoing user's registrations made at or before it are detached: 409 says they registered
     * the device again since, and that registration is kept. Without it, the detach is unconditional.
     */
    @DELETE("client/v1/devices/{externalInstallationId}")
    suspend fun deleteDevice(
        @Path("externalInstallationId") externalInstallationId: String,
        @Query("lastSeenAt") lastSeenAt: String? = null,
        @Header("Authorization") authorization: String? = null
    ): Response<Unit>

    @PUT("client/v1/push-consent")
    suspend fun updatePushConsent(
        @Body request: PushConsentRequest,
        @Header("Authorization") authorization: String? = null
    ): Response<Unit>

    @POST("client/v1/events/batch")
    suspend fun sendEventBatch(
        @Body request: BatchEventsRequest,
        @Header("Authorization") authorization: String? = null
    ): Response<JsonElement>

    /** An app open, for influenced opens. Not an event: it never counts against the plan's events. */
    @POST("client/v1/devices/{externalInstallationId}/app-opens")
    suspend fun postAppOpen(
        @Path("externalInstallationId") externalInstallationId: String,
        @Body request: AppOpenRequest,
        @Header("Authorization") authorization: String? = null
    ): Response<Unit>

    /** A push's `trackingUrl` (`delivered`, `opened` or `clicked`); needs no credentials, so the SDK sends none. */
    @Headers("Kirora-No-Credentials: true")
    @POST
    suspend fun reportPush(@Url url: String, @Body body: PushTrackingRequest): Response<Unit>

    /**
     * Opens the in-app stream: server-sent events, read as they arrive. Its body is the SDK details
     * and the last `stateVersion` (in-app-messaging.md, "Routes"). Without the client's read
     * timeout: the stream's own watchdog decides when it has gone quiet.
     */
    @Streaming
    @Headers("${KiroraApiClient.STREAM}: true")
    @POST("client/v1/in-app/connect")
    suspend fun connectInApp(
        @Body body: JsonObject,
        @Header("Authorization") authorization: String? = null
    ): Response<ResponseBody>

    /** Asks whether to show a message now (format 3.2): `{ revision, streamId }`. */
    @POST("client/v1/in-app/messages/{messageId}/confirm")
    suspend fun confirmInApp(
        @Path("messageId") messageId: String,
        @Body body: JsonObject,
        @Header("Authorization") authorization: String? = null
    ): Response<JsonElement>

    /** The message a `showMessage` button opens: `{ componentId, streamId }` (correction 16). */
    @POST("client/v1/in-app/messages/{messageId}/follow-on")
    suspend fun followOnInApp(
        @Path("messageId") messageId: String,
        @Body body: JsonObject,
        @Header("Authorization") authorization: String? = null
    ): Response<JsonElement>

    /** A campaign shown on demand: `{ campaignId, streamId }` (correction 16). */
    @POST("client/v1/in-app/show")
    suspend fun showInAppOnDemand(
        @Body body: JsonObject,
        @Header("Authorization") authorization: String? = null
    ): Response<JsonElement>

    /** Up to 100 reports (format 15.1): `{ reports }`. Answers the ids it read. */
    @POST("client/v1/in-app/reports")
    suspend fun sendInAppReports(
        @Body body: JsonObject,
        @Header("Authorization") authorization: String? = null
    ): Response<JsonElement>

    /** Marks an inbox message read or unread on every device: `{ read }`. Answers `{ unreadCount }`. */
    @PUT("client/v1/inbox/{messageId}/read")
    suspend fun setInboxRead(
        @Path("messageId") messageId: String,
        @Body body: JsonObject,
        @Header("Authorization") authorization: String? = null
    ): Response<JsonElement>

    /** Marks every inbox message read. Answers `{ unreadCount }`. */
    @POST("client/v1/inbox/read-all")
    suspend fun readAllInbox(
        @Header("Authorization") authorization: String? = null
    ): Response<JsonElement>

    /**
     * An older page of the inbox, newest first, from [cursor] (`inboxNextCursor`, then the last
     * page's `meta.pagination.nextCursor`). Answers `{ data: [{ delivery, read, deletable }] }`.
     */
    @GET("client/v1/inbox")
    suspend fun listInbox(
        @Query("cursor") cursor: String,
        @Query("limit") limit: Int,
        @Header("Authorization") authorization: String? = null
    ): Response<JsonElement>

    /** Deletes an inbox message on every device; 403 when the workspace doesn't allow it or it is transactional. */
    @DELETE("client/v1/inbox/{messageId}")
    suspend fun deleteInboxMessage(
        @Path("messageId") messageId: String,
        @Header("Authorization") authorization: String? = null
    ): Response<Unit>

    /** The SDK details object again, when a placement is first registered (format 13.1). */
    @PUT("client/v1/in-app/sdk-details")
    suspend fun putInAppSdkDetails(
        @Body body: JsonObject,
        @Header("Authorization") authorization: String? = null
    ): Response<Unit>
}
