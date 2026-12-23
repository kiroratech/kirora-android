package com.kirora.androidsdk.inapp

import com.kirora.androidsdk.utils.KiroraLogger
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * A page rule's regular expression, matched without freezing the app: some patterns take minutes
 * on some names, and Android can't stop a match once started. So it runs on a thread of its own,
 * and one not finished in [WAIT_MS] is too slow to tell. Its answer is used once it's there. At
 * most [AT_ONCE] run together, so slow ones can't take over the device; any more can't tell either.
 */
internal class ScreenPattern(private val regex: Regex) {
    /** A match of a pattern against one screen's [name], for every rule with that pattern. */
    private class Match(val name: String, val answer: FutureTask<Boolean>)

    @Volatile private var latest: Match? = null

    /** Null when it's too slow to tell; [later] is then called, on any thread, once it's worth asking again. */
    fun matches(name: String, later: () -> Unit): Boolean? = matches(name) ?: run {
        val over = synchronized(running) {
            waiting.add(later)
            latest?.takeIf { it.name == name }?.answer?.isDone
        }
        // Finished just now, before it could be told to call.
        if (over == true && matches(name) != null) wake()
        null
    }

    @Synchronized
    private fun matches(name: String): Boolean? {
        val known = latest
        if (known?.name == name) return if (known.answer.isDone) answer(known) else null
        // Another rule's match of this pattern with another name: usually over in no time.
        val match = start(name).let { if (it == null || it.name == name) it else if (answer(it) == null) null else start(name) }
        if (match?.name != name) return null
        latest = match
        return answer(match)
    }

    /** The pattern's match under way, whatever its name, or a new one with [name]. Null while too many run. */
    private fun start(name: String): Match? = synchronized(running) {
        running[regex.pattern]?.let { return it }
        if (running.size >= AT_ONCE) return null
        val match = Match(name, object : FutureTask<Boolean>(Callable {
            try {
                regex.containsMatchIn(name)
            } finally {
                synchronized(running) { running.remove(regex.pattern) }
            }
        }) {
            override fun done() = wake()
        })
        running[regex.pattern] = match
        threads.execute(match.answer)
        match
    }

    /** What [match] answers; null when it's not there in time. */
    private fun answer(match: Match): Boolean? = try {
        match.answer.get(WAIT_MS, TimeUnit.MILLISECONDS)
    } catch (_: TimeoutException) {
        KiroraLogger.w("A message's screen rule took too long to check, so the message waits")
        null
    } catch (_: ExecutionException) {
        // Too deep for the thread's stack.
        null
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        null
    }

    private companion object {
        const val WAIT_MS = 50L
        const val AT_ONCE = 4

        /** The matches under way, by pattern; its own lock. */
        val running = HashMap<String, Match>()

        /** Who to tell when a match ends, having been told nothing yet; under [running]'s lock. */
        val waiting = HashSet<() -> Unit>()

        fun wake() {
            val told = synchronized(running) { waiting.toList().also { waiting.clear() } }
            told.forEach { it() }
        }

        /** Threads made when needed and gone after a minute unused. */
        val threads = Executors.newCachedThreadPool { work -> Thread(work, "kirora-screen-rule").apply { isDaemon = true } }
    }
}
