package io.kirora.demo

import android.app.Application
import android.content.Context
import android.graphics.Color
import android.util.Log
import com.kirora.androidsdk.Kirora
import com.kirora.androidsdk.model.KiroraOptions
import com.kirora.androidsdk.model.KiroraPushOptions
import com.kirora.androidsdk.model.KiroraState
import com.kirora.androidsdk.model.LogLevel
import com.kirora.androidsdk.model.PushStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Build-time settings, read from `app/config.local.json`. A real app asks its own backend for the user token. */
object Config {
    val apiUrl: String = BuildConfig.API_URL.ifEmpty { "https://api.kirora.io" }
    val clientKey: String = BuildConfig.CLIENT_KEY
    val userToken: String = BuildConfig.USER_TOKEN
    val pushAppId: String = BuildConfig.PUSH_APP_ID
    val pushEnabled: Boolean = BuildConfig.PUSH_ENABLED
}

data class LastPush(val event: String, val data: Map<String, String>)

/** Everything the screen shows. */
data class DemoState(
    val kirora: KiroraState? = null,
    val pushStatus: PushStatus? = null,
    val lastPush: LastPush? = null,
    val unread: Int = 0,
    val paused: Boolean = false,
    val lastInApp: String = "none",
    val message: String = "Ready."
)

/** One client for the whole app, created with the process so a push that starts the app finds it running. */
class DemoStore(app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(DemoState())
    val state: StateFlow<DemoState> = _state.asStateFlow()

    val kirora = Kirora(
        app,
        KiroraOptions(
            clientKey = Config.clientKey,
            apiUrl = Config.apiUrl,
            trackAppLifecycle = true,
            logLevel = LogLevel.DEBUG,
            push = if (Config.pushEnabled) {
                KiroraPushOptions(
                    pushAppId = Config.pushAppId.ifEmpty { null },
                    smallIconResId = R.drawable.ic_stat_kirora,
                    accentColor = Color.parseColor("#3550D6")
                )
            } else null,
            // Called when a message's button runs an action of this app's own.
            handleInAppAction = { Log.i("KiroraDemo", "In-app action: ${it.action} ${it.value.orEmpty()}") },
            // Called when the SDK needs a (fresh) user token. Your backend signs it.
            fetchUserToken = { Config.userToken.ifEmpty { null } }
        )
    )

    init {
        kirora.addForegroundNotificationListener { data -> _state.value = _state.value.copy(lastPush = LastPush("received", data)) }
        kirora.addNotificationClickListener { data -> _state.value = _state.value.copy(lastPush = LastPush("tapped", data)) }
        kirora.addInboxListener { inbox -> _state.value = _state.value.copy(unread = inbox.unreadCount) }
        kirora.addInAppListener { event -> _state.value = _state.value.copy(lastInApp = event.type.name.lowercase()) }
        scope.launch {
            while (true) {
                refresh()
                delay(2000)
            }
        }
    }

    fun signIn() = run("Sign in") {
        check(Config.userToken.isNotEmpty()) { "no user token in app/config.local.json" }
        kirora.identify(Config.userToken)
    }

    fun signOut() = run("Sign out") { kirora.logout() }

    fun trackEvent() = run("Track event") { kirora.track("Button Tapped", mapOf("screen" to "Home")) }

    fun trackScreen() = run("Screen view") { kirora.trackScreenView("Home") }

    fun flush() = run("Flush") { kirora.flush() }

    fun setPaused(on: Boolean) {
        _state.value = _state.value.copy(paused = on)
        run("Pause messages") { if (on) kirora.pauseInApp() else kirora.resumeInApp() }
    }

    fun openInbox() = run("Open the inbox") { kirora.openInbox() }

    fun setTrackingConsent(on: Boolean) = run("Tracking consent") { kirora.setTrackingConsent(on) }

    fun setPushConsent(on: Boolean) = run("Marketing consent") { kirora.setPushConsent(on) }

    fun requestPushPermission(context: Context) = run("Permission") { kirora.requestPushPermission(context).wireValue }

    /** Runs an SDK call, reports its outcome and re-reads the state. */
    private fun run(label: String, work: suspend () -> Any?) {
        scope.launch {
            val outcome = try {
                work() as? String ?: "ok"
            } catch (e: Exception) {
                Log.w("KiroraDemo", "$label failed", e)
                e.message ?: e.javaClass.simpleName
            }
            _state.value = _state.value.copy(message = "$label: $outcome")
            refresh()
        }
    }

    private suspend fun refresh() {
        val state = kirora.getState()
        val pushStatus = kirora.getPushStatus()
        _state.value = _state.value.copy(kirora = state, pushStatus = pushStatus)
    }
}
