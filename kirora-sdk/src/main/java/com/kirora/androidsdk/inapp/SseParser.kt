package com.kirora.androidsdk.inapp

import okio.BufferedSource

/** One server-sent event: its name (`message` if the server gave none) and its data. */
internal data class StreamEvent(val name: String, val data: String)

/**
 * Reads server-sent events line by line (the SSE format: `event:`, `data:`, comments and a
 * blank line ending each event). Lines end with `\n` or `\r\n`, as Kirora writes them.
 */
internal class SseParser(private val onEvent: (StreamEvent) -> Unit) {
    private var name = ""
    private val data = ArrayList<String>()

    fun line(raw: String) {
        val line = raw.removeSuffix("\r")
        // A blank line ends the event.
        if (line.isEmpty()) {
            if (data.isNotEmpty()) onEvent(StreamEvent(name.ifEmpty { "message" }, data.joinToString("\n")))
            name = ""
            data.clear()
            return
        }
        // A comment, such as the server's `: ping`.
        if (line.startsWith(":")) return
        val colon = line.indexOf(':')
        val field = if (colon == -1) line else line.substring(0, colon)
        var value = if (colon == -1) "" else line.substring(colon + 1)
        if (value.startsWith(" ")) value = value.substring(1)
        when (field) {
            "event" -> name = value
            "data" -> data.add(value)
        }
    }
}

/**
 * Reads [source] until it ends, handing each event to [onEvent]. [onActivity] hears every line,
 * comments (`: ping`) included, so a stream that has gone quiet can be told from one that is
 * only idle. Blocks: call it off the main thread. Throws when the connection fails or is closed.
 */
internal fun readEvents(source: BufferedSource, onActivity: () -> Unit, onEvent: (StreamEvent) -> Unit) {
    val parser = SseParser(onEvent)
    while (true) {
        val line = source.readUtf8Line() ?: return
        onActivity()
        parser.line(line)
    }
}
