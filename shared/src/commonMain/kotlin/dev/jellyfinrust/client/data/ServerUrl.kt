package dev.jellyfinrust.client.data

/**
 * Turns what a person types as a server address into a base URL: adds `http://` when there is no
 * scheme, and drops a trailing `/`, a `/web` page path, a query and a fragment.
 */
fun normalizeServerUrl(input: String): String = normalize(input, rejectCredentials = true)

/** [rejectCredentials] false drops a `user:pass@` part instead, for judging the host alone. */
private fun normalize(input: String, rejectCredentials: Boolean): String {
    var url = input.trim().substringBefore('#').substringBefore('?')
    require(url.isNotEmpty()) { "Enter a server address" }
    if (!Regex("^[A-Za-z][A-Za-z0-9+.-]*://").containsMatchIn(url)) url = "http://$url"
    val schemeEnd = url.indexOf("://") + 3
    val pathStart = url.indexOf('/', schemeEnd).takeIf { it >= 0 } ?: url.length
    // Scheme and host are case-insensitive; lowercase them so later checks can compare plainly.
    val authority = url.substring(schemeEnd, pathStart)
    val hostStart = authority.lastIndexOf('@') + 1
    // Credentials in the address would be stored and copied into every image and stream URL; and
    // dropping them quietly would leave a proxy that needs them answering "not a server". Say so instead.
    require(hostStart == 0 || !rejectCredentials) { "Remove the user name and password from the address" }
    val host = authority.substring(hostStart)
    require(host.isNotEmpty() && !host.startsWith(':')) { "Enter a server address" }
    val origin = url.substring(0, schemeEnd).lowercase() + host.lowercase()
    var path = url.substring(pathStart).trimEnd('/')
    // Only the web UI's own page at the very end: /web or /web/<page>.html. A server that merely
    // lives under a folder named web keeps its path; sign-in falls back with [webUiFallback].
    val web = WEB_UI_PAGE.find(path)
    if (web != null) path = path.substring(0, web.range.first)
    return origin + path.trimEnd('/')
}

private val WEB_UI_PAGE = Regex("(?i)/web(/[^/]*\\.html?)?$")

/**
 * [base] cut at its last `/web` folder, for a pasted web UI address such as
 * `http://host/web/configurationpage`; null when it has no `/web` folder with something after it.
 * Sign-in tries this only when [base] itself turns out not to be a server.
 */
fun webUiFallback(base: String): String? {
    val schemeEnd = base.indexOf("://").takeIf { it >= 0 }?.plus(3) ?: return null
    val pathStart = base.indexOf('/', schemeEnd).takeIf { it >= 0 } ?: return null
    val path = base.substring(pathStart)
    val cut = Regex("(?i)/web/").findAll(path).lastOrNull() ?: return null
    return base.substring(0, pathStart) + path.substring(0, cut.range.first)
}

/**
 * True when signing in to [input] would send the password unencrypted over the internet: plain
 * `http://` to a host outside the private, loopback, link-local and VPN (100.64/10) ranges.
 */
fun sendsPasswordInClear(input: String): Boolean {
    val url = try {
        normalize(input, rejectCredentials = false) // sign-in refuses credentials, but the host still deserves a warning
    } catch (_: IllegalArgumentException) {
        return false
    }
    if (!url.startsWith("http://", ignoreCase = true)) return false
    val authority = url.substringAfter("://").substringBefore('/').substringAfterLast('@')
    val host = if (authority.startsWith("[")) {
        authority.substringAfter('[').substringBefore(']')
    } else {
        authority.substringBefore(':')
    }.lowercase()
    return !isLocalHost(host)
}

private fun isLocalHost(host: String): Boolean {
    if (host.isEmpty() || host == "localhost" || host.endsWith(".local")) return true
    if (':' in host) return isLocalIpv6(host)
    if ('.' !in host) {
        // A plain number is an IPv4 address in one piece (http://134744072 is 8.8.8.8).
        val number = when {
            host.startsWith("0x") -> host.drop(2).toLongOrNull(16)
            // A leading 0 makes it octal to some resolvers: can't tell which address, so warn.
            host.length > 1 && host.startsWith('0') && host.all { it.isDigit() } -> return false
            host.all { it.isDigit() } -> host.toLongOrNull()
            else -> return true // a single-label name only resolves on the local network
        }
        if (number == null || number !in 0..0xFFFFFFFFL) return false // can't tell: warn
        return isLocalIpv4((number shr 24).toInt() and 0xFF, (number shr 16).toInt() and 0xFF)
    }
    val parts = host.split('.')
    // "010" is octal (8) to some resolvers: a padded octet can't be trusted, so warn.
    if (parts.any { it.length > 1 && it.startsWith('0') && it.all(Char::isDigit) }) return false
    val octets = parts.map { it.toIntOrNull() }
    if (octets.size != 4 || octets.any { it == null || it !in 0..255 }) return false // a domain name
    return isLocalIpv4(octets[0]!!, octets[1]!!)
}

/** Private, loopback, link-local and VPN (100.64/10) ranges, by the first two octets. */
private fun isLocalIpv4(a: Int, b: Int): Boolean {
    return a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) ||
        (a == 169 && b == 254) || (a == 100 && b in 64..127)
}

private fun isLocalIpv6(host: String): Boolean {
    if (host == "::1") return true
    if (host.startsWith("::ffff:") && '.' in host) return isLocalHost(host.removePrefix("::ffff:"))
    val first = host.substringBefore(':').padStart(4, '0').toIntOrNull(16) ?: return false
    return first and 0xFE00 == 0xFC00 || // unique local, fc00::/7
        first and 0xFFC0 == 0xFE80 // link-local, fe80::/10
}

/** Whether two absolute URLs share scheme, host and port (default ports filled in). */
fun sameOrigin(a: String, b: String): Boolean {
    fun origin(url: String): Triple<String, String, Int>? = try {
        val u = io.ktor.http.Url(url)
        Triple(u.protocol.name.lowercase(), u.host.lowercase(), u.port)
    } catch (e: Exception) {
        null
    }
    val x = origin(a) ?: return false
    return x == origin(b)
}

/** Whether [url] points at [serverUrl] or below it: same origin, and its path inside the server's path. */
fun isUnderServer(url: String, serverUrl: String): Boolean {
    if (!sameOrigin(url, serverUrl)) return false
    return try {
        val base = io.ktor.http.Url(serverUrl).encodedPath.trimEnd('/')
        val path = io.ktor.http.Url(url).encodedPath
        // "/jellyfin/../other-app" starts with the base but leaves it once a proxy resolves the dots,
        // and a proxy may read an encoded slash or a backslash as a separator first.
        val segments = path.replace("%2e", ".", ignoreCase = true).replace("%2f", "/", ignoreCase = true)
            .replace("%5c", "/", ignoreCase = true).replace('\\', '/').split('/')
        // Some proxies drop ";params" from a segment, so "..;x" is ".." to them.
        if (segments.any { it.replace("%3b", ";", ignoreCase = true).substringBefore(';') == ".." }) return false
        path.startsWith("$base/")
    } catch (e: Exception) {
        false
    }
}
