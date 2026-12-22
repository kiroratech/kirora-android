package com.kirora.androidsdk.inapp

import android.util.AtomicFile
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.kirora.androidsdk.utils.KiroraLogger
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * A JSON value kept in one file, written whole and atomically, so a write cut short by the
 * process ending leaves the previous value. In the app's no-backup files: what it holds is the
 * signed-in user's and must not be restored onto another device.
 */
internal class JsonFile(file: File) {
    private val atomic = AtomicFile(file)

    /** The value, or null when there is none or it can't be read. */
    fun read(): JsonElement? = try {
        load()
    } catch (e: IOException) {
        KiroraLogger.w("Couldn't read ${atomic.baseFile.name}", e)
        null
    }

    /**
     * The value, or null when there is none or it isn't JSON, which no later read would change.
     * Throws when the file is there but can't be read now: writing would lose what it holds.
     */
    @Synchronized
    @Throws(IOException::class)
    fun load(): JsonElement? = try {
        // Always asked: before Android 11, a write cut short leaves only a backup, which this restores.
        JsonParser.parseString(String(atomic.readFully(), Charsets.UTF_8)).takeUnless { it.isJsonNull }
    } catch (e: FileNotFoundException) {
        if (atomic.baseFile.exists()) throw e
        null
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        KiroraLogger.w("${atomic.baseFile.name} isn't valid, so it's ignored", e)
        null
    }

    /** Whether the file is there but can't be read now. */
    fun unreadable(): Boolean = try {
        load()
        false
    } catch (_: IOException) {
        true
    }

    /** Writes [value], or deletes the file for null. False when the write failed. */
    @Synchronized
    fun write(value: JsonElement?): Boolean {
        if (value == null) {
            atomic.delete()
            return true
        }
        val stream = try {
            atomic.baseFile.parentFile?.mkdirs()
            atomic.startWrite()
        } catch (e: Exception) {
            KiroraLogger.w("Couldn't write ${atomic.baseFile.name}", e)
            return false
        }
        return try {
            stream.write(value.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
            true
        } catch (e: Exception) {
            atomic.failWrite(stream)
            KiroraLogger.w("Couldn't write ${atomic.baseFile.name}", e)
            false
        }
    }
}
