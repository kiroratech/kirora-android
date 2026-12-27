package com.kirora.androidsdk.inapp

import android.app.Activity
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.kirora.androidsdk.identity.SignedInUser
import com.kirora.androidsdk.inapp.ui.MessageLinks
import com.kirora.androidsdk.inapp.ui.ScreensClient
import com.kirora.androidsdk.model.KiroraInAppAction
import com.kirora.androidsdk.model.PushPermission
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Who opens a message's link: the app's handler, the React Native or Flutter plugin's, or the SDK. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class MessageLinksTest {
    private class Client : ScreensClient {
        override val visitId: String? = null
        override val visitFile: java.io.File? = null
        override val linkSchemes = setOf("exampleapp")
        override var handleDeepLink: ((String) -> Boolean)? = null
        override var wrapperDeepLink: (suspend (String) -> Boolean)? = null
        override val handleInAppAction: ((KiroraInAppAction) -> Unit)? = null
        override fun trackFromMessage(name: String, properties: Map<String, Any?>?) = Unit
        override fun requestPushPermission(activity: Activity, callback: (PushPermission) -> Unit) = Unit
        override suspend fun setPushConsent(user: SignedInUser, granted: Boolean) = Unit
        override fun changed() = Unit
        override fun placementAdded(placementId: String) = Unit
    }

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val client = Client()
    private val links = MessageLinks(app, client, scope) { null }
    private val opened: String? get() = shadowOf(app).nextStartedActivity?.data?.toString()

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun aPluginThatTakesTheLinkOpensIt() {
        var asked: String? = null
        client.wrapperDeepLink = { asked = it; true }
        assertTrue(links.open(LINK))
        ShadowLooper.idleMainLooper()
        assertEquals(LINK, asked)
        assertNull(opened)
    }

    @Test
    fun aPluginThatDeclinesOrDoesntAnswerLeavesItToTheSdk() {
        client.wrapperDeepLink = { false }
        links.open(LINK)
        ShadowLooper.idleMainLooper()
        assertEquals(LINK, opened)

        client.wrapperDeepLink = { awaitCancellation() }
        links.open(LINK)
        ShadowLooper.idleMainLooper()
        assertNull("still asking", opened)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(1_600))
        assertEquals(LINK, opened)
    }

    /** Android tells `Https` from `https` when it looks for what opens a link. */
    @Test
    fun aSchemeWithCapitalLettersOpensToo() {
        assertTrue(links.open("Https://example.com/Sale"))
        assertEquals("https://example.com/Sale", opened)
        assertTrue(links.open("ExampleApp://orders"))
        assertEquals("exampleapp://orders", opened)
    }

    @Test
    fun theAppsOwnHandlerComesFirst() {
        var asked = false
        client.handleDeepLink = { true }
        client.wrapperDeepLink = { asked = true; true }
        assertTrue(links.open(LINK))
        ShadowLooper.idleMainLooper()
        assertFalse(asked)
        assertNull(opened)
    }

    @Test
    fun itTellsWhenTheLinkLeadsSomewhereInTheApp() {
        var inApp = 0
        val told = { inApp++; Unit }
        client.handleDeepLink = { true }
        links.open(LINK, told)
        assertEquals("the app took it", 1, inApp)

        client.handleDeepLink = { false }
        links.open(LINK, told)
        assertEquals("a browser opened it", 1, inApp)

        client.handleDeepLink = null
        client.wrapperDeepLink = { true }
        links.open(LINK, told)
        ShadowLooper.idleMainLooper()
        assertEquals("the plugin took it", 2, inApp)

        client.wrapperDeepLink = null
        val screen = android.content.ComponentName(app.packageName, "com.example.SaleActivity")
        shadowOf(app.packageManager).addActivityIfNotPresent(screen)
        shadowOf(app.packageManager).addIntentFilterForActivity(screen, android.content.IntentFilter(android.content.Intent.ACTION_VIEW).apply {
            addCategory(android.content.Intent.CATEGORY_BROWSABLE)
            addCategory(android.content.Intent.CATEGORY_DEFAULT)
            addDataScheme("exampleapp")
        })
        links.open("exampleapp://sale", told)
        assertEquals("a screen of the app's opened it", 3, inApp)
    }

    @Test
    fun aBlockedSchemeReachesNoOne() {
        var asked = false
        client.wrapperDeepLink = { asked = true; true }
        assertFalse(links.open("javascript:alert(1)"))
        assertFalse(links.open("otherapp://home"))
        ShadowLooper.idleMainLooper()
        assertFalse(asked)
    }

    private companion object {
        const val LINK = "https://shop.example/sale"
    }
}
