package com.vidfetch.app.domain

import java.net.IDN
import java.net.URI
import java.util.Locale

fun normalizedHost(value: String): String? = runCatching {
    val uri = URI(if ("://" in value) value.trim() else "https://${value.trim()}")
    require(uri.scheme.lowercase(Locale.ROOT) in listOf("http", "https") && uri.userInfo == null)
    IDN.toASCII(uri.host ?: return null).lowercase(Locale.ROOT).trimEnd('.').removePrefix("www.")
        .takeIf { it.isNotBlank() }
}.getOrNull()

fun domainMatches(host: String, domain: String): Boolean = host == domain || host.endsWith(".$domain")

internal fun downloadSourceKey(value: String): String {
    val url = value.trim().substringBefore('#')
    val host = normalizedHost(url) ?: return url
    if (host != "youtu.be" && !domainMatches(host, "youtube.com") && !domainMatches(host, "youtube-nocookie.com")) return url
    val uri = URI(url)
    val path = uri.path.orEmpty().trim('/').split('/')
    val id = when {
        host == "youtu.be" -> path.firstOrNull()
        path.firstOrNull() == "watch" -> uri.rawQuery.orEmpty().split('&')
            .firstOrNull { it.startsWith("v=") }?.substringAfter('=')
        path.firstOrNull() in listOf("shorts", "embed", "live") -> path.getOrNull(1)
        else -> null
    }
    return if (id != null && id.matches(Regex("[A-Za-z0-9_-]{11}"))) "youtube:$id" else url
}

fun siteForUrl(value: String): String? {
    val host = normalizedHost(value) ?: return null
    return when {
        host == "youtu.be" || domainMatches(host, "youtube.com") || domainMatches(host, "youtube-nocookie.com") -> "youtube.com"
        listOf("reddit.com", "redditmedia.com", "redd.it").any { domainMatches(host, it) } -> "reddit.com"
        domainMatches(host, "pornhub.com") -> "pornhub.com"
        else -> host
    }
}
