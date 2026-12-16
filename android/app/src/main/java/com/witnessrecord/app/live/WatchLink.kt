package com.witnessrecord.app.live

import android.net.Uri
import com.witnessrecord.app.BuildConfig
import java.net.URI
import java.net.URLDecoder

/**
 * A Witness Realtime watch link, opened inside the app. Mirrors the iOS
 * `WatchLink`.
 *
 * It arrives as an App Link (https://relay.witnesscamera.com/live/<id>#k=...
 * tapped in Mail or Messages) or from the watch page's "Open" button
 * (witnessrecord://live?u=<the full link, url-encoded>).
 *
 * The #fragment is the decryption key. It is never logged, stored or sent
 * anywhere by this class: callers hand the link straight to the web view.
 */
object WatchLink {

    private val relayHosts = setOf(
        "relay.witnesscamera.com",
        "staging.relay.example",
    )

    /** `wrangler dev` on the developer's machine; debug builds only. */
    private val debugHosts = setOf("localhost", "127.0.0.1")

    private val path = Regex("^/live/[^/]+/?$")

    /**
     * Returns the validated https watch link, or null when [raw] is not one.
     * Only watch links on a Witness relay that carry both the key (k=) and the
     * relay-signature part (r=) of the fragment are accepted.
     */
    fun parse(
        raw: String?,
        configuredHost: String? = null,
        allowDebugHosts: Boolean = false,
    ): String? {
        if (raw.isNullOrBlank() || raw.length > 4096) return null
        var candidate = runCatching { URI(raw) }.getOrNull() ?: return null

        if (candidate.scheme == "witnessrecord" && candidate.host == "live") {
            val inner = queryValue(candidate.rawQuery, "u") ?: return null
            candidate = runCatching { URI(inner) }.getOrNull() ?: return null
        }

        val host = candidate.host?.lowercase() ?: return null
        val allowed = relayHosts +
            setOfNotNull(configuredHost?.lowercase()) +
            (if (allowDebugHosts) debugHosts else emptySet())
        if (host !in allowed) return null

        val secure = candidate.scheme == "https"
        val debugPlain = allowDebugHosts && host in debugHosts && candidate.scheme == "http"
        if (!secure && !debugPlain) return null

        if (!path.matches(candidate.rawPath ?: "")) return null
        val fragment = candidate.rawFragment ?: return null
        if (!fragment.contains("k=") || !fragment.contains("r=")) return null
        return candidate.toString()
    }

    /** App entry point: validates an incoming intent URI against this build. */
    fun fromUri(uri: Uri?): String? {
        if (uri == null) return null
        val configured = RealtimeSettings.relayBaseUrl?.let { runCatching { URI(it).host }.getOrNull() }
        return parse(uri.toString(), configured, BuildConfig.DEBUG)
    }

    /** Whether [host] is a Witness relay this build talks to (contact links use the same hosts). */
    fun isRelayHost(host: String, configuredHost: String? = null, allowDebugHosts: Boolean = false): Boolean =
        host.lowercase() in relayHosts + setOfNotNull(configuredHost?.lowercase()) +
            (if (allowDebugHosts) debugHosts else emptySet())

    private fun queryValue(rawQuery: String?, name: String): String? {
        if (rawQuery == null) return null
        for (pair in rawQuery.split('&')) {
            val i = pair.indexOf('=')
            if (i > 0 && pair.substring(0, i) == name) {
                return runCatching { URLDecoder.decode(pair.substring(i + 1), "UTF-8") }.getOrNull()
            }
        }
        return null
    }
}
