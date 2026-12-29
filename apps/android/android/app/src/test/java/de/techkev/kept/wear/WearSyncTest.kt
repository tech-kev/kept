package de.techkev.kept.wear

import de.techkev.kept.server.ServerHttp
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class WearSyncTest {
    @get:Rule
    val folder = TemporaryFolder()

    private class FakeLink(var watch: Boolean = true) : WatchLink {
        val items = LinkedHashMap<String, JSONObject>()
        val published = mutableListOf<Pair<WearState, List<WearNote>>>()
        var broken = false

        fun add(action: WearAction) { items[action.id] = action.toJson() }
        override suspend fun hasWatch() = watch
        override suspend fun outbox() = items.toMap()
        override suspend fun publish(state: WearState, notes: ByteArray) {
            if (broken) throw IOException("weg")
            published += state to WearProtocol.decodeNotes(notes)
        }
    }

    private class FakeBackend : WearBackend {
        val applied = mutableListOf<String>()
        var results: (WearAction) -> WearBackend.Result = { WearBackend.Result.Done }
        var loaded: WearBackend.Loaded = WearBackend.Loaded.Notes(listOf(note(1)))
        override suspend fun apply(action: WearAction): WearBackend.Result { applied += action.id; return results(action) }
        override suspend fun load(previous: List<WearNote>) = loaded
    }

    private val link = FakeLink()
    private val backend = FakeBackend()
    private var signedIn = true
    private val ledger by lazy { WearLedger(folder.root) }
    private fun sync(force: Boolean = false) = runBlocking {
        WearSync(link, ledger, { backend.takeIf { signedIn } }, 7, { 42L }).run(force)
    }
    private fun create(id: String, at: Long) = WearAction.CreateNote(id, at, "Text $id")

    @Test
    fun appliesActionsInOrderAndAcknowledgesOnce() {
        link.add(create("b", 2)); link.add(create("a", 1))
        assertTrue(sync())
        assertEquals(listOf("a", "b"), backend.applied)
        assertEquals(listOf("a", "b"), link.published.single().first.done)
        assertEquals(1, link.published.single().second.size)
        // Die Uhr hat noch nicht aufgeräumt: nichts doppelt ausführen, nichts erneut senden.
        assertTrue(sync())
        assertEquals(2, backend.applied.size)
        assertEquals(1, link.published.size)
    }

    @Test
    fun offlineKeepsActionsAndOrder() {
        link.add(create("a", 1)); link.add(create("b", 2))
        backend.results = { WearBackend.Result.Retry(PhoneStatus.OFFLINE) }
        assertFalse(sync())
        assertEquals(listOf("a"), backend.applied)
        assertEquals(PhoneStatus.OFFLINE, link.published.single().first.status)
        assertTrue(link.published.single().first.done.isEmpty())
        backend.results = { WearBackend.Result.Done }
        assertTrue(sync())
        assertEquals(listOf("a", "a", "b"), backend.applied)
        assertEquals(PhoneStatus.OK, link.published.last().first.status)
    }

    @Test
    fun lostPublishIsRepeatedWithoutRepeatingTheAction() {
        link.add(create("a", 1))
        link.broken = true
        assertTrue(runCatching { sync() }.exceptionOrNull() is IOException)
        link.broken = false
        assertTrue(sync())
        assertEquals(listOf("a"), backend.applied)
        assertEquals(listOf("a"), link.published.single().first.done)
    }

    @Test
    fun rejectedAndUnknownActionsAreReported() {
        link.add(create("a", 1))
        link.items["x"] = JSONObject().put("id", "x").put("kind", "aus.der.zukunft")
        backend.results = { WearBackend.Result.Rejected("voll") }
        assertTrue(sync())
        assertEquals(setOf("a", "x"), link.published.single().first.rejected.keys)
        assertTrue(sync())
        assertEquals(1, backend.applied.size)
    }

    @Test
    fun signedOutClearsNotesButKeepsActions() {
        sync(force = true)
        assertEquals(1, link.published.last().second.size)
        signedIn = false
        link.add(create("a", 1))
        assertTrue(sync())
        val (state, notes) = link.published.last()
        assertEquals(PhoneStatus.SIGNED_OUT, state.status)
        assertTrue(notes.isEmpty() && state.done.isEmpty())
        signedIn = true
        sync()
        assertEquals(listOf("a"), link.published.last().first.done)
    }

    @Test
    fun offlineLoadKeepsLastNotes() {
        sync(force = true)
        backend.loaded = WearBackend.Loaded.Failed(PhoneStatus.OFFLINE)
        assertFalse(sync(force = true))
        assertEquals(1, link.published.last().second.size)
        assertEquals(PhoneStatus.OFFLINE, link.published.last().first.status)
    }

    @Test
    fun unchangedStateIsOnlySentWhenAsked() {
        sync(); sync()
        assertEquals(1, link.published.size)
        sync(force = true)
        assertEquals(2, link.published.size)
        link.watch = false
        backend.loaded = WearBackend.Loaded.Notes(emptyList())
        sync()
        assertEquals("Ohne Uhr passiert nichts", 2, link.published.size)
    }

    companion object {
        fun note(id: Long) = WearNote(id, "note-$id", "T$id", "x", emptyList(), false, false, false, null, false, false, "u$id")
    }
}

class ServerWearBackendTest {
    private val calls = mutableListOf<Triple<String, String, JSONObject?>>()
    private var answer: (String, String) -> ServerHttp.Response = { _, _ -> ServerHttp.Response(200, "{}") }
    private val backend = ServerWearBackend({ method, path, body ->
        synchronized(calls) { calls += Triple(method, path, body) }
        answer(method, path)
    }, toText = { it.replace(Regex("<[^>]+>"), "") })

    private fun card(id: Long, boxes: Int = 0, text: String = "kurz", preview: String = text, updated: String = "1") = JSONObject()
        .put("id", id).put("syncId", "note-$id").put("noteTitle", "T$id").put("noteBody", text).put("previewText", preview)
        .put("updatedAt", updated).put("bgColor", "")
        .put("checkBoxes", JSONArray().apply { repeat(boxes) { put(JSONObject().put("id", it).put("data", "E$it").put("done", it == 0)) } })

    private fun load(previous: List<WearNote> = emptyList()) =
        (runBlocking { backend.load(previous) } as WearBackend.Loaded.Notes).notes

    @Test
    fun createUsesStableSyncIdAndEscapesText() {
        answer = { _, path ->
            if (path.endsWith("preferences")) ServerHttp.Response(200, """{"defaultNoteColor":"#ffd84d"}""")
            else ServerHttp.Response(200, """{"results":[{"ok":true}]}""")
        }
        val action = WearAction.CreateNote("abc", 7, "a < b & \"c\"\nzweite Zeile")
        assertEquals(WearBackend.Result.Done, runBlocking { backend.apply(action) })
        val mutation = calls.last().third!!.getJSONArray("mutations").getJSONObject(0)
        assertEquals("note-abc", mutation.getString("syncId"))
        assertEquals("a &lt; b &amp; &quot;c&quot;<br>zweite Zeile", mutation.getJSONObject("payload").getString("noteBody"))
        assertEquals("#ffd84d", mutation.getJSONObject("payload").getString("bgColor"))
        assertEquals("abc", mutation.getJSONObject("lww").getString("operationId"))
    }

    @Test
    fun mapsServerAnswers() {
        fun result(code: Int, body: String = "") = runBlocking {
            answer = { _, _ -> ServerHttp.Response(code, body) }
            backend.apply(WearAction.SetChecked("t", 1, 5, "note-5", 9, true))
        }
        assertEquals(WearBackend.Result.Done, result(200))
        assertEquals(Triple("PATCH", "/api/notes/5/checklist-items/9", true),
            calls.last().let { Triple(it.first, it.second, it.third!!.getBoolean("done")) })
        assertEquals(WearBackend.Result.Retry(PhoneStatus.SIGNED_OUT), result(401))
        for (code in listOf(302, 408, 429, 500, 502, 503)) assertEquals(WearBackend.Result.Retry(PhoneStatus.OFFLINE), result(code))
        assertEquals(WearBackend.Result.Rejected("weg"), result(404, """{"error":"weg"}"""))
        assertEquals(WearBackend.Result.Rejected("HTTP 403"), result(403))
    }

    @Test
    fun networkErrorsAreRetried() {
        answer = { _, _ -> throw IOException() }
        assertEquals(WearBackend.Result.Retry(PhoneStatus.OFFLINE), runBlocking { backend.apply(WearAction.CreateNote("a", 1, "x")) })
        assertEquals(WearBackend.Loaded.Failed(PhoneStatus.OFFLINE), runBlocking { backend.load(emptyList()) })
    }

    @Test
    fun loginPageOfAProxyIsNotTakenForNotes() {
        answer = { _, _ -> ServerHttp.Response(200, "<html>Bitte anmelden</html>") }
        assertEquals(WearBackend.Loaded.Failed(PhoneStatus.OFFLINE), runBlocking { backend.load(emptyList()) })
        assertEquals(WearBackend.Result.Retry(PhoneStatus.OFFLINE), runBlocking { backend.apply(WearAction.CreateNote("a", 1, "x")) })
    }

    @Test
    fun followsPagesAndSkipsArchivedAndTrashed() {
        answer = { _, path ->
            val notes = if ("cursor=" in path) listOf(card(3)) else
                listOf(card(1), card(2).put("archived", true), card(4).put("trashed", true))
            ServerHttp.Response(200, JSONObject().put("notes", JSONArray(notes))
                .put("nextCursor", if ("cursor=" in path) JSONObject.NULL else "a+b=").toString())
        }
        assertEquals(listOf(1L, 3L), load().map { it.id })
        assertTrue(calls.last().second.endsWith("cursor=a%2Bb%3D"))
    }

    @Test
    fun completesCutNotesOnceAndReusesThem() {
        val full = card(1, boxes = 20)
        answer = { _, path ->
            if (path == "/api/notes/1") ServerHttp.Response(200, full.toString())
            else ServerHttp.Response(200, JSONObject().put("notes", JSONArray().put(card(1, boxes = 8))).toString())
        }
        val first = load()
        assertEquals(20, first.single().items.size)
        assertFalse(first.single().truncated)
        calls.clear()
        assertEquals(first, load(first))
        assertEquals("Unverändert, kein zweiter Abruf", 1, calls.size)
        load(first.map { it.copy(updatedAt = "alt") })
        assertTrue(calls.any { it.second == "/api/notes/1" })
    }

    @Test
    fun marksCutNoteWhenDetailsFail() {
        answer = { _, path ->
            if (path == "/api/notes/1") ServerHttp.Response(500, "")
            else ServerHttp.Response(200, JSONObject().put("notes", JSONArray().put(card(1, boxes = 8))).toString())
        }
        assertTrue(load().single().truncated)
    }

    @Test
    fun lockedNotesRevealNothing() {
        val note = WearNotes.from(card(1, boxes = 3).put("locked", true), toText = { it })!!
        assertTrue(note.locked && note.title.isEmpty() && note.text.isEmpty() && note.items.isEmpty())
    }

    @Test
    fun jsonNullIsNotShownAsText() {
        val note = WearNotes.from(card(1).put("noteTitle", JSONObject.NULL).put("bgColor", JSONObject.NULL), toText = { it })!!
        assertEquals("", note.title)
        assertNull(note.color)
    }

    @Test
    fun capsHugeNotes() {
        val note = WearNotes.from(card(1, boxes = 400, text = "x".repeat(20_000)), toText = { it })!!
        assertEquals(WearProtocol.MAX_TEXT, note.text.length)
        assertEquals(WearProtocol.MAX_ITEMS, note.items.size)
        assertTrue(note.truncated)
    }
}
