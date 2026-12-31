package com.kirora.androidsdk.inapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kirora.androidsdk.model.KiroraInAppAction
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The display's rules, without drawing: actions (format 9), questions (10), reports (15.2), closing (14.6). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
internal class MessageDisplayTest {

    private class Hooks(private val now: () -> Long) : DisplayHooks {
        val reports = ArrayList<JsonObject>()
        val links = ArrayList<String>()
        val actions = ArrayList<KiroraInAppAction>()
        var outcome: InAppPresenter.Shown? = null
        var handlesActions = true

        val types: List<String> get() = reports.map { it.get("type").asString }
        fun report(type: String) = reports.single { it.get("type").asString == type }

        override fun newReport(type: String) = JsonObject().apply {
            addProperty("messageId", "11111111-1111-4111-8111-111111111111")
            addProperty("type", type)
        }
        override fun report(report: JsonObject, own: Boolean) {
            reports.add(report)
        }
        override fun openLink(url: String): Boolean {
            links.add(url)
            return url.startsWith("https://") || url.startsWith("exampleapp://")
        }
        override fun track(name: String, properties: JsonObject?) = Unit
        override fun copyText(text: String) = Unit
        override fun requestReview() = Unit
        /** Ends the push prompt; null when it ends at once. */
        var prompt: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        override suspend fun requestPush(marketingConsent: Boolean) {
            prompt?.await()
        }
        var stepsReached = 0
        override fun stepReached() {
            stepsReached++
        }
        override fun runAction(action: KiroraInAppAction): Boolean {
            actions.add(action)
            return handlesActions
        }
        /** Steps for another screen than the one open. */
        val elsewhere = HashSet<String>()
        override fun fits(stepId: String) = stepId !in elsewhere
        /** Set, a step's element isn't on screen: this says whether it comes. */
        var element: kotlinx.coroutines.CompletableDeferred<Boolean>? = null
        override fun elementPresent(stepId: String) = element == null
        override suspend fun awaitElement(stepId: String) = element!!.await()
        override var displayedBefore = false
        override fun noteDisplayed() = Unit
        override fun kiroraNow() = now()
        override fun announce(text: String) = Unit
        override fun gone(outcome: InAppPresenter.Shown) {
            this.outcome = outcome
        }
    }

    private val scope = TestScope()
    private val hooks = Hooks { scope.testScheduler.currentTime }

    private fun display(steps: String, display: String = """{ "mode": "modal" }""", html: Boolean = false, opening: Boolean = false): MessageDisplay {
        val json = deliveryJson {
            add("display", JsonParser.parseString(display))
            add("steps", JsonParser.parseString(steps))
        }
        val delivery = (DeliveryCheck.check(json.toString(), Allowed(html = html, push = true)) as Checked.Ok).delivery
        return MessageDisplay(delivery, hooks, scope) { scope.testScheduler.currentTime }.also {
            it.opened()
            it.drawn()
            if (!opening) scope.advanceTimeBy(MessageDisplay.OPENING_MS)
        }
    }

    /** Annex A.1: a modal with two buttons. */
    private val signIn = """
        [ { "id": "main", "root": { "type": "column", "gap": 12, "children": [
          { "type": "text", "variant": "title", "text": "New sign-in to your account" },
          { "type": "button", "id": "secure", "text": "Secure my account", "variant": "primary", "width": "fill",
            "actions": [ { "type": "openUrl", "url": "exampleapp://security" }, { "type": "dismiss" } ] },
          { "type": "button", "id": "mine", "text": "It was me", "variant": "link", "width": "fill",
            "actions": [ { "type": "dismiss" } ] }
        ] } } ]
    """

    /** Annex A.2: a rating that branches to `why` at 3 or less, otherwise to `thanks`. */
    private val rating = """
        [ { "id": "rate", "root": { "type": "column", "children": [
            { "type": "choicePicker", "questionId": "rating", "label": "Rate your order", "displayStyle": "stars", "required": true,
              "options": [ { "value": 1, "label": "1 star" }, { "value": 2, "label": "2 stars" }, { "value": 3, "label": "3 stars" },
                           { "value": 4, "label": "4 stars" }, { "value": 5, "label": "5 stars" } ] },
            { "type": "button", "id": "next", "text": "Next",
              "actions": [ { "type": "goToStep", "stepId": "thanks",
                "branches": [ { "when": { "questionId": "rating", "operator": "lte", "value": 3 }, "stepId": "why" } ] } ] }
          ] } },
          { "id": "why", "root": { "type": "column", "children": [
            { "type": "textField", "questionId": "reason", "label": "What went wrong?" },
            { "type": "button", "id": "send", "text": "Send", "actions": [ { "type": "submit" } ] } ] } },
          { "id": "thanks", "root": { "type": "text", "text": "Thank you" } } ]
    """

    @Test
    fun aButtonRunsItsActionsInOrderThenCloses() {
        val display = display(signIn)
        display.activate("secure", (display.step.root as Component.Container).children.filterIsInstance<Component.Button>().first().actions)
        assertEquals(listOf("exampleapp://security"), hooks.links)
        // A click, not a dismiss: dismissed is only for dismiss on its own (format 15.2).
        assertEquals(listOf("displayed", "stepViewed", "clicked"), hooks.types)
        assertEquals("secure", hooks.report("clicked").get("componentId").asString)
        assertTrue(hooks.outcome!!.closed)
        assertTrue(display.isGone)
    }

    @Test
    fun tapsJustAfterItOpensDoNothing() {
        val display = display(signIn, opening = true)
        fun tapEverything() {
            display.activate("mine", listOf(Action.Dismiss))
            display.close(outside = true)
            display.close()
        }
        tapEverything()
        scope.advanceTimeBy(299)
        tapEverything()
        assertFalse(display.isGone)
        assertEquals("nothing reported", emptyList<String>(), hooks.types)

        scope.advanceTimeBy(1)
        display.activate("mine", listOf(Action.Dismiss))
        assertTrue(display.isGone)
        assertEquals(listOf("displayed", "stepViewed", "dismissed"), hooks.types)
    }

    @Test
    fun tapsWaitAgainWhenItIsDrawnOnAnotherScreen() {
        val display = display(signIn)
        display.appearing()
        // A slow phone, still drawing its first frame there.
        scope.advanceTimeBy(1_000)
        display.close()
        assertFalse(display.isGone)
        display.drawn()
        scope.advanceTimeBy(299)
        display.close()
        assertFalse(display.isGone)
        scope.advanceTimeBy(1)
        display.close()
        assertTrue(display.isGone)
    }

    @Test
    fun anAnswerTappedAsItOpensIsKeptButNotSubmitted() {
        val display = display(rating, opening = true)
        display.choose("rating", listOf(5L), submit = true)
        assertEquals(listOf(5L), display.entry("rating"))
        assertEquals(emptyList<String>(), hooks.types)
        scope.advanceTimeBy(300)
        display.choose("rating", listOf(5L), submit = true)
        assertEquals("why", display.stepId)
    }

    @Test
    fun aButtonSaysCopiedOnlyWhenItCopied() {
        val copy = listOf(Action.CopyText("SAVE"))
        val display = display(
            """[ { "id": "one", "root": { "type": "text", "text": "One" } }, { "id": "two", "root": { "type": "text", "text": "Two" } } ]""",
            opening = true
        )
        display.activate("copy", copy)
        assertNull("as it opens", display.copied)
        scope.advanceTimeBy(300)
        display.activate("go", listOf(Action.GoToStep("two", emptyList())))
        display.activate("copy", copy)
        assertEquals("two", display.stepId)
        assertNull("just after a change of step", display.copied)
        scope.advanceTimeBy(300)
        display.activate("copy", copy)
        assertEquals("copy", display.copied)
    }

    @Test
    fun backClosesItEvenAsItOpens() {
        val display = display(signIn, opening = true)
        display.back()
        assertTrue(display.isGone)
    }

    @Test
    fun customHtmlsOwnActionsDoNotWaitButATapInItDoes() {
        val display = display("""[ { "id": "main", "root": { "type": "html", "id": "page", "title": "Page", "html": "<p>Hi</p>" } } ]""", html = true, opening = true)
        val dismiss = JsonParser.parseString("""{ "type": "dismiss" }""")
        display.htmlAction("page", dismiss, tapped = true)
        assertFalse(display.isGone)
        display.htmlAction("page", dismiss, tapped = false)
        assertTrue(display.isGone)
    }

    @Test
    fun aLinkThatCannotOpenStopsTheActionsAfterIt() {
        val display = display(signIn)
        display.activate("bad", listOf(Action.OpenUrl("ftp://example.com"), Action.Dismiss))
        assertNull("the dismiss after it doesn't run", hooks.outcome)
        assertFalse(display.isGone)
    }

    @Test
    fun theCloseControlDismissesAndCountsTheDisplay() {
        val display = display(signIn)
        display.close()
        assertEquals(listOf("displayed", "stepViewed", "dismissed"), hooks.types)
        assertTrue(hooks.outcome!!.closed)
    }

    @Test
    fun displayedIsReportedAfterASecondInView() {
        val display = display(signIn)
        display.inView(true)
        scope.advanceTimeBy(999)
        scope.runCurrent()
        assertFalse("displayed" in hooks.types)
        scope.advanceTimeBy(2)
        scope.runCurrent()
        assertEquals(1, hooks.types.count { it == "displayed" })
    }

    @Test
    fun checkingAgainThatItIsInViewDoesNotStartTheSecondOver() {
        val display = display(signIn)
        display.inView(true)
        repeat(4) {
            scope.advanceTimeBy(300)
            scope.runCurrent()
            display.inView(true)
        }
        assertEquals(1, hooks.types.count { it == "displayed" })
    }

    @Test
    fun aNumberTooLongToHoldIsNotAnAnswer() {
        // 400 digits would be infinite: JSON can't hold it, so every later report would fail too.
        val display = display(
            """
            [ { "id": "s", "root": { "type": "column", "children": [
              { "type": "textField", "questionId": "count", "label": "How many", "inputType": "number" },
              { "type": "button", "id": "send", "text": "Send", "actions": [ { "type": "submit" } ] } ] } } ]
            """
        )
        display.enter("count", "9".repeat(400))
        val send = (display.step.root as Component.Container).children.filterIsInstance<Component.Button>().single()
        display.activate("send", send.actions)
        assertTrue(display.problems.containsKey("count"))
    }

    @Test
    fun aRequiredQuestionKeepsTheCustomerOnItsStep() {
        val display = display(rating)
        val next = (display.step.root as Component.Container).children.filterIsInstance<Component.Button>().single()
        display.activate("next", next.actions)
        assertEquals("rate", display.stepId)
        assertTrue(display.problems.containsKey("rating"))
    }

    @Test
    fun aBranchGoesWhereTheAnswerLeads() {
        val display = display(rating)
        val next = (display.step.root as Component.Container).children.filterIsInstance<Component.Button>().single()
        display.enter("rating", listOf(2L))
        display.activate("next", next.actions)
        assertEquals("why", display.stepId)
        assertEquals(2L, display.answers()["rating"])
    }

    @Test
    fun aHighRatingGoesToTheOtherStep() {
        val display = display(rating)
        val next = (display.step.root as Component.Container).children.filterIsInstance<Component.Button>().single()
        display.enter("rating", listOf(5L))
        display.activate("next", next.actions)
        assertEquals("thanks", display.stepId)
    }

    @Test
    fun goingBackReturnsToTheEarlierStepWithItsAnswer() {
        val display = display(rating)
        val next = (display.step.root as Component.Container).children.filterIsInstance<Component.Button>().single()
        display.enter("rating", listOf(1L))
        display.activate("next", next.actions)
        assertTrue(display.canGoBack)
        display.back()
        assertEquals("rate", display.stepId)
        assertEquals(listOf(1L), display.entry("rating"))
    }

    @Test
    fun snoozingClosesForNowAndAsksAgainLater() {
        val display = display(
            """[ { "id": "main", "root": { "type": "button", "id": "later", "text": "Later",
                 "actions": [ { "type": "snooze", "for": { "value": 1, "unit": "hours" } } ] } } ]"""
        )
        display.activate("later", (display.step.root as Component.Button).actions)
        val outcome = hooks.outcome!!
        assertFalse(outcome.closed)
        assertEquals(3_600_000L, outcome.snoozedForMs)
        assertEquals("snoozed", hooks.report("dismissed").get("reason").asString)
    }

    @Test
    fun showMessageClosesItForTheMessageItOpens() {
        val display = display(
            """[ { "id": "main", "root": { "type": "button", "id": "more", "text": "Tell me more",
                 "actions": [ { "type": "showMessage", "templateId": "33333333-3333-4333-8333-333333333333" } ] } } ]"""
        )
        display.activate("more", (display.step.root as Component.Button).actions)
        assertEquals("more", hooks.outcome!!.followOn)
        assertTrue(hooks.outcome!!.closed)
    }

    @Test
    fun anAppActionGoesToTheApp() {
        val display = display(
            """[ { "id": "main", "root": { "type": "button", "id": "chat", "text": "Chat with us",
                 "actions": [ { "type": "performAction", "action": "openChat", "value": "billing" }, { "type": "dismiss" } ] } } ]"""
        )
        display.activate("chat", (display.step.root as Component.Button).actions)
        assertEquals("openChat", hooks.actions.single().action)
        assertEquals("billing", hooks.actions.single().value)
        assertTrue(hooks.outcome!!.closed)
    }

    @Test
    fun anAppActionWithoutAHandlerLeavesTheMessageOpen() {
        hooks.handlesActions = false
        val display = display(
            """[ { "id": "main", "root": { "type": "button", "id": "chat", "text": "Chat with us",
                 "actions": [ { "type": "performAction", "action": "openChat" }, { "type": "dismiss" } ] } } ]"""
        )
        display.activate("chat", (display.step.root as Component.Button).actions)
        assertNull(hooks.outcome)
    }

    @Test
    fun autoDismissCountsOnlyWhileInView() {
        val display = display(signIn, """{ "mode": "modal", "autoDismiss": { "value": 5, "unit": "seconds" } }""")
        display.inView(true)
        scope.advanceTimeBy(3_000)
        display.inView(false)
        scope.advanceTimeBy(10_000)
        scope.runCurrent()
        assertNull("out of view, it waits", hooks.outcome)
        display.inView(true)
        scope.advanceTimeBy(2_001)
        scope.runCurrent()
        assertEquals("autoDismiss", hooks.report("dismissed").get("reason").asString)
    }

    @Test
    fun autoDismissWaitsWhileAListOrFullScreenVideoIsOpen() {
        val display = display(signIn, """{ "mode": "modal", "autoDismiss": { "value": 5, "unit": "seconds" } }""")
        display.inView(true)
        display.covered(true)
        scope.advanceTimeBy(10_000)
        scope.runCurrent()
        assertNull("something is open over it", hooks.outcome)
        display.covered(false)
        scope.advanceTimeBy(5_001)
        scope.runCurrent()
        assertEquals("autoDismiss", hooks.report("dismissed").get("reason").asString)
    }

    @Test
    fun autoDismissStopsOnceTheCustomerEntersSomething() {
        val display = display(rating, """{ "mode": "modal", "autoDismiss": { "value": 3, "unit": "seconds" } }""")
        display.inView(true)
        display.enter("rating", listOf(4L))
        scope.advanceTimeBy(10_000)
        scope.runCurrent()
        assertNull(hooks.outcome)
    }

    @Test
    fun submittingCompletesTheResponseOnceNothingMoreIsAsked() {
        val display = display(rating)
        val next = (display.step.root as Component.Container).children.filterIsInstance<Component.Button>().single()
        display.enter("rating", listOf(2L))
        display.activate("next", next.actions)
        display.enter("reason", "Late")
        scope.advanceTimeBy(400)
        val send = (display.step.root as Component.Container).children.filterIsInstance<Component.Button>().single()
        display.activate("send", send.actions)
        // On to the following step, which asks nothing more: the response is complete.
        assertEquals("thanks", display.stepId)
        val completed = hooks.report("completed").getAsJsonObject("answers")
        assertEquals(2, completed.get("rating").asInt)
        assertEquals("Late", completed.get("reason").asString)
    }

    @Test
    fun aReportedAnswerKeepsToKirorasLimits() {
        val display = display(rating)
        val next = (display.step.root as Component.Container).children.filterIsInstance<Component.Button>().single()
        display.enter("rating", listOf(2L))
        display.activate("next", next.actions)
        // An answer typed in no field with a limit of its own, such as an email address.
        display.enter("reason", "x".repeat(1_500))
        scope.advanceTimeBy(400)
        val send = (display.step.root as Component.Container).children.filterIsInstance<Component.Button>().single()
        display.activate("send", send.actions)
        val completed = hooks.report("completed").getAsJsonObject("answers")
        assertEquals(1_000, completed.get("reason").asString.length)
    }

    /** Correction 20: monthly and yearly plans behind tabs, each a required question. */
    private val plans = """
        [ { "id": "plans", "root": { "type": "column", "children": [
          { "type": "tabs", "tabs": [
            { "label": "Monthly", "children": [ { "type": "choicePicker", "questionId": "plan_monthly", "label": "Plan", "required": true,
              "options": [ { "value": "plus", "label": "Plus", "detail": "$10 / month" }, { "value": "pro", "label": "Pro" } ] } ] },
            { "label": "Yearly", "children": [ { "type": "choicePicker", "questionId": "plan_yearly", "label": "Plan", "required": true,
              "options": [ { "value": "plus", "label": "Plus", "detail": "$96 / year" }, { "value": "pro", "label": "Pro" } ] } ] } ] },
          { "type": "button", "id": "go", "text": "Continue", "actions": [ { "type": "submit" } ] } ] } } ]
    """

    private fun MessageDisplay.tabs() = (step.root as Component.Container).children.filterIsInstance<Component.Tabs>().single()
    private fun MessageDisplay.go() = (step.root as Component.Container).children.filterIsInstance<Component.Button>().single()

    @Test
    fun choosingAtOnceReportsDisplayedBeforeItsSubmit() {
        val display = display(
            """
            [ { "id": "s", "root": { "type": "column", "children": [
              { "type": "choicePicker", "questionId": "plan", "label": "Which plan?", "submitOnChoose": true, "options": [
                { "value": "a", "label": "Basic" }, { "value": "b", "label": "Pro" } ] } ] } } ]
            """
        )
        display.inView(true)
        // Within the second that counts as displayed by itself.
        display.enter("plan", "a")
        display.submitNow()
        assertEquals(1, hooks.types.count { it == "displayed" })
        assertTrue("${hooks.types}", hooks.types.indexOf("displayed") < hooks.types.indexOf("completed"))
        // It was the last step, so the answer also closed it (correction 23).
        assertEquals(1, hooks.types.count { it == "completed" })
        assertEquals("completed", hooks.report("dismissed").get("reason").asString)
        assertTrue("${hooks.types}", hooks.types.indexOf("completed") < hooks.types.indexOf("dismissed"))
    }

    private val tour = """
        [ { "id": "a", "root": { "type": "column", "children": [
            { "type": "button", "id": "next", "text": "Next", "actions": [ { "type": "goToStep", "stepId": "b" } ] } ] } },
          { "id": "b", "target": { "elementId": "two" }, "root": { "type": "column", "children": [ { "type": "text", "text": "Here" } ] } } ]
    """

    /** On the first step of a tour, with Next pressed while the second step's element is off screen. */
    private fun waitingTour(element: kotlinx.coroutines.CompletableDeferred<Boolean>): MessageDisplay {
        val display = display(tour, """{ "mode": "tooltip", "elementId": "one" }""")
        display.inView(true)
        scope.advanceTimeBy(2_000)
        hooks.element = element
        val next = (display.step.root as Component.Container).children.filterIsInstance<Component.Button>().single()
        display.activate("next", next.actions)
        // Ignored while it waits.
        display.activate("next", next.actions)
        scope.runCurrent()
        assertEquals("the step before stays up", "a", display.stepId)
        assertNull(hooks.outcome)
        assertEquals("${hooks.types}", 1, hooks.types.count { it == "clicked" })
        return display
    }

    @Test
    fun backAndATapOutsideCloseATourThatWaitsForItsNextStepsElement() {
        for (closeIt in listOf<(MessageDisplay) -> Unit>({ it.back() }, { it.close(outside = true) })) {
            val element = kotlinx.coroutines.CompletableDeferred<Boolean>()
            val display = waitingTour(element)
            closeIt(display)
            assertTrue(display.isGone)
            assertEquals("dismissed", hooks.types.last())
            element.complete(true)
            scope.runCurrent()
            assertEquals("a", display.stepId)
            hooks.reports.clear()
            hooks.outcome = null
        }
    }

    @Test
    fun anAnswerLeftWithBackIsNotPassedOnWhileTheStepBeforeIsAwaited() {
        for (elsewhere in listOf(false, true)) {
            hooks.element = null
            hooks.links.clear()
            val display = display("""[ { "id": "a", "root": { "type": "text", "text": "One" } }, { "id": "b", "root": { "type": "column", "children": [
                { "type": "choicePicker", "questionId": "plan", "label": "Plan", "options": [ { "value": "pro", "label": "Pro" }, { "value": "plus", "label": "Plus" } ] } ] } } ]""",
                """{ "mode": "tooltip", "elementId": "one" }""")
            display.activate("next", listOf(Action.GoToStep("b", emptyList())))
            scope.advanceTimeBy(2_000)
            assertEquals("b", display.stepId)
            display.enter("plan", listOf("pro"))
            if (elsewhere) hooks.element = kotlinx.coroutines.CompletableDeferred()
            display.activate("go", listOf(Action.Back, Action.OpenUrl("https://acme.test", listOf("plan" to "plan"))))
            scope.runCurrent()
            assertEquals("elsewhere $elsewhere", listOf("https://acme.test"), hooks.links)
            hooks.outcome = null
        }
    }

    @Test
    fun aTourDoesNotCloseByItselfWhileItWaitsForItsNextStepsElement() {
        val element = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val display = display("""[ { "id": "a", "root": { "type": "text", "text": "One" } }, { "id": "b", "root": { "type": "text", "text": "Two" } } ]""",
            """{ "mode": "banner", "position": "top", "autoDismiss": { "value": 3, "unit": "seconds" } }""")
        display.inView(true)
        scope.advanceTimeBy(1_000)
        hooks.element = element
        display.activate("next", listOf(Action.GoToStep("b", emptyList())))
        scope.advanceTimeBy(60_000)
        assertNull("still waiting", hooks.outcome)
        element.complete(true)
        scope.runCurrent()
        assertEquals("b", display.stepId)
        scope.advanceTimeBy(60_000)
        assertTrue("its time goes on", hooks.outcome!!.closed)
    }

    @Test
    fun aSnoozeWithAStepOnAnotherScreenIsKeptEvenIfTheScreenIsCheckedDuringThePushPrompt() {
        for (prompted in listOf(false, true)) {
            hooks.outcome = null
            val prompt = kotlinx.coroutines.CompletableDeferred<Unit>()
            hooks.prompt = prompt
            hooks.elsewhere.add("b")
            val display = display(tour, """{ "mode": "tooltip", "elementId": "one" }""")
            display.inView(true)
            scope.advanceTimeBy(2_000)
            display.activate("later", listOfNotNull(Action.GoToStep("b", emptyList()), Action.RequestPushPermission(false).takeIf { prompted }, Action.Snooze(DAY)))
            scope.runCurrent()
            if (prompted) {
                display.screenChanged()
                assertNull("the prompt is open", hooks.outcome)
                prompt.complete(Unit)
                scope.runCurrent()
            }
            assertEquals("prompted $prompted", DAY, hooks.outcome!!.snoozedForMs)
            assertEquals("b", display.resume().stepId)
        }
    }

    private val DAY = 24 * 60 * 60_000L

    private fun leaving(actions: String): MessageDisplay {
        val display = display(
            """[ { "id": "a", "root": { "type": "column", "children": [
                { "type": "textField", "questionId": "why", "label": "Why?" },
                { "type": "button", "id": "next", "text": "Next", "actions": [ $actions ] } ] } },
              { "id": "b", "target": { "elementId": "two" }, "pageRules": { "include": [ { "platform": "android", "value": "Cart" } ] },
                "root": { "type": "text", "text": "Here" } } ]""",
            """{ "mode": "tooltip", "elementId": "one" }"""
        )
        display.inView(true)
        scope.advanceTimeBy(2_000)
        hooks.element = kotlinx.coroutines.CompletableDeferred()
        display.enter("why", "Too slow")
        display.activate("next", (display.step.root as Component.Container).children.filterIsInstance<Component.Button>().single().actions)
        scope.runCurrent()
        return display
    }

    @Test
    fun theFirstStepIsViewedOnlyOnceTheMessageIsDisplayed() {
        val display = display(tour, """{ "mode": "tooltip", "elementId": "one" }""")
        scope.advanceTimeBy(5_000)
        assertEquals("nobody saw it", emptyList<String>(), hooks.types)
        display.inView(true)
        scope.advanceTimeBy(1_500)
        assertEquals(listOf("displayed", "stepViewed"), hooks.types)
        display.activate("next", (display.step.root as Component.Container).children.filterIsInstance<Component.Button>().single().actions)
        scope.runCurrent()
        assertEquals("b", hooks.reports.last { it.get("type").asString == "stepViewed" }.get("stepId").asString)
        assertEquals(2, hooks.types.count { it == "stepViewed" })
    }

    @Test
    fun aMessageShownAgainThisVisitCountsNeitherItsDisplayNorItsFirstStepAgain() {
        hooks.displayedBefore = true
        val display = display(tour, """{ "mode": "tooltip", "elementId": "one" }""")
        display.inView(true)
        scope.advanceTimeBy(2_000)
        assertEquals(emptyList<String>(), hooks.types)
        display.activate("next", (display.step.root as Component.Container).children.filterIsInstance<Component.Button>().single().actions)
        scope.runCurrent()
        assertEquals("b", hooks.report("stepViewed").get("stepId").asString)
    }

    @Test
    fun aTourClosedWhileItWaitsReportsItsAnswersOnce() {
        val display = leaving("""{ "type": "goToStep", "stepId": "b" }""")
        display.back()
        assertTrue(display.isGone)
        assertEquals("${hooks.types}", 1, hooks.types.count { it == "answered" })
    }

    @Test
    fun aTourSnoozedOnTheWayToAStepWithItsOwnScreensComesBackOnIt() {
        val display = leaving("""{ "type": "goToStep", "stepId": "b" }, { "type": "snooze", "for": { "value": 1, "unit": "days" } }""")
        assertTrue(hooks.outcome!!.keepForVisit)
        assertEquals("b", display.resume().stepId)
        assertEquals("${hooks.types}", 1, hooks.types.count { it == "answered" })
    }

    @Test
    fun aTourStaysUpUntilItsNextStepsElementIsThere() {
        val element = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val display = waitingTour(element)
        element.complete(true)
        scope.runCurrent()
        assertEquals("b", display.stepId)
        assertNull("never left the screen", hooks.outcome)
        assertEquals("${hooks.types}", 2, hooks.types.count { it == "stepViewed" })
    }

    @Test
    fun aTourEndsWhenItsNextStepsElementNeverComes() {
        val element = kotlinx.coroutines.CompletableDeferred<Boolean>()
        waitingTour(element)
        element.complete(false)
        scope.runCurrent()
        val failed = hooks.report("failed")
        assertEquals("elementMissing", failed.get("reason").asString)
        assertEquals("b", failed.get("stepId").asString)
        assertEquals(false, hooks.outcome!!.closed)
        assertEquals("${hooks.types}", 1, hooks.types.count { it == "stepViewed" })
    }

    @Test
    fun aSubmitThatOpensAnotherMessageNeverShowsTheNextStep() {
        val display = display(
            """
            [ { "id": "a", "root": { "type": "column", "children": [
                { "type": "button", "id": "send", "text": "Send", "actions": [ { "type": "submit" }, { "type": "showMessage", "templateId": "01a29dbe-ae2b-7cc6-a3ea-dd282f275df8" } ] } ] } },
              { "id": "b", "root": { "type": "column", "children": [
                { "type": "textField", "questionId": "why", "label": "Why?" } ] } } ]
            """
        )
        display.inView(true)
        scope.advanceTimeBy(400)
        val send = (display.step.root as Component.Container).children.filterIsInstance<Component.Button>().single()
        display.activate("send", send.actions)
        assertEquals("a", display.stepId)
        assertEquals("${hooks.types}", 1, hooks.types.count { it == "stepViewed" })
        assertEquals("completed", hooks.report("dismissed").get("reason").asString)
        assertEquals("send", hooks.outcome!!.followOn)
    }

    /** Taps the one button of a one-question step whose list is [actions], on a message with [more] steps. */
    private fun tapped(actions: String, more: String = ""): MessageDisplay {
        val display = display(
            """[ { "id": "s", "root": { "type": "column", "children": [
                { "type": "textField", "questionId": "why", "label": "Why?" },
                { "type": "button", "id": "send", "text": "Send", "actions": [ $actions ] } ] } } $more ]"""
        )
        display.inView(true)
        scope.advanceTimeBy(400)
        val send = (display.step.root as Component.Container).children.filterIsInstance<Component.Button>().single()
        display.activate("send", send.actions)
        scope.runCurrent()
        return display
    }

    @Test
    fun anActionThatFailsAfterASubmitIsSkippedAndTheMessageStillEnds() {
        hooks.handlesActions = false
        val perform = """{ "type": "performAction", "action": "open_orders" }"""
        assertTrue(tapped("""{ "type": "submit" }, $perform, { "type": "openUrl", "url": "https://example.com" }, { "type": "dismiss" }""").isGone)
        assertEquals(listOf("completed", "dismissed"), hooks.types.takeLast(2))
        assertEquals(listOf("https://example.com"), hooks.links)
        val thanks = """, { "id": "thanks", "root": { "type": "text", "text": "Thanks" } }"""
        assertEquals("thanks", tapped("""{ "type": "submit" }, $perform, { "type": "goToStep", "stepId": "thanks" }""", thanks).stepId)
        // Without one before it, it stops the list.
        assertFalse(tapped("""$perform, { "type": "dismiss" }""").isGone)
    }

    @Test
    fun aResponseCompletesBeforeThePushPromptOpens() {
        for (end in listOf("""{ "type": "dismiss" }""", """{ "type": "showMessage", "templateId": "01a29dbe-ae2b-7cc6-a3ea-dd282f275df8" }""")) {
            hooks.reports.clear()
            val prompt = kotlinx.coroutines.CompletableDeferred<Unit>()
            hooks.prompt = prompt
            val display = tapped("""{ "type": "submit" }, { "type": "requestPushPermission" }, $end""")
            assertFalse(display.isGone)
            assertEquals("completed", hooks.types.last())
            prompt.complete(Unit)
            scope.runCurrent()
            assertTrue(display.isGone)
            assertEquals(listOf("completed", "dismissed"), hooks.types.takeLast(2))
        }
    }

    @Test
    fun aResponseCompletesBeforeAPushPromptThatComesAfterTheNextMessage() {
        val prompt = kotlinx.coroutines.CompletableDeferred<Unit>()
        hooks.prompt = prompt
        val display = tapped("""{ "type": "submit" }, { "type": "showMessage", "templateId": "01a29dbe-ae2b-7cc6-a3ea-dd282f275df8" }, { "type": "requestPushPermission" }""")
        assertFalse(display.isGone)
        assertEquals("completed", hooks.types.last())
        prompt.complete(Unit)
        scope.runCurrent()
        assertTrue(display.isGone)
    }

    @Test
    fun aMissingAnswerKeepsASubmitFromClosingTheMessage() {
        val display = display(
            """
            [ { "id": "s", "root": { "type": "column", "children": [
              { "type": "textField", "questionId": "why", "label": "Why?", "required": true },
              { "type": "button", "id": "send", "text": "Send", "actions": [ { "type": "submit" }, { "type": "dismiss" } ] } ] } } ]
            """
        )
        display.inView(true)
        scope.advanceTimeBy(400)
        val send = (display.step.root as Component.Container).children.filterIsInstance<Component.Button>().single()
        display.activate("send", send.actions)
        assertEquals("${hooks.types}", 1, hooks.types.count { it == "clicked" })
        assertTrue("${hooks.types}", hooks.types.none { it == "completed" || it == "dismissed" })
        assertNull(hooks.outcome)

        display.enter("why", "Too slow")
        display.activate("send", send.actions)
        assertEquals("completed", hooks.report("dismissed").get("reason").asString)
        assertEquals(listOf("completed", "dismissed"), hooks.types.filter { it == "completed" || it == "dismissed" })
        assertTrue(hooks.outcome!!.closed)
    }

    @Test
    fun aCountdownOverBeforeTheMessageShowsClosesItOnceItDoes() {
        val display = display(
            """
            [ { "id": "s", "root": { "type": "column", "children": [
              { "type": "html", "id": "promo", "title": "Promo", "html": "<p>Sale</p>" } ] } } ]
            """,
            html = true
        )
        // Reached zero while its HTML loads: nobody has seen it yet.
        display.countdownEnded()
        display.inView(true)
        assertTrue(hooks.types.none { it == "dismissed" })
        display.htmlLoaded("promo")
        assertEquals(1, hooks.types.count { it == "dismissed" })
    }

    @Test
    fun onlyTheOpenTabsHtmlIsWaitedFor() {
        // Only the open tab is drawn: HTML in another can't load until it's chosen.
        val display = display(
            """
            [ { "id": "s", "root": { "type": "column", "children": [
              { "type": "tabs", "tabs": [
                { "label": "Today", "children": [ { "type": "html", "id": "today", "title": "Today", "html": "<p>Today</p>" } ] },
                { "label": "Later", "children": [ { "type": "html", "id": "later", "title": "Later", "html": "<p>Later</p>" } ] } ] } ] } } ]
            """,
            html = true
        )
        assertEquals(listOf("today"), display.htmlLoading.toList())
    }

    @Test
    fun onlyTheShowingPanelsQuestionsAreAsked() {
        val display = display(plans)
        // The first panel shows at the start: only its question is in the way.
        display.activate("go", display.go().actions)
        assertEquals(setOf("plan_monthly"), display.problems.keys)
        display.showTab(display.tabs(), 1)
        assertTrue(display.problems.isEmpty())
        display.enter("plan_yearly", listOf("pro"))
        display.enter("plan_monthly", listOf("plus"))
        assertEquals(mapOf<String, Any>("plan_yearly" to "pro"), display.answers())
    }

    /** The shared `plan-picker.json`: one question across two tabs, then a thank-you that closes after 4 seconds. */
    private val planPicker = JsonParser.parseString(javaClass.classLoader!!.getResource("in-app/in-app-format/plan-picker.json")!!.readText())
        .asJsonObject.get("steps").toString()

    private fun MessageDisplay.press(id: String) =
        activate(id, (step.root as Component.Container).children.filterIsInstance<Component.Button>().single { it.id == id }.actions)

    private fun MessageDisplay.plan(tab: Int) = tabs().tabs[tab].children.filterIsInstance<Component.ChoicePicker>().single()

    @Test
    fun aLinkCarriesTheAnswerOfTheTabShowing() {
        val display = display(planPicker)
        display.choose(display.plan(0).key, listOf("pro_monthly"), submit = false)
        display.showTab(display.tabs(), 1)
        // Its own choice, and none yet.
        assertEquals(null, display.entry(display.plan(1).key))
        display.press("checkout")
        assertTrue(hooks.links.isEmpty())
        assertEquals(setOf(display.plan(1).key), display.problems.keys)
        // Not the other tab's problem.
        display.showTab(display.tabs(), 0)
        assertTrue(display.problems.isEmpty())
        assertEquals(listOf("pro_monthly"), display.entry(display.plan(0).key))

        display.showTab(display.tabs(), 1)
        display.choose(display.plan(1).key, listOf("plus_yearly"), submit = false)
        display.press("checkout")
        assertEquals(listOf("https://acme.test/checkout?source=in_app&plan=plus_yearly#plans"), hooks.links)
        assertEquals("""{"plan":"plus_yearly"}""", hooks.report("completed").get("answers").toString())
    }

    @Test
    fun anAppActionIsGivenTheAnswer() {
        val display = display(planPicker)
        display.choose(display.plan(0).key, listOf("pro_monthly"), submit = false)
        display.press("native_checkout")
        assertEquals("pro_monthly", hooks.actions.single().value)
    }

    @Test
    fun withoutAnAnswerAnAppActionKeepsItsOwnValueAndNothingTypedIsPassedOn() {
        val display = display("""[ { "id": "main", "root": { "type": "column", "children": [
            { "type": "choicePicker", "questionId": "size", "label": "Size", "options": [ { "value": 1, "label": "S" }, { "value": 2, "label": "M" } ] },
            { "type": "textField", "questionId": "email", "label": "Email", "inputType": "email" } ] } } ]""")
        display.enter("email", "ada@example.com")
        display.activate("a", listOf(Action.PerformAction("buy", "any", "size")))
        // As a custom HTML document could ask.
        display.activate("b", listOf(Action.PerformAction("buy", null, "email"), Action.OpenUrl("https://acme.test", listOf("email" to "email"))))
        display.enter("size", listOf(2L))
        display.activate("c", listOf(Action.PerformAction("buy", "any", "size")))
        assertEquals(listOf("any", null, "2"), hooks.actions.map { it.value })
        assertEquals(listOf("https://acme.test"), hooks.links)
    }

    @Test
    fun aThankYouClosesByItselfAsCompleted() {
        val display = display(planPicker)
        display.inView(true)
        display.choose(display.plan(0).key, listOf("pro_monthly"), submit = false)
        scope.advanceTimeBy(10_000)
        // The question's step stays.
        assertFalse(display.isGone)
        display.press("native_checkout")
        scope.advanceTimeBy(3_000)
        display.touched(true)
        scope.advanceTimeBy(10_000)
        assertFalse(display.isGone)
        display.touched(false)
        scope.advanceTimeBy(1_001)
        assertTrue(display.isGone)
        assertEquals("completed", hooks.report("dismissed").get("reason").asString)
    }

    /** A banner that left the screen and came back, as InAppScreens draws it again. */
    private fun MessageDisplay.backOnScreen(): MessageDisplay {
        leave()
        scope.advanceTimeBy(60_000)
        return MessageDisplay(delivery, hooks, scope, resume = resumeWithAutoDismissLeft(), now = { scope.testScheduler.currentTime }).also {
            it.opened()
            it.inView(true)
        }
    }

    @Test
    fun partWayThroughAutoDismissGoesOnFromWhereItStopped() {
        val steps = """[ { "id": "one", "root": { "type": "text", "text": "One" } },
            { "id": "two", "root": { "type": "text", "text": "Two" } },
            { "id": "three", "autoDismiss": { "value": 5, "unit": "seconds" }, "root": { "type": "text", "text": "Three" } } ]"""
        val display = display(steps, """{ "mode": "banner", "position": "top", "autoDismiss": { "value": 10, "unit": "seconds" } }""")
        display.inView(true)
        scope.advanceTimeBy(4_000)
        display.activate("next", listOf(Action.GoToStep("two", emptyList())))
        scope.advanceTimeBy(2_000)
        // 4 of the display's 10 seconds left.
        val second = display.backOnScreen()
        scope.advanceTimeBy(3_000)
        assertFalse(second.isGone)
        second.activate("next", listOf(Action.GoToStep("three", emptyList())))
        scope.advanceTimeBy(3_000)
        // 2 of the step's own 5 left.
        val third = second.backOnScreen()
        scope.advanceTimeBy(1_900)
        assertFalse(third.isGone)
        scope.advanceTimeBy(200)
        assertTrue(third.isGone)
    }

    @Test
    fun withNothingEnteredOnItsFirstStepAutoDismissStartsAgain() {
        val display = display("""[ { "id": "one", "root": { "type": "text", "text": "One" } } ]""",
            """{ "mode": "banner", "position": "top", "autoDismiss": { "value": 10, "unit": "seconds" } }""")
        display.inView(true)
        scope.advanceTimeBy(8_000)
        val again = display.backOnScreen()
        scope.advanceTimeBy(9_900)
        assertFalse(again.isGone)
        scope.advanceTimeBy(200)
        assertTrue(again.isGone)
    }

    @Test
    fun aRevisionKeepsOnlyTheAnswersItStillAsksFor() {
        fun steps(vararg components: String) = """[ { "id": "one", "root": { "type": "column", "children": [ ${components.joinToString()} ] } } ]"""
        fun picker(id: String, vararg values: String) = """{ "type": "choicePicker", "questionId": "$id", "label": "$id", "options": [
            ${values.joinToString { """{ "value": "$it", "label": "$it" }""" }} ] }"""
        fun field(id: String) = """{ "type": "textField", "questionId": "$id", "label": "$id" }"""
        val before = display(steps(picker("plan", "free", "pro"), picker("size", "small", "large"), field("name"), field("team")))
        before.enter("plan", listOf("pro"))
        before.enter("size", listOf("large"))
        before.enter("name", "Ada")
        before.enter("team", "Blue")
        val revised = display(steps(picker("plan", "free", "pro", "max"), picker("size", "small", "medium"), field("name")))
        val resume = before.resume().forRevision(revised.message)
        assertEquals(mapOf("plan" to listOf("pro"), "name" to "Ada"), resume.entries)
        assertEquals(before.displayId, resume.displayId)
    }

    @Test
    fun aRevisionThatMovesItsTabsKeepsTheChoice() {
        fun tab(label: String, value: String) = """{ "label": "$label", "children": [ { "type": "choicePicker", "questionId": "plan", "label": "Plan",
            "options": [ { "value": "$value", "label": "$value" }, { "value": "$value-plus", "label": "$value plus" } ] } ] }"""
        fun steps(vararg tabs: String) = """[ { "id": "one", "root": { "type": "tabs", "tabs": [ ${tabs.joinToString()} ] } } ]"""
        val before = display(steps(tab("Monthly", "monthly"), tab("Yearly", "yearly")))
        before.showTab(before.step.root as Component.Tabs, 1)
        before.enter("plan\u00001", listOf("yearly"))
        val revised = display(steps(tab("Yearly", "yearly"), tab("Monthly", "monthly")))
        val resume = before.resume().forRevision(revised.message)
        assertEquals(mapOf("plan" to listOf("yearly")), resume.entries)
        assertEquals(mapOf(0 to 0), resume.tabs)
    }

    @Test
    fun aRevisionWithoutThePhonesCountryDropsTheNumber() {
        fun phone(vararg countries: Pair<String, String>) = """[ { "id": "one", "root": { "type": "textField", "questionId": "phone", "label": "Phone", "inputType": "phone", "countryPicker": true,
            "countries": [ ${countries.joinToString { """["${it.first}", "${it.second}"]""" }} ] } } ]"""
        val before = display(phone("NG" to "234", "US" to "1"))
        before.enter("phone\u0000typed", "8012345678")
        before.enter("phone\u0000country", "NG")
        before.enter("phone", "+2348012345678")
        assertEquals(3, before.resume().forRevision(before.message).entries.size)
        assertEquals(emptyMap<String, Any>(), before.resume().forRevision(display(phone("US" to "1", "GB" to "44")).message).entries)
    }

    @Test
    fun goingBackCancelsAStepsOwnAutoDismiss() {
        val steps = """[ { "id": "one", "root": { "type": "text", "text": "One" } },
            { "id": "two", "autoDismiss": { "value": 3, "unit": "seconds" }, "root": { "type": "text", "text": "Two" } } ]"""
        val display = display(steps, """{ "mode": "banner", "position": "top", "autoDismiss": { "value": 10, "unit": "seconds" } }""")
        display.inView(true)
        scope.advanceTimeBy(8_000)
        display.activate("next", listOf(Action.GoToStep("two", emptyList())))
        // In place of the display's 2 seconds left.
        scope.advanceTimeBy(2_500)
        assertFalse(display.isGone)
        display.back()
        scope.advanceTimeBy(1_500)
        assertFalse(display.isGone)
        scope.advanceTimeBy(501)
        assertEquals("autoDismiss", hooks.report("dismissed").get("reason").asString)
    }

    @Test
    fun aSavedVisitKeepsEachTabsChoiceAndANumbersType() {
        val display = display(planPicker)
        display.enter(display.plan(0).key, listOf("pro_monthly"))
        display.enter(display.plan(1).key, listOf("plus_yearly"))
        display.enter("rating", listOf(5L))
        display.showTab(display.tabs(), 1)
        val saved = MessageDisplay.Resume.of(JsonParser.parseString(display.resume().toJson().toString()).asJsonObject)!!
        val later = MessageDisplay(display.delivery, hooks, scope, saved) { scope.testScheduler.currentTime }
        assertEquals(mapOf<String, Any>("plan" to "plus_yearly"), later.answers())
        assertEquals(listOf("pro_monthly"), later.entry(later.plan(0).key))
        assertEquals(listOf(5L), later.entry("rating"))
    }

    @Test
    fun aTourKeepsItsNextStepAndTakesNoMoreAnswersWhileItWaitsForTheElement() {
        val display = waitingTour(kotlinx.coroutines.CompletableDeferred())
        assertEquals("saved, in case the app ends there", 1, hooks.stepsReached)
        assertEquals("b", display.resume().stepId)
        display.enter("late", true)
        assertNull("its answers were sent already", display.entry("late"))
    }

    @Test
    fun aMessageStaysOpenWhileThePushPromptIs() {
        val display = display(
            """
            [ { "id": "a", "root": { "type": "column", "children": [
                { "type": "button", "id": "ask", "text": "Turn on", "actions": [ { "type": "requestPushPermission" }, { "type": "goToStep", "stepId": "b" } ] } ] } },
              { "id": "b", "root": { "type": "text", "text": "Thanks" } } ]
            """,
            """{ "mode": "banner", "position": "top", "autoDismiss": { "value": 5, "unit": "seconds" } }"""
        )
        display.inView(true)
        val prompt = kotlinx.coroutines.CompletableDeferred<Unit>()
        hooks.prompt = prompt
        display.activate("ask", (display.step.root as Component.Container).children.filterIsInstance<Component.Button>().single().actions)
        scope.advanceTimeBy(60_000)
        assertFalse(display.isGone)
        prompt.complete(Unit)
        scope.runCurrent()
        assertEquals("b", display.stepId)
        scope.advanceTimeBy(6_000)
        assertTrue("counts down again", display.isGone)
    }
}
