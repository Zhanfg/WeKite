package com.github.wekite.features.items.chat.aichat

import java.net.URI

/** Resolve the endpoint without exposing credentials or accepting ambiguous query/fragment paths. */
internal object AiEndpoint {
    private val version = Regex("/v[0-9]+$")
    fun resolve(raw: String, defaultPath: String): String {
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return ""
        val host = uri.host ?: return ""
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return ""
        val scheme = uri.scheme?.lowercase() ?: return ""
        if (scheme != "https" && !(scheme == "http" && host.lowercase() in setOf("localhost", "127.0.0.1", "[::1]"))) return ""
        if (uri.port != -1 && uri.port !in 1..65535) return ""
        val base = uri.toASCIIString().trimEnd('/')
        val path = uri.rawPath.orEmpty().trimEnd('/')
        val suffix = defaultPath.removePrefix("/v1")
        return when {
            path.endsWith(suffix) -> base
            version.containsMatchIn(path) -> base + suffix
            else -> base + defaultPath
        }
    }
}
