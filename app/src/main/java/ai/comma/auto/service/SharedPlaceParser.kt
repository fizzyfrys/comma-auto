package ai.comma.auto.service

import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Parses shared places from Google Maps / Apple Maps / geo: URIs / raw coordinates,
 * and resolves short links (`maps.app.goo.gl`, `goo.gl/maps`) when possible.
 */
object SharedPlaceParser {
    private val SHORT_URL_REGEX = Regex("""https?://(?:maps\.app\.goo\.gl|goo\.gl/maps|g\.co/maps)/\S+""")
    private val GEO_REGEX = Regex("""geo:\s*([-+]?\d+(?:\.\d+)?)\s*,\s*([-+]?\d+(?:\.\d+)?)(?:\?([^\s]+))?""", RegexOption.IGNORE_CASE)
    private val PAREN_LABEL_REGEX = Regex("""\(([^)]+)\)""")
    private val BANG_COORDS_REGEX = Regex("""!3d([-+]?\d+(?:\.\d+)?)!4d([-+]?\d+(?:\.\d+)?)""")
    private val AT_COORDS_REGEX = Regex("""/@([-+]?\d+(?:\.\d+)?),([-+]?\d+(?:\.\d+)?)""")
    private val QUERY_COORDS_REGEX = Regex("""(?:[?&](?:q|query|ll|destination)=)([-+]?\d+(?:\.\d+)?),([-+]?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    private val QUERY_TEXT_REGEX = Regex("""[?&](?:q|query)=([^&\s]+)""", RegexOption.IGNORE_CASE)
    private val MAPS_PLACE_NAME_REGEX = Regex("""/maps/place/([^/@]+)""")
    private val PLAIN_COORDS_REGEX = Regex("""^\s*([-+]?\d+(?:\.\d+)?)\s*,\s*([-+]?\d+(?:\.\d+)?)\s*$""")
    private val INLINE_COORDS_REGEX = Regex("""([-+]?\d{1,2}\.\d{3,})\s*,\s*([-+]?\d{1,3}\.\d{3,})""")

    private val defaultHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun resolveShortLinkIfNeeded(text: String, httpClient: OkHttpClient = defaultHttpClient): String {
        val match = SHORT_URL_REGEX.find(text) ?: return text
        val shortUrl = match.value
        return try {
            val req = Request.Builder().url(shortUrl).get().build()
            httpClient.newCall(req).execute().use { resp ->
                val resolvedUrl = resp.request.url.toString()
                if (resolvedUrl.isNotBlank() && resolvedUrl != shortUrl) {
                    text.replace(shortUrl, resolvedUrl)
                } else {
                    text
                }
            }
        } catch (_: Exception) {
            text
        }
    }

    fun parseSharedText(text: String, fallbackName: String = "Shared Location"): SavedPlace? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null

        // 1. Plain "lat, lon"
        PLAIN_COORDS_REGEX.find(trimmed)?.let { m ->
            val lat = m.groupValues[1].toDoubleOrNull()
            val lon = m.groupValues[2].toDoubleOrNull()
            if (isValidLatLon(lat, lon)) {
                return SavedPlace(
                    name = fallbackName,
                    address = formatCoords(lat!!, lon!!),
                    latitude = lat,
                    longitude = lon,
                )
            }
        }

        // 2. geo: URI
        GEO_REGEX.find(trimmed)?.let { m ->
            var lat = m.groupValues[1].toDoubleOrNull()
            var lon = m.groupValues[2].toDoubleOrNull()
            val query = m.groupValues.getOrNull(3).orEmpty()
            var label: String? = null
            if (query.isNotEmpty()) {
                val decoded = urlDecode(query)
                PAREN_LABEL_REGEX.find(decoded)?.let { p ->
                    label = p.groupValues[1].trim()
                }
                INLINE_COORDS_REGEX.find(decoded)?.let { c ->
                    val qLat = c.groupValues[1].toDoubleOrNull()
                    val qLon = c.groupValues[2].toDoubleOrNull()
                    if (isValidLatLon(qLat, qLon) && (lat == 0.0 && lon == 0.0)) {
                        lat = qLat
                        lon = qLon
                    }
                }
                if (label.isNullOrBlank()) {
                    QUERY_TEXT_REGEX.find("?$decoded")?.let { qt ->
                        val cand = qt.groupValues[1].substringBefore('(').trim()
                        if (INLINE_COORDS_REGEX.find(cand) == null && cand.isNotEmpty()) {
                            label = cand
                        }
                    }
                }
            }
            if (isValidLatLon(lat, lon)) {
                return SavedPlace(
                    name = label?.takeIf { it.isNotBlank() } ?: fallbackName,
                    address = formatCoords(lat!!, lon!!),
                    latitude = lat!!,
                    longitude = lon!!,
                )
            }
        }

        // 3. Maps URLs (!3d...!4d..., /@lat,lon, ?q=lat,lon, ?ll=lat,lon)
        val urlCoords = BANG_COORDS_REGEX.find(trimmed)
            ?: QUERY_COORDS_REGEX.find(trimmed)
            ?: AT_COORDS_REGEX.find(trimmed)
            ?: INLINE_COORDS_REGEX.find(trimmed)

        if (urlCoords != null) {
            val lat = urlCoords.groupValues[1].toDoubleOrNull()
            val lon = urlCoords.groupValues[2].toDoubleOrNull()
            if (isValidLatLon(lat, lon)) {
                val placeName = extractPlaceName(trimmed) ?: fallbackName
                return SavedPlace(
                    name = placeName,
                    address = formatCoords(lat!!, lon!!),
                    latitude = lat,
                    longitude = lon,
                )
            }
        }

        return null
    }

    private fun extractPlaceName(text: String): String? {
        MAPS_PLACE_NAME_REGEX.find(text)?.let { m ->
            val decoded = urlDecode(m.groupValues[1]).replace('+', ' ').trim()
            if (decoded.isNotEmpty()) return decoded
        }
        QUERY_TEXT_REGEX.find(text)?.let { m ->
            val decoded = urlDecode(m.groupValues[1]).replace('+', ' ').trim()
            if (decoded.isNotEmpty() && INLINE_COORDS_REGEX.find(decoded) == null) {
                return decoded
            }
        }
        val firstLine = text.lines()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("http", ignoreCase = true) && !it.startsWith("geo:", ignoreCase = true) }
        if (!firstLine.isNullOrBlank() && INLINE_COORDS_REGEX.find(firstLine) == null) {
            return firstLine
        }
        return null
    }

    private fun urlDecode(value: String): String {
        return runCatching {
            URLDecoder.decode(value, StandardCharsets.UTF_8.name())
        }.getOrDefault(value)
    }

    private fun isValidLatLon(lat: Double?, lon: Double?): Boolean {
        if (lat == null || lon == null) return false
        return lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0
    }

    private fun formatCoords(lat: Double, lon: Double): String {
        return String.format(java.util.Locale.US, "%.5f, %.5f", lat, lon)
    }
}
