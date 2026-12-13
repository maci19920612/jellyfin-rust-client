package dev.jellyfinrust.client.data

/**
 * Turns what a person types as a server address into a base URL: adds `http://` when there is no
 * scheme, and drops a trailing `/`, a `/web` page path, a query and a fragment.
 */
fun normalizeServerUrl(input: String): String {
    var url = input.trim()
    require(url.isNotEmpty()) { "Enter a server address" }
    if ("://" !in url) url = "http://$url"
    url = url.substringBefore('#').substringBefore('?')
    val schemeEnd = url.indexOf("://") + 3
    val pathStart = url.indexOf('/', schemeEnd).takeIf { it >= 0 } ?: url.length
    var path = url.substring(pathStart)
    val web = Regex("(?i)/web(/.*)?$").find(path)
    if (web != null) path = path.substring(0, web.range.first)
    return url.substring(0, pathStart) + path.trimEnd('/')
}

/**
 * True when signing in to [input] would send the password unencrypted over the internet: plain
 * `http://` to a host outside the private, loopback, link-local and VPN (100.64/10) ranges.
 */
fun sendsPasswordInClear(input: String): Boolean {
    val url = try {
        normalizeServerUrl(input)
    } catch (_: IllegalArgumentException) {
        return false
    }
    if (!url.startsWith("http://", ignoreCase = true)) return false
    val authority = url.substringAfter("://").substringBefore('/')
    val host = if (authority.startsWith("[")) {
        authority.substringAfter('[').substringBefore(']').lowercase()
    } else {
        authority.substringBeforeLast(':').takeIf { ':' in authority } ?: authority
    }.lowercase()
    if (host.isEmpty() || host == "localhost" || host.endsWith(".local") || '.' !in host && ':' !in host) return false
    if (':' in host) return !(host == "::1" || host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80"))
    val octets = host.split('.').map { it.toIntOrNull() }
    if (octets.size != 4 || octets.any { it == null || it !in 0..255 }) return true // a domain name
    val (a, b) = octets[0]!! to octets[1]!!
    val private = a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) ||
        (a == 169 && b == 254) || (a == 100 && b in 64..127)
    return !private
}
