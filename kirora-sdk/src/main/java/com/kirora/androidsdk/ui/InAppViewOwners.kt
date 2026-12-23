package com.kirora.androidsdk.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.compositionContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * What Compose needs from a screen, for a view the SDK adds where the screen has none of its own
 * (a plain `Activity`, or `FlutterActivity`): it follows [parent], the activity's lifecycle when
 * it has one, and is destroyed with it or by [destroy].
 */
internal class InAppViewOwner(private val parent: Lifecycle?) : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val viewModelStore: ViewModelStore = ViewModelStore()
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

    private val follow = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_DESTROY) destroy() else registry.handleLifecycleEvent(event)
    }

    init {
        saved.performAttach()
        saved.performRestore(null)
        if (parent != null) {
            registry.currentState = Lifecycle.State.CREATED
            parent.addObserver(follow)
        } else {
            registry.currentState = Lifecycle.State.RESUMED
        }
    }

    /** Sets this as [view]'s owners. */
    fun own(view: View) {
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setViewTreeViewModelStoreOwner(this)
    }

    fun destroy() {
        if (registry.currentState == Lifecycle.State.DESTROYED) return
        parent?.removeObserver(follow)
        if (registry.currentState == Lifecycle.State.INITIALIZED) registry.currentState = Lifecycle.State.CREATED
        registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}

internal object InAppViewOwners {
    /** The owner each view was last on screen under. */
    private val lastOwners = WeakHashMap<View, WeakReference<LifecycleOwner>>()

    /** Readies [view], as it goes on screen, for the Compose view it holds. */
    fun ensure(view: ViewGroup) {
        ensureOwners(view)
        val owner = view.findViewTreeLifecycleOwner()
        // Put back under another owner, such as the next fragment, Compose would wait for the
        // last one, which is over, and draw nothing: it starts again, with a new view inside.
        if (lastOwners.put(view, WeakReference(owner))?.get() !== owner) (view.getChildAt(0) as? AbstractComposeView)?.run {
            disposeComposition()
            removeAllViews()
        }
    }

    /** Gives [view] the SDK's owners if nothing above it has any. */
    private fun ensureOwners(view: View) {
        if (view.findViewTreeLifecycleOwner() != null) return
        val activity = view.context.activity()
        val owner = InAppViewOwner((activity as? LifecycleOwner)?.lifecycle)
        owner.own(view)
        // Compose looks for its recomposer from the screen's content root, which has no owners
        // here either: give the view its own, so its compositions never look there.
        val recomposer = Recomposer(AndroidUiDispatcher.Main)
        val running = CoroutineScope(AndroidUiDispatcher.Main).launch { recomposer.runRecomposeAndApplyChanges() }
        view.compositionContext = recomposer
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                v.removeOnAttachStateChangeListener(this)
                v.compositionContext = null
                // Its recomposer goes. In a RecyclerView, Compose would keep it for when the row is back, blank.
                ((v as? ViewGroup)?.getChildAt(0) as? AbstractComposeView)?.disposeComposition()
                recomposer.cancel()
                running.cancel()
                owner.destroy()
                v.setViewTreeLifecycleOwner(null)
            }
        })
    }
}

internal tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
