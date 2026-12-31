package com.kirora.androidsdk.inapp.ui

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import com.kirora.androidsdk.utils.KiroraLogger
import com.kirora.androidsdk.utils.askWrapper
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Opens the links in messages (format 9.2, 17.3). */
internal class MessageLinks(
    private val app: Application,
    private val client: ScreensClient,
    private val scope: CoroutineScope,
    /** The screen in front, while one is. */
    private val front: () -> Activity?
) {
    /**
     * Opens [url]: only `https` and the app's [ScreensClient.linkSchemes], never a blocked scheme.
     * `handleDeepLink`, or the React Native or Flutter plugin's, decides first; when it declines,
     * the SDK opens it: in this app when it answers the link, otherwise with whatever does. False
     * when it can't open; a plugin answers later, so its link counts as opened. [onInApp] is
     * called once a handler takes it or a screen of this app opens it, not for another app.
     */
    fun open(url: String, onInApp: () -> Unit = {}): Boolean {
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme in BLOCKED || (scheme != "https" && client.linkSchemes.none { it.equals(scheme, ignoreCase = true) })) {
            KiroraLogger.w("A message's link was not opened: its scheme is not https or in linkSchemes")
            return false
        }
        val handler = client.handleDeepLink
        val wrapper = client.wrapperDeepLink
        if (handler != null) {
            try {
                if (handler(url)) {
                    onInApp()
                    return true
                }
            } catch (e: Exception) {
                KiroraLogger.e("Error in handleDeepLink", e)
            }
        } else if (wrapper != null) {
            scope.launch { if (askWrapper(wrapper, url)) onInApp() else openHere(uri, onInApp) }
            return true
        }
        return openHere(uri, onInApp)
    }

    private fun openHere(uri: Uri, onInApp: () -> Unit): Boolean {
        val context = front() ?: app
        // Browsable only, as for a link from a web page: never a screen the app keeps internal.
        // The scheme in small letters, as Android tells `Https` from `https`.
        val view = Intent(Intent.ACTION_VIEW, uri.normalizeScheme()).addCategory(Intent.CATEGORY_BROWSABLE)
        if (context === app) view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val own = Intent(view).setPackage(app.packageName)
        return try {
            @Suppress("QueryPermissionsNeeded")
            if (own.resolveActivity(app.packageManager) != null) {
                context.startActivity(own)
                onInApp()
            } else {
                context.startActivity(view)
            }
            true
        } catch (_: ActivityNotFoundException) {
            KiroraLogger.w("Nothing on this device opens a message's link")
            false
        } catch (e: Exception) {
            KiroraLogger.w("Could not open a message's link", e)
            false
        }
    }

    private companion object {
        /** Never opened, even when listed (sdk-interface.md, `linkSchemes`). */
        val BLOCKED = setOf("http", "javascript", "data", "file", "blob", "content", "intent")
    }
}

/**
 * Asks for a rating with Google Play's in-app review (format 9.8), when the app includes
 * `com.google.android.play:review`. Play decides whether it shows.
 */
internal fun requestPlayReview(activity: Activity) {
    try {
        // Looked up on the library's public types, which consumer-rules.pro keeps: what they return isn't public.
        val manager = Class.forName("com.google.android.play.core.review.ReviewManagerFactory")
            .getMethod("create", android.content.Context::class.java).invoke(null, activity) ?: return
        val managerType = Class.forName("com.google.android.play.core.review.ReviewManager")
        val taskType = Class.forName("com.google.android.gms.tasks.Task")
        val task = managerType.getMethod("requestReviewFlow").invoke(manager) ?: return
        val listenerType = Class.forName("com.google.android.gms.tasks.OnCompleteListener")
        val listener = Proxy.newProxyInstance(listenerType.classLoader, arrayOf(listenerType)) { _, method, args ->
            if (method.name == "onComplete") {
                val done = args?.firstOrNull() ?: return@newProxyInstance null
                val successful = taskType.getMethod("isSuccessful").invoke(done) as? Boolean ?: false
                if (successful) {
                    val info = taskType.getMethod("getResult").invoke(done)
                    managerType.methods.firstOrNull { it.name == "launchReviewFlow" && it.parameterTypes.size == 2 }
                        ?.invoke(manager, activity, info)
                }
            }
            null
        }
        taskType.getMethod("addOnCompleteListener", listenerType).invoke(task, listener)
    } catch (_: ClassNotFoundException) {
        KiroraLogger.d("requestReview needs com.google.android.play:review in the app")
    } catch (e: Exception) {
        KiroraLogger.w("Could not ask for a review", e)
    }
}
