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
    }.substringBefore('%').lowercase() // without the zone of a link-local address
    return !isLocalHost(host)
}

/**
 * True when [urlOrHost], by its text alone, is on what Android 17 counts as the local network
 * (developer.android.com/privacy-and-security/local-network-definition): RFC1918, `100.64/10` and
 * `169.254/16` IPv4, link-local IPv6, and `.local` names. Single-label names count too, as they only
 * resolve locally, and so do unique local IPv6 addresses (`fc00::/7`), which the definition covers
 * only where they are directly connected. Loopback, public addresses, other names and invalid
 * inputs don't count. What the text can't tell (where a name leads, a VPN) is for
 * [dev.jellyfinrust.client.platform.needsLocalNetworkPermission].
 */
fun isLocalNetworkHost(urlOrHost: String): Boolean {
    val host = hostOf(urlOrHost) ?: return false
    if (host == "localhost" || host.endsWith(".localhost")) return false
    if (host.endsWith(".local")) return true
    if (':' in host) return isLocalNetworkIpv6(host)
    if ('.' !in host) {
        val number = parseSingleLabelIpv4(host)
        if (number != null) {
            if (number !in 0..0xFFFFFFFFL) return false
            return isLocalNetworkIpv4((number shr 24).toInt() and 0xFF, (number shr 16).toInt() and 0xFF)
        }
        // Ambiguous leading-zero decimal/octal or malformed hex literal: don't guess.
        if (host.all { it.isDigit() } || host.startsWith("0x")) return false
        return SINGLE_LABEL_HOST.matches(host)
    }
    val parts = host.split('.')
    if (parts.all { it.isNotEmpty() && it.all(Char::isDigit) }) {
        val octets = parseDottedIpv4(parts) ?: return false
        return isLocalNetworkIpv4(octets[0], octets[1])
    }
    return false
}

private val SINGLE_LABEL_HOST = Regex("^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$")

/** The host of a URL or a bare host, in lower case and without brackets, port or zone; null when there is none. */
internal fun hostOf(input: String): String? {
    val trimmed = input.trim().substringBefore('#').substringBefore('?')
    if (trimmed.isEmpty()) return null
    val withoutScheme = if (trimmed.contains("://")) {
        val scheme = trimmed.substringBefore("://")
        if (!SCHEME_REGEX.matches(scheme)) return null
        trimmed.substringAfter("://")
    } else {
        trimmed
    }
    val authority = withoutScheme.substringBefore('/')
    val hostPort = authority.substringAfterLast('@')
    if (hostPort.isEmpty() || hostPort.startsWith(':')) return null
    val rawHost = when {
        hostPort.startsWith('[') -> {
            val end = hostPort.indexOf(']')
            if (end <= 1) return null
            val rest = hostPort.substring(end + 1)
            if (!isValidOptionalPort(rest)) return null
            hostPort.substring(1, end).substringBefore('%')
        }
        // Bare IPv6 address without brackets (e.g. "fe80::1").
        hostPort.count { it == ':' } > 1 -> hostPort.substringBefore('%')
        else -> {
            val colon = hostPort.indexOf(':')
            if (colon >= 0) {
                if (!isValidOptionalPort(hostPort.substring(colon))) return null
                hostPort.substring(0, colon)
            } else {
                hostPort
            }
        }
    }
    val lowered = rawHost.lowercase()
    val host = if (lowered.endsWith('.')) lowered.dropLast(1) else lowered
    if (host.isEmpty() || host.endsWith('.') || ".." in host || host.any { it.isWhitespace() || it == '\\' || it == '[' || it == ']' }) return null
    return host
}

private val SCHEME_REGEX = Regex("^[A-Za-z][A-Za-z0-9+.-]*$")

private fun isValidOptionalPort(suffix: String): Boolean {
    if (suffix.isEmpty()) return true
    if (!suffix.startsWith(':')) return false
    val port = suffix.substring(1)
    return port.isEmpty() || port.all { it.isDigit() }
}

private fun parseSingleLabelIpv4(host: String): Long? = when {
    host.startsWith("0x") -> host.drop(2).takeIf { it.isNotEmpty() }?.toLongOrNull(16)
    // A leading 0 makes it octal to some resolvers: can't tell which address.
    host.length > 1 && host.startsWith('0') && host.all { it.isDigit() } -> null
    host.all { it.isDigit() } -> host.toLongOrNull()
    else -> null
}

private fun parseDottedIpv4(parts: List<String>): IntArray? {
    if (parts.size != 4) return null
    // "010" is octal (8) to some resolvers: a padded octet can't be trusted.
    if (parts.any { it.length > 1 && it.startsWith('0') && it.all(Char::isDigit) }) return null
    val result = IntArray(4)
    for (i in 0..3) {
        val value = parts[i].toIntOrNull() ?: return null
        if (value !in 0..255) return null
        result[i] = value
    }
    return result
}

private fun isLocalHost(host: String): Boolean {
    if (host.isEmpty() || host == "localhost" || host.endsWith(".local")) return true
    if (':' in host) return isLocalIpv6(host)
    if ('.' !in host) {
        // A plain number is an IPv4 address in one piece (http://134744072 is 8.8.8.8).
        val number = parseSingleLabelIpv4(host) ?: return !(host.all { it.isDigit() } || host.startsWith("0x"))
        if (number !in 0..0xFFFFFFFFL) return false // can't tell: warn
        return isLocalIpv4((number shr 24).toInt() and 0xFF, (number shr 16).toInt() and 0xFF)
    }
    val octets = parseDottedIpv4(host.split('.')) ?: return false // a domain name or padded octet
    return isLocalIpv4(octets[0], octets[1])
}

/** RFC1918 private, link-local (169.254/16) and carrier-grade NAT or VPN (100.64/10) ranges, by the first two octets. */
private fun isLocalNetworkIpv4(a: Int, b: Int): Boolean =
    a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254) || (a == 100 && b in 64..127)

/** The ranges above and loopback, by the first two octets. */
private fun isLocalIpv4(a: Int, b: Int): Boolean = isLocalNetworkIpv4(a, b) || a == 127

private fun isLocalIpv6(host: String): Boolean {
    val groups = parseIpv6Hextets(host) ?: return false
    if (groups.take(7).all { it == 0 } && groups[7] == 1) return true
    if (isIpv4Mapped(groups)) return isLocalIpv4((groups[6] shr 8) and 0xFF, groups[6] and 0xFF)
    val first = groups[0]
    return first and 0xFE00 == 0xFC00 || // unique local, fc00::/7
        first and 0xFFC0 == 0xFE80 // link-local, fe80::/10
}

private fun isLocalNetworkIpv6(host: String): Boolean {
    val groups = parseIpv6Hextets(host) ?: return false
    if (isIpv4Mapped(groups)) return isLocalNetworkIpv4((groups[6] shr 8) and 0xFF, groups[6] and 0xFF)
    val first = groups[0]
    return first and 0xFE00 == 0xFC00 || // unique local, fc00::/7
        first and 0xFFC0 == 0xFE80 // link-local, fe80::/10
}

private fun isIpv4Mapped(groups: IntArray): Boolean =
    groups[0] == 0 && groups[1] == 0 && groups[2] == 0 && groups[3] == 0 && groups[4] == 0 && groups[5] == 0xFFFF

/** Parses a valid IPv6 literal (including expanded or dotted IPv4-mapped forms) into 8 16-bit groups. */
private fun parseIpv6Hextets(host: String): IntArray? {
    var ipv6Part = host
    var trailingIpv4: IntArray? = null
    if ('.' in host) {
        val lastColon = host.lastIndexOf(':')
        if (lastColon < 0) return null
        val octets = parseDottedIpv4(host.substring(lastColon + 1).split('.')) ?: return null
        trailingIpv4 = intArrayOf((octets[0] shl 8) or octets[1], (octets[2] shl 8) or octets[3])
        // Keep a trailing colon only if needed to preserve "::" compression (e.g. "::ffff:192.168.1.2" -> "::ffff:").
        ipv6Part = if (lastColon > 0 && host[lastColon - 1] == ':') host.substring(0, lastColon + 1) else host.substring(0, lastColon)
    }
    val expected = if (trailingIpv4 != null) 6 else 8
    val halves = ipv6Part.split("::")
    if (halves.size > 2) return null
    val left = if (halves[0].isEmpty()) emptyList() else halves[0].split(':')
    val right = if (halves.size == 1 || halves[1].isEmpty()) emptyList() else halves[1].split(':')
    val totalGroups = left.size + right.size
    if (halves.size == 1 && totalGroups != expected) return null
    if (halves.size == 2 && totalGroups >= expected) return null
    fun isHexGroup(group: String) = group.length in 1..4 && group.all { it in '0'..'9' || it in 'a'..'f' }
    if (left.any { !isHexGroup(it) } || right.any { !isHexGroup(it) }) return null
    val result = IntArray(8)
    left.forEachIndexed { index, group -> result[index] = group.toInt(16) }
    val rightStart = expected - right.size
    right.forEachIndexed { index, group -> result[rightStart + index] = group.toInt(16) }
    if (trailingIpv4 != null) {
        result[6] = trailingIpv4[0]
        result[7] = trailingIpv4[1]
    }
    return result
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
