package com.kirora.androidsdk.inapp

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

/** The display's rules, without drawing: actions (format 9), questions (10), reports (15.2), closing (14.6). */
@OptIn(ExperimentalCoroutinesApi::class)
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
        override suspend fun requestPush(marketingConsent: Boolean) = Unit
        override fun runAction(action: KiroraInAppAction): Boolean {
            actions.add(action)
            return handlesActions
        }
        override fun fits(stepId: String) = true
        override fun elementPresent(stepId: String) = true
        override val displayedBefore = false
        override fun noteDisplayed() = Unit
        override fun kiroraNow() = now()
        override fun announce(text: String) = Unit
        override fun gone(outcome: InAppPresenter.Shown) {
            this.outcome = outcome
        }
    }

    private val scope = TestScope()
    private val hooks = Hooks { scope.testScheduler.currentTime }

    private fun display(steps: String, display: String = """{ "mode": "modal" }""", html: Boolean = false): MessageDisplay {
        val json = deliveryJson {
            add("display", JsonParser.parseString(display))
            add("steps", JsonParser.parseString(steps))
        }
        val delivery = (DeliveryCheck.check(json.toString(), Allowed(html = html, push = true)) as Checked.Ok).delivery
        return MessageDisplay(delivery, hooks, scope) { scope.testScheduler.currentTime }.also { it.opened() }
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
        assertEquals(listOf("stepViewed", "displayed", "clicked"), hooks.types)
        assertEquals("secure", hooks.report("clicked").get("componentId").asString)
        assertTrue(hooks.outcome!!.closed)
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
        assertEquals(listOf("stepViewed", "displayed", "dismissed"), hooks.types)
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
}
