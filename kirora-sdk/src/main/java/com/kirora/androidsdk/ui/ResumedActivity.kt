package com.kirora.androidsdk.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.startup.Initializer
import com.kirora.androidsdk.push.KiroraPushTrampolineActivity
import java.lang.ref.WeakReference

/**
 * The activity in front, followed from process start. A client created after the first screen
 * resumed (a Flutter or React Native app starts it from its own code) still knows where to draw.
 */
internal object ResumedActivity : Application.ActivityLifecycleCallbacks {
    @Volatile
    private var current: WeakReference<Activity>? = null

    @Volatile
    private var registered = false

    /** The resumed activity, if one is and it isn't finishing. */
    fun get(): Activity? = current?.get()?.takeUnless { it.isFinishing }

    fun register(app: Application) {
        if (registered) return
        registered = true
        app.registerActivityLifecycleCallbacks(this)
    }

    override fun onActivityResumed(activity: Activity) {
        // The SDK's own, which nobody sees.
        if (activity is KiroraPushTrampolineActivity) return
        current = WeakReference(activity)
    }

    override fun onActivityPaused(activity: Activity) {
        if (current?.get() === activity) current = null
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (current?.get() === activity) current = null
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}

/** Run by AndroidX Startup's provider as the app starts: begins following the activity in front. */
internal class KiroraStartup : Initializer<Unit> {
    override fun create(context: Context) {
        (context.applicationContext as? Application)?.let { ResumedActivity.register(it) }
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()
}
