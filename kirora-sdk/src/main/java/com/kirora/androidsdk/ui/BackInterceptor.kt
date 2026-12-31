package com.kirora.androidsdk.ui

import android.os.Build
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.annotation.RequiresApi

/** Takes the back button and gesture from the app's screen while it's [enabled]. */
internal interface BackInterceptor {
    var enabled: Boolean
    fun remove()
}

/**
 * Calls [back] for the back button and gesture on [view]'s screen, which it must be on. Works on
 * a plain `Activity` too, such as `FlutterActivity`, which has no AndroidX dispatcher.
 */
internal fun interceptBack(view: View, enabled: Boolean, back: () -> Unit): BackInterceptor {
    val owner = view.findViewTreeOnBackPressedDispatcherOwner() ?: view.context.activity() as? OnBackPressedDispatcherOwner
    val interceptor = if (owner != null) DispatcherBack(owner, back) else WindowBack(view, back)
    return interceptor.also { it.enabled = enabled }
}

private class DispatcherBack(owner: OnBackPressedDispatcherOwner, back: () -> Unit) : BackInterceptor {
    private val callback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = back()
    }.also { owner.onBackPressedDispatcher.addCallback(it) }

    override var enabled: Boolean by callback::isEnabled

    override fun remove() = callback.remove()
}

/**
 * Asks the system itself. An app that opted in to the back callbacks of Android 13 gets those, and
 * no key; any other gets the key, and the system ignores the callback. So only one of the two comes.
 */
private class WindowBack(view: View, private val back: () -> Unit) : BackInterceptor {
    // Not the activity's window when the view is in a dialog of the app's own.
    private val window = view.context.activity()?.window?.takeIf { it.peekDecorView() === view.rootView }
    private val key = window?.callback?.let { app -> BackKey(app).also { window.callback = it } }
    private val callback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        // The window's own is there even before its views are on screen, as while an activity resumes.
        SystemBack(window?.onBackInvokedDispatcher ?: view.findOnBackInvokedDispatcher()) { if (!hideKeyboard(view)) back() }
    } else null

    override var enabled: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            key?.back = if (value) back else null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) callback?.listen(value)
        }

    override fun remove() {
        enabled = false
        // With another wrapped around it since, it stays and passes everything on.
        if (key != null && window?.callback === key) window.callback = key.app
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class SystemBack(private val dispatcher: OnBackInvokedDispatcher?, back: () -> Unit) {
    private val callback = OnBackInvokedCallback { back() }

    fun listen(listen: Boolean) {
        // Before the app's own, whenever that was added.
        if (listen) dispatcher?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
        else dispatcher?.unregisterOnBackInvokedCallback(callback)
    }
}

/** The keyboard goes first, as it does with the key: its own callback comes after one before the app's. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun hideKeyboard(view: View): Boolean {
    if (view.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) != true) return false
    val controller = view.windowInsetsController ?: return false
    controller.hide(WindowInsets.Type.ime())
    return true
}

/** A window's callback that takes the back key while [back] is set, and passes all else to [app]. */
private class BackKey(val app: Window.Callback) : Window.Callback by app {
    var back: (() -> Unit)? = null
    private var pressed = false

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BACK) return app.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) pressed = back != null
        // Pressed before it was taken, or by the app's own: the app gets the rest of it too.
        if (!pressed) return app.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP) {
            pressed = false
            if (!event.isCanceled) back?.invoke()
        }
        return true
    }

    // Kotlin's `by` leaves out an interface's default methods.
    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>?, menu: Menu?, deviceId: Int) =
        app.onProvideKeyboardShortcuts(data, menu, deviceId)

    @RequiresApi(Build.VERSION_CODES.O)
    override fun onPointerCaptureChanged(hasCapture: Boolean) = app.onPointerCaptureChanged(hasCapture)
}
