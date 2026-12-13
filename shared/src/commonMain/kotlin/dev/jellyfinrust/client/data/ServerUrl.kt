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
