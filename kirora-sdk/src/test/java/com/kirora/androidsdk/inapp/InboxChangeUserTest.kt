package com.kirora.androidsdk.inapp

import com.kirora.androidsdk.KiroraTestBase
import com.kirora.androidsdk.identity.Identity
import com.kirora.androidsdk.identity.SignedInUser
import com.kirora.androidsdk.jwt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Whose inbox a change is made in (sdk-interface.md, "The order of inbox changes"). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class InboxChangeUserTest : KiroraTestBase() {
    /** What `fetchUserToken` answers, once completed. */
    private val fetched = CompletableDeferred<String?>()
    private val identity = Identity({ fetched.await() })

    private suspend fun signIn(token: String?) = identity.signIn(token) { _, user -> identity.nowApplied(user) }

    private fun CoroutineScope.call() = identity.appliedUserForThisCall().let { user -> async { user() } }
    private fun CoroutineScope.signingIn() = launch(start = CoroutineStart.UNDISPATCHED) { runCatching { signIn(null) } }

    private val SignedInUser?.name get() = this?.subject

    @Test
    fun aCallWaitsForTheSignInUnderWay() = runBlocking {
        signIn(jwt("user-a"))
        assertEquals("user-a", identity.appliedUserForThisCall()().name)
        signingIn()
        val call = call()
        fetched.complete(jwt("user-b"))
        assertEquals("user-b", call.await().name)
    }

    @Test
    fun aCallNeverGoesToALaterUser() = runBlocking {
        signingIn()
        val beforeSignOut = call()
        identity.end()
        signIn(jwt("user-c"))
        assertNull(beforeSignOut.await())
    }

    @Test
    fun aSignInThatFailsLeavesTheUserBeforeIt() = runBlocking {
        signIn(jwt("user-a"))
        signingIn()
        val call = call()
        fetched.complete(null)
        assertEquals("user-a", call.await().name)
    }

    @Test
    fun withNobodyThereIsNoOne() = runBlocking {
        assertNull(identity.appliedUserForThisCall()())
    }
}
