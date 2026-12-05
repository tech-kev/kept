package de.techkev.kept.network

import android.content.Context
import android.net.Uri
import de.techkev.kept.security.SecretBox
import de.techkev.kept.server.ServerSettings
import org.json.JSONArray
import org.json.JSONObject

/**
 * Zusätzliche HTTP-Header für Reverse-Proxys und Zugangs-Gateways vor dem
 * Kept-Server (z. B. Cloudflare-Access-Service-Tokens). Sie ersetzen nicht die
 * Kept-Anmeldung. Die Werte liegen verschlüsselt im Gerät.
 */
object ConnectionHeaders {
    const val MAX_ENTRIES = 8
    private const val PREFS = "kept_connection_headers"
    private const val KEY = "entries"
    private val NAME_PATTERN = Regex("^[A-Za-z0-9!#$%&'*+.^_`|~-]{1,64}$")
    private val BLOCKED = setOf("authorization", "cookie", "host", "content-length", "connection", "accept-encoding")

    data class Entry(val name: String, val value: String, val enabled: Boolean = true)

    sealed interface Problem {
        data object EmptyName : Problem
        data object EmptyValue : Problem
        data class InvalidName(val name: String) : Problem
        data class BlockedName(val name: String) : Problem
        data class DuplicateName(val name: String) : Problem
        data object TooMany : Problem
    }

    fun load(context: Context): List<Entry> {
        val raw = prefs(context).getString(KEY, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val value = SecretBox.open(item.optString("value")) ?: return@mapNotNull null
            Entry(item.optString("name"), value, item.optBoolean("enabled", true))
        }
    }

    fun saveAll(context: Context, entries: List<Entry>) {
        val clean = entries.filterNot { it.name.isBlank() && it.value.isBlank() }
        require(validate(clean).isEmpty()) { "Invalid connection headers." }
        val array = JSONArray(clean.map {
            JSONObject().put("name", it.name.trim()).put("value", SecretBox.seal(it.value)).put("enabled", it.enabled)
        })
        check(prefs(context).edit().putString(KEY, array.toString()).commit()) { "Could not save connection headers." }
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY).commit()
    }

    /** Probleme je Eintrag (Index → Problem); leer = alles gültig. */
    fun validate(entries: List<Entry>): Map<Int, Problem> {
        val problems = mutableMapOf<Int, Problem>()
        val seen = mutableSetOf<String>()
        entries.forEachIndexed { index, entry ->
            val name = entry.name.trim()
            val lower = name.lowercase()
            val problem = when {
                index >= MAX_ENTRIES -> Problem.TooMany
                name.isEmpty() -> Problem.EmptyName
                !NAME_PATTERN.matches(name) -> Problem.InvalidName(name)
                lower in BLOCKED -> Problem.BlockedName(name)
                lower in seen -> Problem.DuplicateName(name)
                entry.value.isEmpty() || entry.value.any { it == '\r' || it == '\n' } -> Problem.EmptyValue
                else -> null
            }
            seen += lower
            if (problem != null) problems[index] = problem
        }
        return problems
    }

    /** Aktive Header für Anfragen an [url], sofern sie zum eingerichteten Server gehört. */
    fun enabledHeaderMap(context: Context, url: String): Map<String, String> {
        val server = ServerSettings.serverUrl(context)
        if (server != null && origin(server) != origin(url)) return emptyMap()
        return load(context).filter { it.enabled }.associate { it.name.trim() to it.value }
    }

    fun origin(url: String): String? = runCatching {
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val port = if (uri.port != -1) uri.port else if (scheme == "https") 443 else 80
        "$scheme://$host:$port"
    }.getOrNull()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
