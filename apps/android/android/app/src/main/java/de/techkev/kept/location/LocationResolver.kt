package de.techkev.kept.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.net.Uri
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Tasks
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Löst eine Ortsangabe aus dem Erinnerungsdialog auf („Supermarkt“, „Bahnhofstr. 5“,
 * „Bäckerei bei Arbeit“, „Apotheke in Leipzig“, „hier“).
 *
 * Reihenfolge: gespeicherte Orte → Adresse über den Android-Geocoder →
 * Orte in der Nähe über OpenStreetMap (Nominatim) → Geocoder als Rückfall.
 */
object LocationResolver {

    data class Resolved(
        val displayName: String,
        val latitude: Double,
        val longitude: Double,
        val radiusMeters: Double = 120.0,
        /** high | medium | low */
        val confidence: String = "medium",
        /** savedLocation | geocoder | localSearch | mapPin */
        val source: String
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("displayName", displayName).put("latitude", latitude).put("longitude", longitude)
            .put("radiusMeters", radiusMeters).put("confidence", confidence).put("source", source)
    }

    sealed interface Result {
        data class Found(val location: Resolved) : Result
        data class Ambiguous(val candidates: List<Resolved>) : Result
        data object NotFound : Result
        data class NeedsPermission(val reason: String) : Result
    }

    private sealed interface Anchor {
        data object None : Anchor
        data object NearMe : Anchor
        data class Saved(val place: Resolved) : Anchor
        data class City(val name: String) : Anchor
    }

    private const val LOCAL_SEARCH_LIMIT_METERS = 25_000.0
    private const val ADDRESS_LIMIT_METERS = 150_000.0
    private const val VIEWBOX_LAT = 0.1
    private const val VIEWBOX_LNG = 0.14
    private const val NOMINATIM = "https://nominatim.openstreetmap.org/search"
    const val USER_AGENT = "KeptAndroid-tech-kev/1.0 (https://github.com/tech-kev/kept)"
    private const val CACHE_MS = 10 * 60 * 1000L
    /** Nominatim erlaubt höchstens eine Anfrage pro Sekunde. */
    private const val MIN_INTERVAL_MS = 1100L

    private val NEAR_ME = listOf("near me", "nearby", "in der nähe", "in meiner nähe", "hier", "here")
    private val NEAR_WORDS = listOf("near", "bei", "nahe", "in der nähe von")
    private val STREET_WORDS = setOf(
        "street", "st", "avenue", "ave", "road", "rd", "boulevard", "blvd", "drive", "dr", "lane", "ln", "way",
        "court", "ct", "place", "pl", "straße", "strasse", "str", "weg", "gasse", "allee", "platz", "ring", "damm", "ufer"
    )

    private val cache = ConcurrentHashMap<String, Pair<Long, List<Resolved>>>()
    private val rateLock = Any()
    private var lastRequestMs = 0L

    fun resolve(
        context: Context,
        phrase: String,
        saved: List<Resolved>,
        hasLocationPermission: Boolean,
        preferredAnchor: Location?
    ): Result {
        val text = phrase.trim()
        if (text.isEmpty()) return Result.NotFound
        val (subjectRaw, anchor) = parse(text, saved)

        val savedMatch = when (anchor) {
            is Anchor.Saved -> anchor.place.takeIf { it.displayName == subjectRaw }
            else -> saved.firstOrNull { matchesSaved(it, text) }
        }
        if (savedMatch != null) return Result.Found(savedMatch.copy(confidence = "high", source = "savedLocation"))

        val subject = subjectRaw.ifBlank { text }
        val isAddress = looksLikeAddress(subject)
        val anchorLocation = when (anchor) {
            Anchor.NearMe -> {
                if (!hasLocationPermission) return Result.NeedsPermission("currentLocation")
                preferredAnchor ?: currentLocation(context) ?: return Result.NeedsPermission("currentLocation")
            }
            is Anchor.Saved -> location(anchor.place.latitude, anchor.place.longitude)
            is Anchor.City -> geocode(context, anchor.name, 1).firstOrNull()?.let { location(it.latitude, it.longitude) }
            Anchor.None -> preferredAnchor ?: if (hasLocationPermission) lastKnownLocation(context) else null
        }

        if (isAddress) {
            val candidates = rankByDistance(geocode(context, subject, 5), anchorLocation, ADDRESS_LIMIT_METERS)
            if (candidates.isNotEmpty()) {
                return if (candidates.size == 1) Result.Found(candidates.first().copy(confidence = "high"))
                else Result.Ambiguous(candidates.take(5))
            }
        }

        val local = searchNearby(subject, anchorLocation)
        if (local.isNotEmpty()) {
            val ranked = if (anchorLocation != null) rankByDistance(local, anchorLocation, LOCAL_SEARCH_LIMIT_METERS) else local
            if (ranked.isEmpty()) return Result.NotFound
            return if (ranked.size == 1) Result.Found(ranked.first().copy(confidence = "high"))
            else Result.Ambiguous(ranked.take(5))
        }

        return geocode(context, subject, 1).firstOrNull()?.let { Result.Found(it) } ?: Result.NotFound
    }

    private fun parse(phrase: String, saved: List<Resolved>): Pair<String, Anchor> {
        val lower = phrase.lowercase(Locale.ROOT)
        NEAR_ME.firstOrNull { lower == it || lower.startsWith("$it ") || lower.endsWith(" $it") }?.let { marker ->
            val rest = when {
                lower == marker -> ""
                lower.startsWith("$marker ") -> phrase.drop(marker.length)
                else -> phrase.dropLast(marker.length)
            }.trim().trim(',', '.', '-', ':').trim()
            return rest to Anchor.NearMe
        }
        for (place in saved) {
            val name = place.displayName.lowercase(Locale.ROOT)
            if (lower == name) return place.displayName to Anchor.Saved(place)
            for (word in NEAR_WORDS) {
                val pattern = Regex("""\s+${Regex.escape(word)}\s+${Regex.escape(name)}$""", RegexOption.IGNORE_CASE)
                pattern.find(phrase)?.let { match ->
                    val subject = phrase.substring(0, match.range.first).trim()
                    if (subject.isNotBlank()) return subject to Anchor.Saved(place)
                }
                if (lower == "$word $name") return place.displayName to Anchor.Saved(place)
            }
        }
        Regex("""\s+in\s+([\p{L} .'-]+)$""").find(phrase)?.let { match ->
            val subject = phrase.substring(0, match.range.first).trim()
            val city = match.groupValues[1].trim()
            if (subject.isNotBlank() && city.isNotBlank() && !city.lowercase().startsWith("der nähe")) {
                return subject to Anchor.City(city)
            }
        }
        return phrase to Anchor.None
    }

    private fun matchesSaved(place: Resolved, phrase: String): Boolean {
        val normalized = normalize(phrase)
        return normalize(place.displayName) == normalized
    }

    private fun normalize(text: String) = text.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun looksLikeAddress(text: String): Boolean {
        val words = normalize(text).split(" ")
        val hasNumber = text.any(Char::isDigit)
        val hasStreetWord = words.any { word -> word in STREET_WORDS || STREET_WORDS.any { word.endsWith(it) && it.length >= 3 } }
        return (hasNumber && hasStreetWord) || Regex("""\b\d{4,5}\b""").containsMatchIn(text) || text.count { it == ',' } >= 1 && hasNumber
    }

    private fun rankByDistance(candidates: List<Resolved>, anchor: Location?, limit: Double): List<Resolved> {
        if (anchor == null) return candidates
        return candidates
            .map { it to distance(anchor.latitude, anchor.longitude, it.latitude, it.longitude) }
            .filter { it.second <= limit }
            .sortedBy { it.second }
            .map { it.first }
    }

    // ---------------------------------------------------------------------
    // Android-Geocoder
    // ---------------------------------------------------------------------

    @Suppress("DEPRECATION")
    private fun geocode(context: Context, query: String, max: Int): List<Resolved> {
        if (!Geocoder.isPresent()) return emptyList()
        val addresses = runCatching { Geocoder(context, Locale.getDefault()).getFromLocationName(query, max) }.getOrNull()
            ?: return emptyList()
        return addresses.map { address ->
            Resolved(displayName(address, query), address.latitude, address.longitude, source = "geocoder")
        }
    }

    private fun displayName(address: Address, fallback: String): String {
        val street = listOfNotNull(address.thoroughfare, address.subThoroughfare).joinToString(" ").ifBlank { null }
        val parts = listOfNotNull(address.featureName?.takeIf { it != address.subThoroughfare && it != street }, street, address.locality)
            .filter { it.isNotBlank() }.distinct()
        return parts.joinToString(", ").ifBlank { address.getAddressLine(0) ?: fallback }
    }

    // ---------------------------------------------------------------------
    // OpenStreetMap / Nominatim
    // ---------------------------------------------------------------------

    private fun searchNearby(query: String, anchor: Location?): List<Resolved> {
        val url = Uri.parse(NOMINATIM).buildUpon()
            .appendQueryParameter("q", query)
            .appendQueryParameter("format", "jsonv2")
            .appendQueryParameter("limit", "8")
            .appendQueryParameter("namedetails", "1")
            .appendQueryParameter("accept-language", Locale.getDefault().toLanguageTag())
            .apply {
                if (anchor != null) {
                    val left = anchor.longitude - VIEWBOX_LNG
                    val right = anchor.longitude + VIEWBOX_LNG
                    val top = anchor.latitude + VIEWBOX_LAT
                    val bottom = anchor.latitude - VIEWBOX_LAT
                    appendQueryParameter("viewbox", "%.5f,%.5f,%.5f,%.5f".format(Locale.US, left, top, right, bottom))
                    appendQueryParameter("bounded", "1")
                }
            }.build().toString()

        cache[url]?.let { (at, results) -> if (System.currentTimeMillis() - at < CACHE_MS) return results }
        throttle()
        val results = runCatching {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.connectTimeout = 8000
            connection.readTimeout = 8000
            try {
                if (connection.responseCode !in 200..299) return@runCatching emptyList<Resolved>()
                parseNominatim(connection.inputStream.bufferedReader().use { it.readText() })
            } finally {
                connection.disconnect()
            }
        }.getOrDefault(emptyList())
        cache[url] = System.currentTimeMillis() to results
        return results
    }

    private fun parseNominatim(body: String): List<Resolved> {
        val array = runCatching { JSONArray(body) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val latitude = item.optString("lat").toDoubleOrNull() ?: return@mapNotNull null
            val longitude = item.optString("lon").toDoubleOrNull() ?: return@mapNotNull null
            val name = item.optJSONObject("namedetails")?.optString("name")?.takeIf { it.isNotBlank() }
                ?: item.optString("name").takeIf { it.isNotBlank() }
            val display = item.optString("display_name")
            val label = when {
                name == null -> display.split(",").take(3).joinToString(",").trim()
                else -> listOf(name, display.split(",").drop(1).take(2).joinToString(",").trim())
                    .filter { it.isNotBlank() }.joinToString(", ")
            }
            Resolved(label, latitude, longitude, source = "localSearch")
        }
    }

    private fun throttle() = synchronized(rateLock) {
        val wait = lastRequestMs + MIN_INTERVAL_MS - System.currentTimeMillis()
        if (wait > 0) Thread.sleep(wait)
        lastRequestMs = System.currentTimeMillis()
    }

    // ---------------------------------------------------------------------
    // Gerätestandort
    // ---------------------------------------------------------------------

    @SuppressLint("MissingPermission")
    fun currentLocation(context: Context): Location? = runCatching {
        val client = LocationServices.getFusedLocationProviderClient(context)
        Tasks.await(
            client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, CancellationTokenSource().token),
            15, TimeUnit.SECONDS
        ) ?: Tasks.await(client.lastLocation, 5, TimeUnit.SECONDS)
    }.getOrNull()

    @SuppressLint("MissingPermission")
    private fun lastKnownLocation(context: Context): Location? = runCatching {
        Tasks.await(LocationServices.getFusedLocationProviderClient(context).lastLocation, 5, TimeUnit.SECONDS)
    }.getOrNull()

    private fun location(latitude: Double, longitude: Double) = Location("kept").apply {
        this.latitude = latitude
        this.longitude = longitude
    }

    private fun distance(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val result = FloatArray(1)
        Location.distanceBetween(lat1, lng1, lat2, lng2, result)
        return result[0].toDouble()
    }
}
