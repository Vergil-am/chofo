package dev.dogetime.core

import kotlinx.coroutines.flow.StateFlow

/**
 * Anonymous crash and speed reports (Sentry), on unless turned off in Settings.
 *
 * Reports never say what is watched: links, quoted text and file paths are removed from every
 * message (see [withoutPrivateText]). Callers must not pass titles or searches either.
 */
expect object CrashReports {
    /** False where reports aren't set up: on iOS, and in builds without a Sentry DSN. */
    val isAvailable: Boolean

    val enabled: StateFlow<Boolean>

    fun setEnabled(enabled: Boolean)

    /**
     * Reports an [error] the app recovered from. [area] is the part of the app ("player") and
     * [kind] what it was working on (a plugin's name, "hls"); together they group the reports.
     * With [oncePerDay], this device sends the same area, kind and message once a day at most.
     */
    fun recordError(error: Throwable, area: String, kind: String? = null, oncePerDay: Boolean = false)

    /** Reports how long something that just ended took. Sent for a tenth of the app's sessions. */
    fun recordDuration(operation: String, name: String, millis: Long, succeeded: Boolean = true)

    /** Notes a step (a screen's name) that is sent along if an error follows. */
    fun step(name: String)
}

private val JSON_INPUT = Regex("""JSON input:.*""", RegexOption.DOT_MATCHES_ALL)
private val LINK = Regex("""\b[a-zA-Z][a-zA-Z0-9+.-]*:(//|\?)\S+""")
private val DOUBLE_QUOTED = Regex(""""[^"]*"|“[^”]*”""")
private val SINGLE_QUOTED = Regex("""(?<!\w)'[^']*'(?!\w)""")
private val PATH = Regex("""(?<![\w/])(/[^\s/:]+){2,}/?|\b[A-Za-z]:\\\S+""")
private const val MAX_LENGTH = 300

/** This message without what could tell what someone watches, or who they are. */
internal fun String.withoutPrivateText(): String = this
    .replace(JSON_INPUT, "JSON input: [removed]")
    .replace(LINK, "[link]")
    .replace(DOUBLE_QUOTED, "[text]")
    .replace(SINGLE_QUOTED, "[text]")
    .replace(PATH, "[path]")
    .take(MAX_LENGTH)

/** What kind of stream [url] is, without saying which. */
internal fun streamKind(url: String): String = when {
    isMegaLink(url) || (url.startsWith("http://127.0.0.1") && "/$MEGA_PATH/" in url) -> "mega"
    url.startsWith("http://127.0.0.1") -> "torrent"
    !url.startsWith("http") -> "file"
    ".m3u8" in url -> "hls"
    ".mp4" in url -> "mp4"
    else -> "other"
}
