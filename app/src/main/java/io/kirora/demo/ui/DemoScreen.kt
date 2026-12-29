package io.kirora.demo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kirora.androidsdk.ui.KiroraInboxButton
import com.kirora.androidsdk.ui.KiroraPlacement
import com.kirora.androidsdk.ui.kiroraElement
import io.kirora.demo.BuildConfig
import io.kirora.demo.Config
import io.kirora.demo.DemoStore

@Composable
fun DemoScreen(store: DemoStore) {
    val state by store.state.collectAsState()
    val context = LocalContext.current
    var copied by remember(state.message) { mutableStateOf<String?>(null) }
    val kirora = state.kirora
    val signedIn = kirora?.isIdentified == true
    val onCopied: (String) -> Unit = { copied = "$it copied" }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        // The outcome of the last action stays on screen, wherever the list is scrolled to.
        bottomBar = {
            Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface) {
                Text(
                    copied ?: state.message,
                    Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp
                )
            }
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Kirora", fontSize = 32.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Android SDK ${BuildConfig.KIRORA_SDK_VERSION} · ${Config.apiUrl.substringAfter("://")}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp
                    )
                }
                KiroraInboxButton()
            }

            // An inline message sent to `home_top` shows here. With none, it takes no room.
            KiroraPlacement("home_top")

            if (Config.clientKey.isEmpty()) {
                Section("Setup needed") { Note("No client key. Fill in app/config.local.json and rebuild. See the README.") }
            }

            Section("Account") {
                ValueRow("Status", if (signedIn) "Signed in" else "Signed out")
                if (signedIn) ActionRow("Sign out", destructive = true, onClick = store::signOut)
                else ActionRow("Sign in", onClick = store::signIn)
            }

            Section("Events") {
                // A tooltip sent to `track_event` points here.
                ActionRow("Track event", modifier = Modifier.kiroraElement("track_event"), onClick = store::trackEvent)
                ActionRow("Track screen view", onClick = store::trackScreen)
                ActionRow("Send queued events now", onClick = store::flush)
                ValueRow("Queued", (kirora?.queuedEventCount ?: 0).toString())
                if (!signedIn) Note("Events wait on this device until you sign in.")
            }

            Section("In-app messages") {
                SwitchRow("Pause messages", state.paused, onChange = store::setPaused)
                ValueRow("Last message event", state.lastInApp)
                ValueRow("Unread in the inbox", state.unread.toString())
                ActionRow("Open the inbox", onClick = store::openInbox)
            }

            Section("Consent") {
                SwitchRow("Track behaviour", kirora?.trackingConsent == true, onChange = store::setTrackingConsent)
            }

            Section("Push") {
                ValueRow("Status", state.pushStatus?.wireValue ?: "…")
                ValueRow("Token", kirora?.pushToken, copy = true, onCopied = onCopied)
                ActionRow("Ask for permission") { store.requestPushPermission(context) }
                SwitchRow("Marketing messages", kirora?.pushConsent == true, enabled = signedIn, onChange = store::setPushConsent)
                state.lastPush?.let { push ->
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Last notification (${push.event})", fontSize = 16.sp)
                        SelectionContainer {
                            Text(
                                push.data.entries.joinToString("\n") { (k, v) -> "$k: $v" },
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
                if (!Config.pushEnabled) Note("Push is off in this build. See the README.")
            }

            Section("Device") {
                ValueRow("Device ID", kirora?.deviceId, copy = true, onCopied = onCopied)
                ValueRow("Session ID", kirora?.sessionId, copy = true, onCopied = onCopied)
            }
        }
    }
}
