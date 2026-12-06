package com.chris.mingalarpar.feature.locations

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.net.Uri
import com.google.android.gms.maps.model.LatLng
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 *
 * Resolution order:
 *
 * 1) Expand maps.app.goo.gl redirects.
 * 2) Prefer explicit exact coordinates in the Google Maps URL/body:
 *      !3dLAT!4dLNG
 *      query/q/ll/destination/center=LAT,LNG
 *      @LAT,LNG
 * 3) IMPORTANT V1.1 fallback:
 *      /maps/place/PLACE_NAME,FULL_ADDRESS/data=...
 *    Some valid share links resolve to this shape WITHOUT any visible
 *    latitude/longitude tokens. For those, parse the place+address and use
 *    Android Geocoder.getFromLocationName() on a background dispatcher.
 * 4) Save still uses the existing SavedLocation name + LatLng contract.
 *
 * No Google API key is embedded.
 */
data class ResolvedGoogleMapsLocation(
    val name: String,
    val point: LatLng,
    val resolvedUrl: String
)

object GoogleMapsSavedLocationResolver {
    private const val MAX_REDIRECTS = 8
    private const val MAX_HTML_CHARS = 700_000
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 8_000

    suspend fun resolve(
        context: Context,
        rawLink: String,
        manualNameFallback: String = ""
    ): Result<ResolvedGoogleMapsLocation> = withContext(Dispatchers.IO) {
        try {
            Result.success(
                resolveBlocking(
                    context = context.applicationContext,
                    rawLink = rawLink,
                    manualNameFallback = manualNameFallback
                )
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun resolveBlocking(
        context: Context,
        rawLink: String,
        manualNameFallback: String
    ): ResolvedGoogleMapsLocation {
        val startUrl = normalizeAndValidate(rawLink)
        val expanded = expandGoogleMapsUrl(startUrl)

        val explicitPoint =
            extractPoint(expanded.finalUrl)
                ?: extractPoint(expanded.body)

        val geocodeQuery = extractGeocodeQueryFromUrl(expanded.finalUrl)

        val geocodedAddress =
            if (explicitPoint == null && !geocodeQuery.isNullOrBlank()) {
                forwardGeocode(context, geocodeQuery)
            } else {
                null
            }

        val point =
            explicitPoint
                ?: geocodedAddress?.let {
                    LatLng(it.latitude, it.longitude)
                }
                ?: throw IllegalArgumentException(
                    "Google Maps link မှ နေရာ coordinate ကို resolve မလုပ်နိုင်ပါ။ " +
                        "Google Maps မှ Share > Copy link အသစ်နဲ့ ပြန်စမ်းပါ။"
                )

        validatePoint(point)

        val urlName = extractNameFromUrl(expanded.finalUrl)
        val geocodedName = geocodedAddress?.let { bestAddressName(it) }
        val htmlName = extractNameFromHtml(expanded.body)
        val reverseName = reverseGeocodeName(context, point)
        val manual = cleanName(manualNameFallback)

        val resolvedName = sequenceOf(
            urlName,
            geocodedName,
            htmlName,
            reverseName,
            manual
        )
            .mapNotNull { cleanName(it.orEmpty()) }
            .firstOrNull {
                it.isNotBlank() &&
                    !looksLikeCoordinateText(it)
            }
            .orEmpty()

        if (resolvedName.isBlank()) {
            throw IllegalArgumentException(
                "နေရာကိုတွေ့ပေမယ့် Location Name မရပါ။ " +
                    "Location Name ကိုထည့်ပြီး Save ပြန်လုပ်ပါ။"
            )
        }

        return ResolvedGoogleMapsLocation(
            name = resolvedName.take(128),
            point = point,
            resolvedUrl = expanded.finalUrl
        )
    }

    private data class ExpandedPage(
        val finalUrl: String,
        val body: String
    )

    private fun expandGoogleMapsUrl(startUrl: URL): ExpandedPage {
        var current = startUrl
        var redirects = 0

        while (true) {
            validateGoogleMapsUrl(current)

            val connection =
                (current.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    useCaches = false

                    setRequestProperty(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 13; MINGALAR PAR TAXI) " +
                            "AppleWebKit/537.36 (KHTML, like Gecko) " +
                            "Chrome/120 Mobile Safari/537.36"
                    )
                    setRequestProperty(
                        "Accept-Language",
                        "en-US,en;q=0.8"
                    )
                    setRequestProperty(
                        "Accept",
                        "text/html,application/xhtml+xml," +
                            "application/xml;q=0.9,*/*;q=0.8"
                    )
                }

            try {
                val code = connection.responseCode

                if (code in 300..399) {
                    val location =
                        connection.getHeaderField("Location")
                            ?: throw IllegalArgumentException(
                                "Google Maps redirect location မရပါ။"
                            )

                    redirects += 1
                    if (redirects > MAX_REDIRECTS) {
                        throw IllegalArgumentException(
                            "Google Maps link redirect များလွန်းပါသည်။"
                        )
                    }

                    current = URL(current, location)
                    continue
                }

                if (code !in 200..299) {
                    throw IllegalArgumentException(
                        "Google Maps link ဖွင့်မရပါ (HTTP $code)။"
                    )
                }

                val body = readBoundedBody(connection)
                val finalUrl = connection.url.toString()

                validateGoogleMapsUrl(URL(finalUrl))

                return ExpandedPage(
                    finalUrl = finalUrl,
                    body = body
                )
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun readBoundedBody(
        connection: HttpURLConnection
    ): String {
        return try {
            connection.inputStream
                .bufferedReader(Charsets.UTF_8)
                .use { reader ->
                    val out = StringBuilder()
                    val buffer = CharArray(8192)

                    while (out.length < MAX_HTML_CHARS) {
                        val remaining =
                            MAX_HTML_CHARS - out.length

                        val read = reader.read(
                            buffer,
                            0,
                            minOf(buffer.size, remaining)
                        )

                        if (read <= 0) break
                        out.append(buffer, 0, read)
                    }

                    out.toString()
                }
        } catch (_: Throwable) {
            ""
        }
    }

    private fun normalizeAndValidate(raw: String): URL {
        val trimmed = raw.trim()

        require(trimmed.isNotBlank()) {
            "Google Maps Link ထည့်ပါ။"
        }

        val normalized = when {
            trimmed.startsWith(
                "https://",
                ignoreCase = true
            ) -> trimmed

            trimmed.startsWith(
                "http://",
                ignoreCase = true
            ) -> trimmed

            else -> "https://$trimmed"
        }

        val url = try {
            URL(normalized)
        } catch (_: Throwable) {
            throw IllegalArgumentException(
                "Google Maps Link format မမှန်ပါ။"
            )
        }

        validateGoogleMapsUrl(url)
        return url
    }

    private fun validateGoogleMapsUrl(url: URL) {
        val scheme =
            url.protocol.lowercase(Locale.US)

        require(scheme == "https" || scheme == "http") {
            "Google Maps Link သာအသုံးပြုနိုင်ပါသည်။"
        }

        val host =
            url.host
                .lowercase(Locale.US)
                .trimEnd('.')

        val path = url.path.orEmpty()

        val mapsShort =
            host == "maps.app.goo.gl"

        val legacyShort =
            host == "goo.gl" &&
                path.startsWith("/maps")

        val googleCom =
            host == "google.com" ||
                host.endsWith(".google.com")

        val regionalGoogle =
            Regex(
                """(?:^|\.)google\.[a-z]{2,3}(?:\.[a-z]{2})?$"""
            ).matches(host)

        val looksLikeMapsPath =
            path.startsWith("/maps") ||
                host.startsWith("maps.") ||
                mapsShort ||
                legacyShort

        require(
            (mapsShort ||
                legacyShort ||
                googleCom ||
                regionalGoogle) &&
                looksLikeMapsPath
        ) {
            "Google Maps link မဟုတ်ပါ။ " +
                "maps.app.goo.gl သို့မဟုတ် google.com/maps link ကိုသုံးပါ။"
        }
    }

    private fun extractPoint(text: String): LatLng? {
        if (text.isBlank()) return null

        val decoded =
            runCatching {
                Uri.decode(text)
            }.getOrDefault(text)

        // Exact place coordinate first.
        Regex(
            """!3d(-?\d{1,2}(?:\.\d+)?)!4d(-?\d{1,3}(?:\.\d+)?)"""
        ).find(decoded)?.let { match ->
            return latLngOrNull(
                match.groupValues[1],
                match.groupValues[2]
            )
        }

        Regex(
            """!4d(-?\d{1,3}(?:\.\d+)?)!3d(-?\d{1,2}(?:\.\d+)?)"""
        ).find(decoded)?.let { match ->
            return latLngOrNull(
                match.groupValues[2],
                match.groupValues[1]
            )
        }

        runCatching {
            val uri = Uri.parse(decoded)

            for (
                key in listOf(
                    "query",
                    "q",
                    "ll",
                    "destination",
                    "center"
                )
            ) {
                val value =
                    uri.getQueryParameter(key).orEmpty()

                parseCoordinatePair(value)?.let {
                    return it
                }
            }
        }

        // Camera center only after exact/query coordinates.
        Regex(
            """@(-?\d{1,2}(?:\.\d+)?),(-?\d{1,3}(?:\.\d+)?)"""
        ).find(decoded)?.let { match ->
            return latLngOrNull(
                match.groupValues[1],
                match.groupValues[2]
            )
        }

        return parseCoordinatePair(decoded.trim())
    }

    /**
     * V1.1 key fallback for links such as:
     *
     * /maps/place/Aston+Batam+Hotel+%26+Residence,+Jl.+Sriwijaya+No.1,.../data=...
     *
     * The full path segment is deliberately preserved for forward geocoding,
     * because name + full address is more specific than business name alone.
     */
    private fun extractGeocodeQueryFromUrl(
        url: String
    ): String? {
        val uri =
            runCatching {
                Uri.parse(url)
            }.getOrNull()
                ?: return null

        val segments = uri.pathSegments.orEmpty()

        val placeIndex =
            segments.indexOfFirst {
                it.equals(
                    "place",
                    ignoreCase = true
                )
            }

        if (
            placeIndex >= 0 &&
            placeIndex + 1 < segments.size
        ) {
            val candidate =
                Uri.decode(
                    segments[placeIndex + 1]
                )
                    .replace('+', ' ')

            cleanName(candidate)?.let {
                if (
                    it.isNotBlank() &&
                    !looksLikeCoordinateText(it)
                ) {
                    return it
                }
            }
        }

        for (
            key in listOf(
                "query",
                "q",
                "destination"
            )
        ) {
            val candidate =
                uri.getQueryParameter(key).orEmpty()

            val cleaned =
                cleanName(candidate)

            if (
                !cleaned.isNullOrBlank() &&
                !looksLikeCoordinateText(cleaned) &&
                !cleaned.startsWith(
                    "place_id:",
                    ignoreCase = true
                )
            ) {
                return cleaned
            }
        }

        return null
    }

    @Suppress("DEPRECATION")
    private fun forwardGeocode(
        context: Context,
        query: String
    ): Address? {
        if (!Geocoder.isPresent()) {
            return null
        }

        return runCatching {
            Geocoder(
                context,
                Locale.getDefault()
            )
                .getFromLocationName(
                    query,
                    5
                )
                ?.firstOrNull { address ->
                    address.hasLatitude() &&
                        address.hasLongitude() &&
                        address.latitude in -90.0..90.0 &&
                        address.longitude in -180.0..180.0
                }
        }.getOrNull()
    }

    private fun parseCoordinatePair(
        value: String
    ): LatLng? {
        val cleaned =
            value
                .trim()
                .replace(
                    "%2C",
                    ",",
                    ignoreCase = true
                )

        val match =
            Regex(
                """^\s*(-?\d{1,2}(?:\.\d+)?)\s*,\s*(-?\d{1,3}(?:\.\d+)?)\s*$"""
            ).find(cleaned)
                ?: return null

        return latLngOrNull(
            match.groupValues[1],
            match.groupValues[2]
        )
    }

    private fun latLngOrNull(
        latText: String,
        lngText: String
    ): LatLng? {
        val lat =
            latText.toDoubleOrNull()
                ?: return null

        val lng =
            lngText.toDoubleOrNull()
                ?: return null

        if (
            lat !in -90.0..90.0 ||
            lng !in -180.0..180.0
        ) {
            return null
        }

        return LatLng(lat, lng)
    }

    private fun validatePoint(point: LatLng) {
        require(
            point.latitude in -90.0..90.0
        ) {
            "Resolved latitude မမှန်ပါ။"
        }

        require(
            point.longitude in -180.0..180.0
        ) {
            "Resolved longitude မမှန်ပါ။"
        }
    }

    private fun extractNameFromUrl(
        url: String
    ): String? {
        if (url.isBlank()) return null

        val uri =
            runCatching {
                Uri.parse(url)
            }.getOrNull()
                ?: return null

        val segments = uri.pathSegments.orEmpty()

        val placeIndex =
            segments.indexOfFirst {
                it.equals(
                    "place",
                    ignoreCase = true
                )
            }

        if (
            placeIndex >= 0 &&
            placeIndex + 1 < segments.size
        ) {
            val fullPlaceText =
                Uri.decode(
                    segments[placeIndex + 1]
                )
                    .replace('+', ' ')

            // For a business/place URL, first comma-separated component is
            // normally the Google Maps place display name.
            val displayName =
                fullPlaceText
                    .substringBefore(',')
                    .trim()

            cleanName(displayName)?.let {
                if (!looksLikeCoordinateText(it)) {
                    return it
                }
            }

            cleanName(fullPlaceText)?.let {
                if (!looksLikeCoordinateText(it)) {
                    return it
                }
            }
        }

        val searchIndex =
            segments.indexOfFirst {
                it.equals(
                    "search",
                    ignoreCase = true
                )
            }

        if (
            searchIndex >= 0 &&
            searchIndex + 1 < segments.size
        ) {
            val candidate =
                Uri.decode(
                    segments[searchIndex + 1]
                )
                    .replace('+', ' ')

            cleanName(candidate)?.let {
                if (!looksLikeCoordinateText(it)) {
                    return it
                }
            }
        }

        for (key in listOf("query", "q")) {
            val candidate =
                uri.getQueryParameter(key).orEmpty()

            val cleaned =
                cleanName(candidate)

            if (
                !cleaned.isNullOrBlank() &&
                !looksLikeCoordinateText(cleaned) &&
                !cleaned.startsWith(
                    "place_id:",
                    ignoreCase = true
                )
            ) {
                return cleaned
            }
        }

        return null
    }

    private fun extractNameFromHtml(
        html: String
    ): String? {
        if (html.isBlank()) return null

        val patterns = listOf(
            Regex(
                """(?is)<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']"""
            ),
            Regex(
                """(?is)<meta[^>]+content=["']([^"']+)["'][^>]+property=["']og:title["']"""
            ),
            Regex(
                """(?is)<title[^>]*>(.*?)</title>"""
            )
        )

        for (pattern in patterns) {
            val raw =
                pattern.find(html)
                    ?.groupValues
                    ?.getOrNull(1)
                    .orEmpty()

            val cleaned =
                cleanName(
                    raw
                        .replace(
                            Regex("<[^>]+>"),
                            " "
                        )
                        .replace("&amp;", "&")
                        .replace("&#39;", "'")
                        .replace("&quot;", "\"")
                        .replace(
                            "· Google Maps",
                            "",
                            ignoreCase = true
                        )
                        .replace(
                            "- Google Maps",
                            "",
                            ignoreCase = true
                        )
                )

            if (
                !cleaned.isNullOrBlank() &&
                !cleaned.equals(
                    "Google Maps",
                    ignoreCase = true
                ) &&
                !looksLikeCoordinateText(cleaned)
            ) {
                return cleaned
            }
        }

        return null
    }

    private fun bestAddressName(
        address: Address
    ): String? {
        val candidates = listOf(
            address.featureName,
            address.premises,
            address.subLocality,
            address.thoroughfare
        )

        return candidates
            .asSequence()
            .mapNotNull {
                cleanName(it.orEmpty())
            }
            .firstOrNull {
                it.isNotBlank() &&
                    !it.matches(
                        Regex("""^\d+$""")
                    ) &&
                    !looksLikeCoordinateText(it)
            }
    }

    @Suppress("DEPRECATION")
    private fun reverseGeocodeName(
        context: Context,
        point: LatLng
    ): String? {
        if (!Geocoder.isPresent()) {
            return null
        }

        return runCatching {
            val address =
                Geocoder(
                    context,
                    Locale.getDefault()
                )
                    .getFromLocation(
                        point.latitude,
                        point.longitude,
                        1
                    )
                    ?.firstOrNull()
                    ?: return@runCatching null

            val candidates = listOf(
                address.featureName,
                address.premises,
                address.subLocality,
                address.thoroughfare,
                runCatching {
                    address.getAddressLine(0)
                }.getOrNull()
            )

            candidates
                .asSequence()
                .mapNotNull {
                    cleanName(it.orEmpty())
                }
                .firstOrNull {
                    it.isNotBlank() &&
                        !it.matches(
                            Regex("""^\d+$""")
                        ) &&
                        !looksLikeCoordinateText(it)
                }
        }.getOrNull()
    }

    private fun cleanName(
        value: String
    ): String? {
        val cleaned =
            value
                .replace('+', ' ')
                .replace(
                    Regex("""\s+"""),
                    " "
                )
                .trim()
                .trim(
                    '/',
                    '|',
                    '-',
                    '·'
                )
                .trim()

        if (cleaned.isBlank()) {
            return null
        }

        return cleaned.take(256)
    }

    private fun looksLikeCoordinateText(
        value: String
    ): Boolean {
        val v = value.trim()

        if (parseCoordinatePair(v) != null) {
            return true
        }

        return Regex(
            """^-?\d{1,2}(?:\.\d+)?\s*[, ]\s*-?\d{1,3}(?:\.\d+)?$"""
        ).matches(v)
    }
}
