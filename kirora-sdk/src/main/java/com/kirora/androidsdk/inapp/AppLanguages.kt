package com.kirora.androidsdk.inapp

import android.app.LocaleConfig
import android.content.Context
import android.content.res.XmlResourceParser
import android.icu.util.ULocale
import android.os.Build
import android.os.LocaleList
import androidx.annotation.RequiresApi
import com.kirora.androidsdk.utils.KiroraLogger
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.util.IllformedLocaleException
import java.util.Locale

/** The user's languages, the preferred first, as BCP 47 tags. */
internal fun userLanguages(): List<String> = LocaleList.getDefault().toLanguageTagList()

/**
 * The languages for the inbox's own words, the best first: [language], as the app set it, or without
 * one, the app's declared languages that suit the user. None means English.
 */
internal fun inboxLanguages(context: Context, language: String?): List<String> =
    if (language != null) listOf(language) else inboxLanguages(userLanguages(), declaredAppLanguages(context))

/** Those of [appLanguages] the user reads, or the app's only one. */
internal fun inboxLanguages(userLanguages: List<String>, appLanguages: List<String>): List<String> =
    matchingAppLanguages(userLanguages, appLanguages).ifEmpty { listOfNotNull(appLanguages.singleOrNull()) }

/** This BCP 47 tag, such as `fr` or `pt-BR`, in its current form; null when it isn't one, with a warning. */
internal fun String.validLanguageTagOrNull(): String? = currentLanguageTagOrNull()
    ?: null.also { KiroraLogger.w("language: \"$this\" isn't a language tag such as fr or pt-BR, so it's ignored") }

/** This tag as Kirora's words are named: `he` for `iw`, an older code Android still uses. Null when it isn't a tag. */
private fun String.currentLanguageTagOrNull(): String? = try {
    Locale.Builder().setLanguageTag(this).build().takeIf { it.language.isNotEmpty() }?.toLanguageTag()
} catch (_: IllformedLocaleException) {
    null
}

/** For each of [userLanguages] in turn, the same one of [appLanguages], or the first in the same language and script. */
private fun matchingAppLanguages(userLanguages: List<String>, appLanguages: List<String>): List<String> =
    userLanguages.mapNotNull { user ->
        appLanguages.firstOrNull { it.equals(user, ignoreCase = true) }
            ?: appLanguages.firstOrNull { languageAndScript(it) == languageAndScript(user) }
    }.distinct()

private fun languageAndScript(tag: String): Pair<String, String> =
    ULocale.addLikelySubtags(ULocale.forLanguageTag(tag)).let { it.language to it.script }

/**
 * The languages the app says it's in, with `android:localeConfig` in its manifest; none when it
 * doesn't say. (`AssetManager.getLocales()` can't tell: it lists Android's own and libraries' too.)
 */
internal fun declaredAppLanguages(context: Context): List<String> = try {
    val app = context.applicationContext ?: context
    val languages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) languagesInLocaleConfig(app) else ManifestLanguages.of(app)
    languages.orEmpty()
} catch (e: Exception) {
    KiroraLogger.d("Could not read the languages the app declares: ${e.message}")
    emptyList()
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun languagesInLocaleConfig(context: Context): List<String>? =
    LocaleConfig(context).supportedLocales?.toLanguageTagList()

/** The installed app's manifest doesn't change while it runs, so it's read once, even when that fails. */
private object ManifestLanguages {
    private var languages: Result<List<String>?>? = null

    @Synchronized
    fun of(app: Context): List<String>? = (languages ?: runCatching { languagesInManifest(app) }.also { languages = it }).getOrThrow()
}

/** As [LocaleConfig] reads them, which Android has only from version 13: the manifest names the file. */
internal fun languagesInManifest(context: Context): List<String>? {
    val file = localeConfigResource(context).takeIf { it != 0 } ?: return null
    return context.resources.getXml(file).use { xml ->
        xml.startTags().filter { it.name == "locale" }.mapNotNull { it.getAttributeValue(ANDROID_XML_NAMESPACE, "name")?.currentLanguageTagOrNull() }.toList()
    }
}

/** The app's `android:localeConfig`, or 0. */
private fun localeConfigResource(context: Context): Int {
    // Each installed package the app's resources come from has a manifest: Android's own is first, then the app's.
    for (cookie in 1..MAX_ASSET_COOKIE) {
        val manifest = try {
            context.assets.openXmlResourceParser(cookie, "AndroidManifest.xml")
        } catch (_: IOException) {
            continue
        }
        manifest.use { xml ->
            val tags = xml.startTags().iterator()
            val isAppsOwn = tags.next().getAttributeValue(null, "package") == context.packageName
            if (isAppsOwn) {
                while (tags.hasNext()) {
                    val tag = tags.next()
                    if (tag.name == "application") return tag.getAttributeResourceValue(ANDROID_XML_NAMESPACE, "localeConfig", 0)
                }
                return 0
            }
        }
    }
    return 0
}

/** The parser at each start tag in turn. */
private fun XmlResourceParser.startTags(): Sequence<XmlResourceParser> = sequence {
    while (next() != XmlPullParser.END_DOCUMENT) if (eventType == XmlPullParser.START_TAG) yield(this@startTags)
}

private fun LocaleList.toLanguageTagList(): List<String> = List(size()) { get(it).toLanguageTag() }

private const val ANDROID_XML_NAMESPACE = "http://schemas.android.com/apk/res/android"
private const val MAX_ASSET_COOKIE = 16
