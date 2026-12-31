package com.kirora.androidsdk.inapp

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.kirora.androidsdk.model.KiroraInAppAction
import com.kirora.androidsdk.utils.booleanField
import com.kirora.androidsdk.utils.longField
import com.kirora.androidsdk.utils.stringField
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a display needs from the SDK around it. Called on the main thread. */
internal interface DisplayHooks {
    /** A report for this delivery, with its id and time (format 15.1). */
    fun newReport(type: String): JsonObject

    /** Keeps [report] to send, and tells the app's listeners. [own]: a click that saves a choice. */
    fun report(report: JsonObject, own: Boolean = false)

    /** Opens [url] if its scheme is allowed (format 17.3); false when it isn't, so the actions after stop. */
    fun openLink(url: String): Boolean

    /** Records an event, which never makes a delivery ready (format 4.5). */
    fun track(name: String, properties: JsonObject?)

    fun copyText(text: String)

    fun requestReview()

    /** Asks for push permission and returns once the prompt closes (format 9.7). */
    suspend fun requestPush(marketingConsent: Boolean)

    /** Hands [action] to `handleInAppAction`; false without one (format 9.10). */
    fun runAction(action: KiroraInAppAction): Boolean

    /** Whether step [stepId] may show on the current screen (correction 17). */
    fun fits(stepId: String): Boolean

    /** Whether the element step [stepId] points at is on screen (a tour's, correction 17). */
    fun elementPresent(stepId: String): Boolean
    /** Scrolls to a tour step's element and waits for it, a few seconds at most: whether it came. */
    suspend fun awaitElement(stepId: String): Boolean = elementPresent(stepId)

    /** Already reported displayed this visit: a banner or inline message (format 15.2). */
    val displayedBefore: Boolean

    fun noteDisplayed()

    /** Epoch ms by Kirora's clock. */
    fun kiroraNow(): Long

    /** Reads [text] out to TalkBack users. */
    fun announce(text: String)

    /** It's past its first step, at [MessageDisplay.stepId]: kept, for some messages, should the app end there. */
    fun stepReached() = Unit

    /** The display is gone. */
    fun gone(outcome: InAppPresenter.Shown)
}

/** The longest text answer Kirora accepts. */
internal const val ANSWER_MAX = 1_000

/** The most values a multiple-choice answer may have, and the longest value. */
internal const val CHOICES_MAX = 20
internal const val CHOICE_MAX = 100

/**
 * One display of a delivery: its steps, what the customer entered, its actions, and the reports
 * and timers that belong to it (format 9, 12, 14.6, 15.2), as the web SDK's `Display`. Lives on the
 * main thread; the drawing reads its state, so it survives the window being drawn again (a
 * rotation, a new screen) with the current step and answers kept (format 14.8).
 */
internal class MessageDisplay(
    val delivery: InAppDelivery,
    private val hooks: DisplayHooks,
    private val scope: CoroutineScope,
    /** Where an earlier display of this delivery stopped, to go on from (correction 17). */
    resume: Resume? = null,
    /** Elapsed ms, never the wall clock (format 4.5). */
    private val now: () -> Long
) {
    /**
     * A display that waits for its step's screen, element or the end of a snooze: the same
     * display goes on, with one `displayed` and its answers carried on (correction 17).
     */
    class Resume internal constructor(
        val displayId: String,
        val path: List<String>,
        internal val entries: Map<String, Any>,
        /** The panel showing on each tabs component, by its place among the message's: a question on another isn't asked. */
        internal val tabs: Map<Int, Int>,
        internal val locked: Int,
        internal val completed: Boolean,
        internal val displayed: Boolean,
        /** Its step was reported viewed, so it isn't again. */
        internal val stepViewed: Boolean,
        /** Null when its autoDismiss starts again. Kept in memory only. */
        internal val autoDismissLeft: AutoDismissLeft? = null
    ) {
        val stepId: String get() = path.last()

        /** With an answer, or past its first step. */
        val isPartWay: Boolean get() = entries.isNotEmpty() || path.size > 1

        /**
         * The same place in a new revision, [revised], with the answers to the questions it still
         * has (correction 17). Its autoDismiss is the new revision's.
         */
        fun forRevision(revised: Message): Resume {
            val keptEntries = entriesFor(revised)
            // The panel that was showing, unless the answers are on another now.
            val panels = tabsIn(revised).withIndex().associate { (at, component) ->
                val answeredPanels = component.tabs.indices.filter { panel ->
                    component.tabs[panel].children.any { child -> Message.questionsIn(child).any { it.key in keptEntries } }
                }
                val shownPanel = tabs[at]?.takeIf { it in component.tabs.indices } ?: 0
                at to (if (answeredPanels.isEmpty() || shownPanel in answeredPanels) shownPanel else answeredPanels.first())
            }
            return Resume(displayId, path, keptEntries, panels, locked, completed, displayed, stepViewed)
        }

        private fun entriesFor(revised: Message): Map<String, Any> {
            val keptEntries = HashMap<String, Any>()
            val questions = revised.steps.flatMap { Message.questionsIn(it.root) }
            for (question in questions) when (question) {
                is Component.Checkbox -> (entries[question.key] as? Boolean)?.let { keptEntries[question.key] = it }
                is Component.TextField -> keepText(question, keptEntries)
                is Component.ChoicePicker -> Unit
            }
            val pickers = questions.filterIsInstance<Component.ChoicePicker>()
            fun Component.ChoicePicker.offers(entry: Any) = entry is List<*> && options.any { it.value in entry }
            // Pickers in different tabs may ask one question, and the tabs may have moved: each choice
            // goes to its own picker while that still offers it, and then to another that does.
            val (inPlace, moved) = entries.entries.partition { (key, entry) -> pickers.any { it.key == key && it.offers(entry) } }
            for ((key, entry) in inPlace + moved) {
                val values = entry as? List<*> ?: continue
                val picker = pickers.firstOrNull { it.key == key && it.offers(entry) }
                    ?: pickers.firstOrNull { it.questionId == key.substringBefore('\u0000') && it.key !in keptEntries && it.offers(entry) } ?: continue
                val chosen = picker.options.filter { it.value in values }.take(if (picker.multiple) picker.maxSelections else 1)
                keptEntries[picker.key] = chosen.map { it.value }
                // An "Other" option's words.
                chosen.firstNotNullOfOrNull { it.other }?.let { other -> (entries[other.questionId] as? String)?.let { keptEntries[other.questionId] = it } }
            }
            return keptEntries
        }

        private fun keepText(field: Component.TextField, keptEntries: MutableMap<String, Any>) {
            val answer = entries[field.key] as? String ?: return
            if (field.countries != null) {
                // Drawn from these, so without them the field would show another number than its answer.
                val typed = entries[field.typedKey] as? String ?: return
                val country = entries[field.countryKey] as? String
                if (field.countries.none { it.first == country }) return
                keptEntries[field.typedKey] = typed
                keptEntries[field.countryKey] = country!!
            }
            keptEntries[field.key] = answer
        }

        /**
         * Where it stopped, with what was entered: `completed` replaces the answers Kirora holds, so
         * it must have the earlier steps' too (correction 22).
         */
        fun toJson() = JsonObject().apply {
            addProperty("displayId", displayId)
            add("path", JsonArray().apply { path.forEach(::add) })
            addProperty("locked", locked)
            addProperty("completed", completed)
            addProperty("displayed", displayed)
            addProperty("stepViewed", stepViewed)
            add("entries", JsonObject().apply { entries.forEach { (id, entry) -> add(id, Questions.json(entry)) } })
            add("tabs", JsonObject().apply { tabs.forEach { (at, panel) -> addProperty("$at", panel) } })
        }

        companion object {
            fun of(saved: JsonObject): Resume? {
                val path = (saved.get("path") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.asString }
                return Resume(
                    displayId = saved.stringField("displayId") ?: return null,
                    path = path?.takeIf { it.isNotEmpty() } ?: return null,
                    entries = (saved.get("entries") as? JsonObject)?.entrySet().orEmpty().mapNotNull { (id, entry) -> entryOf(entry)?.let { id to it } }.toMap(),
                    tabs = (saved.get("tabs") as? JsonObject)?.entrySet().orEmpty()
                        .mapNotNull { (at, panel) -> at.toIntOrNull()?.let { it to ((panel as? JsonPrimitive)?.asString?.toIntOrNull() ?: 0) } }.toMap(),
                    locked = saved.longField("locked")?.toInt() ?: 0,
                    completed = saved.booleanField("completed"),
                    displayed = saved.booleanField("displayed"),
                    stepViewed = saved.booleanField("stepViewed")
                )
            }

            /** What was entered, as [enter] had it: a tick, typed text or the values chosen. */
            private fun entryOf(saved: JsonElement): Any? = when {
                // An option's value is text or a whole number, and is matched by its type.
                saved is JsonArray -> saved.mapNotNull { (it as? JsonPrimitive)?.run { if (isNumber) asLong else asString } }
                saved is JsonPrimitive && saved.isBoolean -> saved.asBoolean
                saved is JsonPrimitive -> saved.asString
                else -> null
            }
        }
    }

    /** What's left (ms) of the display's autoDismiss and of the step's own, each null without one. */
    internal class AutoDismissLeft(val display: Long?, val step: Long?)

    /** [resume] for a message that left the screen: part way through, its autoDismiss goes on from where it stopped (correction 22). */
    fun resumeWithAutoDismissLeft(): Resume = resume(if (isPartWay) AutoDismissLeft(displayLeft, stepLeft) else null)

    /** Where it is, or for a tour on its way to a step, that step: its answers were sent as it left the one before. */
    fun resume(autoDismissLeft: AutoDismissLeft? = null): Resume = Resume(
        displayId, latestPath, entries.toMap(), tabShown.mapKeys { allTabs.indexOf(it.key) }, locked, completed, displayed,
        stepViewed = viewedStepId == latestPath.last(), autoDismissLeft
    )

    val message: Message get() = delivery.message
    val words: InAppWords = InAppWords.of(delivery.message.language)

    val displayId: String = resume?.displayId ?: UUID.randomUUID().toString()

    /** The steps the customer has taken, ending with the current one (format 9.3). */
    private val path = mutableStateListOf(*(resume?.path ?: listOf(message.steps.first().id)).toTypedArray())
    val stepId: String get() = path.last()
    val step: Step get() = message.step(stepId) ?: message.steps.first()
    /** The current step's place among the steps, from 1, for progress (correction 16). */
    val stepNumber: Int get() = message.steps.indexOfFirst { it.id == stepId } + 1

    /** Whether the step shown came by going back, for its transition. */
    var wentBack by mutableStateOf(false)
        private set
    /** Counts step changes: the drawing scrolls to the top and announces the step (format 14.8). */
    var stepChanges by mutableIntStateOf(0)
        private set

    /** What the customer entered, by question's [Component.Question.key]: kept to draw a control again (format 10.1). */
    val entries = mutableStateMapOf<String, Any>().apply { resume?.let { putAll(it.entries) } }
    /** Messages shown under controls that block the step, by the question's key (format 10.2). */
    val problems = mutableStateMapOf<String, String>()
    /** The key of the first of [problems], in the order asked. */
    var firstProblem: String? = null
        private set
    /** Counts each time problems are shown, so the drawing moves focus to the first. */
    var problemsShown by mutableIntStateOf(0)
        private set
    /** A button whose copyText just ran shows that it copied. */
    var copied by mutableStateOf<String?>(null)
        private set

    /** The customer entered something: it no longer closes by itself, nor on a tap outside (format 5.2, 14.6). */
    var entered = !resume?.entries.isNullOrEmpty()
        private set

    /** Taken off the screen. */
    var isGone by mutableStateOf(false)
        private set

    private val allTabs: List<Component.Tabs> get() = tabsIn(message)

    /** The panel each tabs component shows; the first until the customer picks another (format 6.18). */
    val tabShown = mutableStateMapOf<Component.Tabs, Int>().apply {
        resume?.tabs?.forEach { (at, panel) -> allTabs.getOrNull(at)?.let { put(it, panel) } }
    }

    fun showTab(tabs: Component.Tabs, index: Int) {
        if (movingTo != null) return
        tabShown[tabs] = index
        // A problem on a panel no longer showing is no longer in the way.
        problems.keys.retainAll(questions(stepId).map { it.key }.toSet())
    }

    /** The questions step [id] asks: on each tabs component, only those on the panel showing. */
    private fun questions(id: String?): List<Component.Question> {
        val step = id?.let { message.step(it) } ?: return emptyList()
        return Message.questionsIn(step.root) { tabShown[it] ?: 0 }
    }
    /** Steps at the start of the path the customer can't go back to, after submit (format 9.4). */
    private var locked = resume?.locked ?: 0
    private var completed = resume?.completed ?: false
    /** Reported displayed, or counted as reported (format 15.2). */
    private var displayed = resume?.displayed ?: hooks.displayedBefore
    /** The same display goes on, after waiting for its step's screen or its place. */
    private val resumed = resume != null
    /** The step last reported viewed. */
    private var viewedStepId: String? =
        // Shown again this visit: its first step counted then, as its display did.
        if (resume == null) message.steps.first().id.takeIf { displayed } else resume.stepId.takeIf { resume.stepViewed }
    /** At least half of it is in view, with the app in the foreground (format 15.2). */
    private var inView = false
    /** As the host last said, whether or not it had loaded. */
    private var seen = false
    /** Drawn, with its html documents loaded (format 17.4). */
    private var revealed = false
    private var displayedJob: Job? = null
    /** Activations before this are ignored (format 14.8). */
    private var settledAt = 0L
    private var openingEndsAt = 0L
    /** It has only just come on screen: a tap was meant for what was there before, so it does nothing (correction 26). */
    val isOpening: Boolean get() = now() < openingEndsAt
    /** The path to a tour's next step, while its element is awaited: the step before stays up, its taps ignored (correction 17). */
    private var movingTo: List<String>? = null
    private var movingJob: Job? = null
    /** The path that counts: once on the way to another step, the one to it. */
    private val latestPath: List<String> get() = movingTo ?: path.toList()
    /** Taps do nothing: it's gone, its step has only just come, or the next one is on its way. */
    private val settling: Boolean get() = isGone || movingTo != null || now() < settledAt
    private var expiryJob: Job? = null

    /** What's left of the display's autoDismiss, and of the current step's own, which replaces it there (correction 25). */
    private var displayLeft: Long? = resume?.autoDismissLeft.let { if (it != null) it.display else message.display.autoDismissMs }
    private var stepLeft: Long? = resume?.autoDismissLeft.let { if (it != null) it.step else step.autoDismissMs }
    /** Since when the time has been counting down. */
    private var autoSince: Long? = null
    private var autoJob: Job? = null
    /** The customer is touching it, or focus is inside: autoDismiss waits (format 5.2). */
    private var touched = false
    /** The latest touch landed as it opened, so a swipe it became doesn't close it (correction 26). */
    var wasTouchedAsItOpened = false
        private set
    private var focused = false
    /** Lists and full-screen videos of its own open over it. */
    private var covers = 0

    // ---- What the drawing tells it --------------------------------------------------------

    /** The customer activated [componentId], whose actions are [actions]. */
    fun activate(componentId: String, actions: List<Action>, byCustomer: Boolean = true) {
        if (settling || (byCustomer && isOpening)) return
        val onlyDismiss = actions.size == 1 && actions[0] is Action.Dismiss
        if (onlyDismiss || byCustomer) {
            sendDisplayed()
            if (onlyDismiss) {
                report("dismissed")
            } else {
                report("clicked", own = actions.any { it is Action.SetAttribute }) {
                    addProperty("stepId", stepId)
                    addProperty("componentId", componentId)
                }
            }
        }
        start(actions, After(componentId = componentId))
    }

    /** The close control, a swipe, or a tap outside a modal. */
    fun close(outside: Boolean = false) {
        // A tap outside doesn't lose what the customer entered (format 14.6).
        if (isGone || isOpening || (outside && entered)) return
        dismiss()
    }

    /** The back control (format 14.6): back a step where it can, otherwise it closes, even as it opens (correction 26). */
    fun back() {
        if (isGone) return
        // Waiting for a tour's next element, it closes: this step's answers were already sent.
        if (canGoBack && movingTo == null) {
            start(listOf(Action.Back), After())
        } else {
            dismiss()
        }
    }

    val canGoBack: Boolean get() = path.size - 2 >= locked

    fun entry(key: String): Any? = entries[key]

    private val shuffled = HashMap<String, List<Option>>()

    /** [picker]'s options in the order drawn: shuffled anew for each display, then kept, a rotation included (format 6.8). */
    fun optionsOf(picker: Component.ChoicePicker): List<Option> =
        if (picker.shuffle) shuffled.getOrPut(picker.key) { picker.options.shuffled() } else picker.options

    /** Epoch ms by Kirora's clock. */
    fun kiroraNow(): Long = hooks.kiroraNow()

    /** The customer chose [entry], which answers the step at once when [submit]. */
    fun choose(key: String, entry: Any, submit: Boolean) {
        if (settling) return
        enter(key, entry)
        if (submit) submitNow()
    }

    fun enter(key: String, entry: Any) {
        // The step's answers went as the customer left it for one still on its way.
        if (movingTo != null) return
        entries[key] = entry
        problems.remove(key)
        entered = true
        countDown()
    }

    /** A choice that answers the step at once, as its submit would (correction 16). */
    fun submitNow() {
        // As any activation: a double tap mustn't also answer the step after (format 14.8).
        if (settling || isOpening) return
        // Choosing is using the message, however soon: it was displayed before it's answered.
        sendDisplayed()
        start(listOf(Action.Submit), After())
    }

    fun imageFailed() = report("failed") { addProperty("reason", "imageFailed") }

    fun videoFailed() = report("failed") { addProperty("reason", "videoFailed") }

    /** A video first played, or first reached its end, in this display (format 15.2). */
    fun video(componentId: String, started: Boolean) {
        val type = if (started) "videoStarted" else "videoCompleted"
        if (!videoReports.add("$type:$componentId")) return
        report(type) {
            addProperty("stepId", stepId)
            addProperty("componentId", componentId)
        }
    }

    private val videoReports = HashSet<String>()

    /**
     * The html documents of the step it opens on still loading: the message isn't shown until they
     * have, and fails if one takes more than 5 seconds (format 17.4).
     */
    val htmlLoading = mutableStateListOf<String>().apply {
        // Only the open tab's: the others aren't drawn, so their HTML loads when chosen.
        addAll(Message.componentsIn(step.root, { tabShown[it] ?: 0 }) { (it as? Component.Html)?.id })
    }

    /** Drawn but not shown, nor counted as in view, until its html documents have loaded (format 17.4). */
    val loading: Boolean get() = htmlLoading.isNotEmpty()

    fun htmlLoaded(componentId: String) {
        if (htmlLoading.remove(componentId) && !loading) inView(seen)
    }

    /**
     * A countdown reached zero with `atZero: dismiss`: it closes as by itself, once it shows. One
     * still hidden (its HTML loading, or not yet in view) closes when it first does.
     */
    fun countdownEnded() {
        countdownOver = true
        closeIfCountdownEnded()
    }

    private var countdownOver = false

    private fun closeIfCountdownEnded() {
        if (!countdownOver || !inView || isGone) return
        countdownOver = false
        closeByItself()
    }

    /** Custom HTML that didn't load: never shown, so not counted, and never tried again (format 17.4). */
    fun htmlFailed() {
        if (isGone) return
        report("failed") { addProperty("reason", "htmlFailed") }
        remove(InAppPresenter.Shown(closed = true))
    }

    /** An action a custom HTML document asked for (format 17.4), checked as one from the delivery. */
    fun htmlAction(componentId: String, raw: JsonElement?, tapped: Boolean) {
        val action = MessageReader.htmlAction(raw, message) ?: return
        // Custom HTML tracks at most 10 events per display; any more are ignored (correction 20).
        if (action is Action.Track && ++htmlTracks > HTML_TRACKS) return
        if (action !is Action.OpenUrl || tapped) activate(componentId, listOf(action), byCustomer = tapped)
    }

    private var htmlTracks = 0

    /** Whether at least half of it is in view with the app in the foreground (format 15.2). */
    fun inView(visible: Boolean) {
        seen = visible
        if (loading) return
        // Checked again and again as the screen scrolls: only a change starts the second over,
        // or an inline message would never be reported displayed.
        val changed = !revealed || visible != inView
        inView = visible
        revealed = true
        if (!changed) return
        displayedJob?.cancel()
        if (!displayed && visible) {
            displayedJob = scope.launch {
                delay(DISPLAYED_AFTER_MS)
                sendDisplayed()
            }
        }
        countDown()
        closeIfCountdownEnded()
    }

    /** The customer's finger is on the message (true) or has left it. */
    fun touched(inside: Boolean) {
        if (touched == inside) return
        touched = inside
        if (inside) wasTouchedAsItOpened = isOpening
        countDown()
    }

    /** A field in the message has the focus (true) or lost it. */
    fun focused(inside: Boolean) {
        if (focused == inside) return
        focused = inside
        countDown()
    }

    /** A list to choose from, or its video in full screen, opened over it (true) or closed. */
    fun covered(open: Boolean) {
        covers += if (open) 1 else -1
        countDown()
    }

    /** The screen changed: a message whose rules no longer match goes back to waiting (format 14.6). */
    fun screenChanged() {
        if (isGone || hooks.fits(latestPath.last())) return
        movingTo?.let {
            // The step on its way waits for its screen in its turn, once any actions have run.
            movingJob?.cancel()
            if (running == 0) arrive(it)
            return
        }
        // A modal or fullscreen message with an answer stays in view.
        val interrupting = delivery.mode == "modal" || delivery.mode == "fullscreen"
        if (interrupting && entered) return
        remove(InAppPresenter.Shown(closed = false, keepForVisit = step.screens != null || isPartWay))
    }

    /** An inline message or a banner with an answer, or past its first step: it goes on from there when back (correction 22). */
    private val isPartWay: Boolean
        get() = delivery.isInlineOrBanner && (entered || latestPath.size > 1)

    /** Recalled, signed out or expired: it goes without a report (format 14.5, 14.6). */
    fun takeDown() = remove(InAppPresenter.Shown(closed = true))

    /** Its place went away, such as an inline placement leaving the screen: back to waiting. */
    fun leave() = remove(InAppPresenter.Shown(closed = false, keepForVisit = isPartWay))

    // ---- Reports ----------------------------------------------------------------------------

    private inline fun report(type: String, own: Boolean = false, more: JsonObject.() -> Unit = {}) {
        val report = hooks.newReport(type).apply {
            addProperty("displayId", displayId)
            more()
        }
        hooks.report(report, own)
    }

    /** At most once a display; closing or activating sooner still counts (format 15.2). */
    private fun sendDisplayed() {
        displayedJob?.cancel()
        if (displayed) return
        displayed = true
        report("displayed")
        stepViewed()
        hooks.noteDisplayed()
        if (path.size > 1) hooks.stepReached()
    }

    /** The current step shows. Before the message counts as displayed, this waits and goes right after that. */
    private fun stepViewed() {
        if (!displayed) return
        viewedStepId = stepId
        report("stepViewed") { addProperty("stepId", stepId) }
    }

    private fun dismiss(reason: String? = null) {
        sendDisplayed()
        report("dismissed") { reason?.let { addProperty("reason", it) } }
        remove(InAppPresenter.Shown(closed = true))
    }

    /** With no action of the customer's: once the response completed, that's why (correction 25). */
    private fun closeByItself() = dismiss(reason = if (completed) "completed" else "autoDismiss")

    /** Runs autoDismiss's countdown while it's on screen, in view, and nothing holds it. */
    private fun countDown() {
        pauseCountdown()
        // An entry ends the display's time; a step with its own asks nothing.
        val left = stepLeft ?: displayLeft.takeUnless { entered } ?: return
        if (isGone || movingTo != null || !revealed || !inView || touched || focused || covers > 0) return
        autoSince = now()
        autoJob = scope.launch {
            delay(maxOf(left, 0L))
            closeByItself()
        }
    }

    private fun pauseCountdown() {
        autoJob?.cancel()
        val spent = now() - (autoSince ?: return)
        autoSince = null
        if (stepLeft != null) stepLeft = stepLeft?.minus(spent) else displayLeft = displayLeft?.minus(spent)
    }

    /** It closes at its expiry, unless the customer has entered something (format 14.6). */
    private fun expireLater() {
        expiryJob = scope.launch {
            while (true) {
                val left = delivery.expiresAt - hooks.kiroraNow()
                if (left <= 0) break
                delay(minOf(left, 60 * 60_000L))
            }
            if (!entered) remove(InAppPresenter.Shown(closed = true))
        }
    }

    private fun remove(outcome: InAppPresenter.Shown) {
        if (isGone) return
        // On the way to a tour's next step, this one's answers went as it was left.
        if (movingTo == null && (outcome.closed || outcome.snoozedForMs != null)) sendAnswered()
        isGone = true
        displayedJob?.cancel()
        pauseCountdown()
        expiryJob?.cancel()
        movingJob?.cancel()
        hooks.gone(outcome)
    }

    // ---- Actions ----------------------------------------------------------------------------

    /** What the actions so far leave to do once they've all run. */
    private class After(
        val componentId: String? = null,
        var dismiss: Boolean = false,
        /** A submit ran, so the response completes once nothing more is asked. */
        var submitted: Boolean = false,
        var followOn: Boolean = false,
        var snoozeMs: Long? = null
    )

    /** Lists of actions still running: one waits while a push prompt is open. */
    private var running = 0

    private fun start(actions: List<Action>, after: After) {
        running++
        run(actions, after)
    }

    /**
     * Runs [actions] in turn, stopping at one that fails or is blocked (format 9.1), unless a submit
     * went through before it: the answers are given, so the message still ends or goes on (correction
     * 23). A push prompt holds the rest until it closes (format 9.7); they then run if the message is
     * still open.
     */
    private fun run(actions: List<Action>, after: After) {
        for ((index, action) in actions.withIndex()) {
            when (action) {
                is Action.RequestPushPermission -> {
                    val rest = actions.drop(index + 1)
                    // The message ends after the prompt, which the app may not outlive: the answers go first.
                    if (after.submitted && endsMessage(after, rest)) complete(null)
                    scope.launch {
                        // Android's prompt is over it: it doesn't close by itself meanwhile.
                        covered(true)
                        try {
                            hooks.requestPush(action.marketingConsent)
                        } finally {
                            covered(false)
                        }
                        if (!isGone) run(rest, after)
                    }
                    return
                }
                // Only https and the app's schemes (format 17.3); one that can't open stops the rest.
                is Action.OpenUrl -> if (!open(action) && !after.submitted) return finish(after)
                is Action.Track -> hooks.track(action.name, action.properties)
                is Action.CopyText -> {
                    hooks.copyText(action.text)
                    after.componentId?.let { id ->
                        copied = id
                        scope.launch {
                            delay(COPIED_MS)
                            if (copied == id) copied = null
                        }
                    }
                }
                is Action.PerformAction -> if (!perform(action) && !after.submitted) return finish(after)
                is Action.GoToStep -> {
                    if (!stepAnswered()) return finish(after)
                    val to = target(action)
                    if (after.submitted) complete(to)
                    goTo(to)
                }
                is Action.Submit -> {
                    if (!stepAnswered()) return finish(after)
                    after.submitted = true
                    // A later step change, dismiss or message in the same list says where it goes; without one,
                    // the step's `next` or the following one; after the last, the end.
                    val later = actions.drop(index + 1)
                    if (later.none { it is Action.GoToStep || it is Action.Dismiss || it is Action.ShowMessage }) {
                        val at = message.steps.indexOfFirst { it.id == stepId }
                        val to = message.steps[at].next ?: message.steps.getOrNull(at + 1)?.id
                        if (to == null) {
                            after.dismiss = true
                        } else {
                            complete(to)
                            goTo(to)
                        }
                    }
                }
                is Action.Back -> if (canGoBack) moveTo(path.dropLast(1))
                is Action.Dismiss -> after.dismiss = true
                is Action.Snooze -> after.snoozeMs = action.durationMs
                is Action.ShowMessage -> after.followOn = true
                is Action.Complete -> complete(null, now = true)
                is Action.RequestReview -> hooks.requestReview()
                // Kirora saves it when the click is reported (format 9.9).
                is Action.SetAttribute -> Unit
            }
            if (isGone) return
        }
        finish(after)
    }

    /** Whether a list ends the message once [rest] of it has run. A snooze only puts it off. */
    private fun endsMessage(after: After, rest: List<Action>): Boolean =
        after.snoozeMs == null && rest.none { it is Action.Snooze } &&
            (after.dismiss || after.followOn || rest.any { it is Action.Dismiss || it is Action.ShowMessage })

    private fun open(action: Action.OpenUrl): Boolean =
        hooks.openLink(Questions.link(action.url, action.answers.mapNotNull { (name, questionId) -> choice(questionId)?.let { name to it } }))

    private fun perform(action: Action.PerformAction): Boolean = hooks.runAction(
        KiroraInAppAction(action.action, action.valueQuestionId?.let(::choice) ?: action.value, delivery.messageId, delivery.dispatchId)
    )

    /** The one option chosen for [questionId], as text; never what was typed, even for custom HTML that asks (correction 25). */
    private fun choice(questionId: String): String? {
        val picker = latestPath.flatMap(::questions).firstOrNull { it.questionId == questionId } as? Component.ChoicePicker
        return picker?.takeUnless { it.multiple }?.let { (outcome(it) as? Outcome.Answered)?.value?.toString() }
    }

    private fun finish(after: After) {
        if (isGone) return
        running--
        val snooze = after.snoozeMs
        when {
            snooze != null -> {
                // Its click tells Kirora; this counts it apart from a close.
                report("dismissed") { addProperty("reason", "snoozed") }
                // One snoozed on a step with screens of its own comes back on that step (correction 17),
                // or on the one it was going to.
                val back = message.step(latestPath.last()) ?: step
                remove(InAppPresenter.Shown(closed = false, snoozedForMs = snooze, keepForVisit = back.screens != null))
            }
            after.dismiss || after.followOn -> {
                if (after.submitted) {
                    complete(null)
                    // Its click alone doesn't close it for Kirora: an answer may have been missing (correction 23).
                    report("dismissed") { addProperty("reason", "completed") }
                }
                remove(InAppPresenter.Shown(closed = true, followOn = if (after.followOn) after.componentId else null))
            }
            // To a step on another screen, which one of the actions may have opened.
            running == 0 && movingJob?.isActive != true -> movingTo?.let(::goOn)
        }
    }

    /**
     * After a submit, on the way to step [to] (null: the end): the response completes, with every
     * step's answers, once nothing more is asked. [now]: a complete action, wherever it is.
     */
    private fun complete(to: String?, now: Boolean = false) {
        if (completed) return
        if (!now && questions(to).isNotEmpty()) return
        completed = true
        locked = latestPath.size
        val answers = answers()
        report("completed") { add("answers", answersJson(answers)) }
        if (path.size > 1) hooks.stepReached()
    }

    /** Where [action] goes: its first branch whose condition holds, or its own step. */
    private fun target(action: Action.GoToStep): String {
        val answers = answers()
        return action.branches.firstOrNull { Questions.holds(it.first, answers) }?.second ?: action.stepId
    }

    /** Goes to [to]: back along the path if it's on it, otherwise on (format 9.3). */
    private fun goTo(to: String) {
        val index = path.indexOf(to)
        // Not to the current step, or to one before a submit (format 9.4).
        if (index == path.lastIndex || (index in 0 until locked)) return
        moveTo(if (index >= 0) path.take(index + 1) else path + to)
    }

    /** Goes on to the last step of [steps], the path from the first. */
    private fun moveTo(steps: List<String>) {
        sendAnswered()
        goOn(steps)
    }

    private fun goOn(steps: List<String>) {
        val to = steps.last()
        movingJob?.cancel()
        val fits = hooks.fits(to)
        // One for another screen goes to wait there once the actions with it have run, such as a snooze.
        if (if (fits) hooks.elementPresent(to) else running == 0) {
            arrive(steps)
            return
        }
        // A tour's step whose element isn't on screen: the step before stays up until it is, with no
        // second Confirm (correction 17).
        movingTo = steps
        // It doesn't close by itself meanwhile.
        pauseCountdown()
        // Kept from here, as the element may take a while and the app may end first.
        hooks.stepReached()
        if (!fits) return
        movingJob = scope.launch {
            if (hooks.awaitElement(to)) {
                arrive(steps)
            } else {
                report("failed") {
                    addProperty("reason", "elementMissing")
                    addProperty("stepId", to)
                }
                remove(InAppPresenter.Shown(closed = false))
            }
        }
    }

    private fun arrive(steps: List<String>) {
        val back = steps.size < path.size
        movingJob?.cancel()
        movingTo = null
        pauseCountdown()
        // Never empty, as the drawing reads its last.
        while (path.size > steps.size) path.removeAt(path.lastIndex)
        if (path.size < steps.size) path.add(steps.last())
        stepLeft = step.autoDismissMs
        problems.clear()
        // On another screen: it waits there, and goes on at this step when one of its screens
        // opens (correction 17).
        if (!hooks.fits(stepId)) {
            remove(InAppPresenter.Shown(closed = false, keepForVisit = step.screens != null || isPartWay))
            return
        }
        wentBack = back
        stepChanges++
        settledAt = now() + STEP_SETTLE_MS
        stepViewed()
        hooks.stepReached()
        countDown()
    }

    /** The answers that count, from the steps on the path (format 10.1). */
    fun answers(stepIds: List<String> = latestPath): Map<String, Any> {
        val answers = LinkedHashMap<String, Any>()
        for (id in stepIds) {
            for (question in questions(id)) {
                val outcome = outcome(question) as? Outcome.Answered ?: continue
                answers[question.questionId] = outcome.value
                // An "Other" option's words, under their own id, while it's chosen.
                if (question is Component.ChoicePicker) {
                    val chosen = (outcome.value as? List<*>) ?: listOf(outcome.value)
                    val other = question.options.firstOrNull { it.other != null && it.value in chosen }?.other
                    val words = (other?.let { entries[it.questionId] } as? String)?.trim()
                    if (other != null && !words.isNullOrEmpty()) answers[other.questionId] = words
                }
            }
        }
        return answers
    }

    fun outcome(question: Component.Question): Outcome = Questions.outcome(question, entries[question.key], message.language)

    /** The current step's answers, as the customer leaves it or it closes (format 15.2). */
    private fun sendAnswered() {
        // A step the response was completed on: its answers went with it.
        if (completed && path.size <= locked) return
        val answers = answers(listOf(stepId))
        if (answers.isNotEmpty()) {
            report("answered") {
                addProperty("stepId", stepId)
                add("answers", answersJson(answers))
            }
        }
    }

    private fun answersJson(answers: Map<String, Any>) = JsonObject().apply {
        answers.forEach { (id, value) -> add(id, Questions.json(withinLimits(value))) }
    }

    /** Kirora refuses a report over its limits: 1,000 characters of text, 20 choices of 100 characters. */
    private fun withinLimits(value: Any): Any = when (value) {
        is String -> Questions.within(value, ANSWER_MAX)
        is List<*> -> value.take(CHOICES_MAX).map { if (it is String) it.take(CHOICE_MAX) else it }
        else -> value
    }

    /** Whether the current step can be left: if not, the controls in the way show why (format 10.2). */
    private fun stepAnswered(): Boolean {
        val found = LinkedHashMap<String, String>()
        for (question in questions(stepId)) {
            Questions.problem(question, outcome(question), words)?.let { found[question.key] = it }
        }
        if (found.isEmpty()) return true
        problems.clear()
        problems.putAll(found)
        firstProblem = found.keys.first()
        problemsShown++
        hooks.announce(found.values.first())
        return false
    }

    /** On screen: the customer sees its first step, or the one it goes on at. */
    fun opened() {
        if (isGone) return
        // Not for one shown again this visit: its first step counted then, as its display did.
        if (resumed && viewedStepId != stepId) stepViewed()
        if (path.size > 1) hooks.stepReached()
    }

    /** It's about to be drawn on a screen: as it opens, and again after a rotation or on the next screen. */
    fun appearing() {
        // Until it's drawn, however long a slow phone takes.
        openingEndsAt = Long.MAX_VALUE
    }

    /** Its first frame there was drawn. */
    fun drawn() {
        openingEndsAt = now() + OPENING_MS
    }

    // Last, once every property above is set.
    init {
        expireLater()
        if (loading) {
            scope.launch {
                delay(HTML_LOAD_MS)
                if (loading) htmlFailed()
            }
        }
    }

    companion object {
        private fun tabsIn(message: Message): List<Component.Tabs> =
            message.steps.flatMap { step -> Message.componentsIn(step.root, null) { it as? Component.Tabs } }

        /** The `track` actions custom HTML may run per display. */
        const val HTML_TRACKS = 10

        /** A message counts as displayed after a continuous second in view (format 15.2). */
        const val DISPLAYED_AFTER_MS = 1_000L
        /** After a change of step, activations are ignored this long (format 14.8). */
        const val STEP_SETTLE_MS = 300L
        /** After it comes on screen, activations are ignored this long (correction 26). */
        const val OPENING_MS = STEP_SETTLE_MS
        private const val COPIED_MS = 2_000L
        /** A custom HTML document not loaded by then has failed (format 17.4). */
        const val HTML_LOAD_MS = 5_000L
    }
}
