package de.techkev.kept.sync

import de.techkev.kept.sync.NoteSyncPrefetch.Base
import de.techkev.kept.sync.NoteSyncPrefetch.State
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteSyncPrefetchTest {

    private val base = Base("http://kept", "account:1", "hash", 10)

    private fun response(cursor: Long, hasMore: Boolean = false) =
        JSONObject().put("changes", JSONArray().put(JSONObject().put("sequence", cursor))).put("cursor", cursor).put("hasMore", hasMore)

    private fun chain(vararg cursors: Long): State {
        val state = State()
        NoteSyncPrefetch.applyReport(state, base)
        var from = base.cursor
        cursors.forEach { assertTrue(NoteSyncPrefetch.append(state, base, from, response(it))); from = it }
        return state
    }

    @Test
    fun `weiter geholt wird ab der letzten Seite, sonst ab dem gemeldeten Stand`() {
        val state = chain()
        assertEquals(10L, NoteSyncPrefetch.nextCursor(state))
        assertTrue(NoteSyncPrefetch.append(state, base, 10, response(15)))
        assertEquals(15L, NoteSyncPrefetch.nextCursor(state))
        assertFalse("muss an die Kette anschließen", NoteSyncPrefetch.append(state, base, 10, response(20)))
    }

    @Test
    fun `ein neuer Stand des Frontends löscht nur übernommene Seiten`() {
        val state = chain(15, 20, 25)
        NoteSyncPrefetch.applyReport(state, base.copy(cursor = 20))
        assertEquals(listOf(20L), state.pages.map { it.from })
    }

    @Test
    fun `liegt der Stand mitten in einer Seite, wird alles verworfen`() {
        val state = chain(15, 20)
        NoteSyncPrefetch.applyReport(state, base.copy(cursor = 17))
        assertTrue(state.pages.isEmpty())
        assertEquals(17L, NoteSyncPrefetch.nextCursor(state))
    }

    @Test
    fun `anderes Konto oder anderer Server verwirft alles`() {
        val other = chain(15)
        NoteSyncPrefetch.applyReport(other, base.copy(tokenHash = "other"))
        assertTrue(other.pages.isEmpty())
        val moved = chain(15)
        NoteSyncPrefetch.applyReport(moved, base.copy(server = "http://neu"))
        assertTrue(moved.pages.isEmpty())
    }

    @Test
    fun `das Frontend bekommt nur die Kette ab seinem Stand und nur für sein Konto`() {
        val state = chain(15, 20)
        assertEquals(listOf(10L, 15L), NoteSyncPrefetch.pagesFrom(state, "account:1", "hash", 10).map { it.from })
        assertEquals(listOf(15L), NoteSyncPrefetch.pagesFrom(state, "account:1", "hash", 15).map { it.from })
        assertTrue(NoteSyncPrefetch.pagesFrom(state, "account:1", "hash", 12).isEmpty())
        assertTrue(NoteSyncPrefetch.pagesFrom(state, "account:2", "hash", 10).isEmpty())
        assertTrue(NoteSyncPrefetch.pagesFrom(state, "account:1", "other", 10).isEmpty())
    }

    @Test
    fun `ein zwischendurch gemeldeter Stand verhindert das Anhängen veralteter Seiten`() {
        val state = chain(15)
        NoteSyncPrefetch.applyReport(state, base.copy(cursor = 15))
        assertFalse(NoteSyncPrefetch.append(state, base, 15, response(20)))
    }

    @Test
    fun `höchstens MAX_PAGES Seiten`() {
        val state = chain(*LongArray(NoteSyncPrefetch.MAX_PAGES) { 11L + it })
        assertFalse(NoteSyncPrefetch.append(state, base, NoteSyncPrefetch.nextCursor(state)!!, response(99)))
    }

    @Test
    fun `Ablage übersteht Kodieren und Dekodieren`() {
        val state = chain(15, 20)
        val decoded = NoteSyncPrefetch.decode(JSONObject(NoteSyncPrefetch.encode(state).toString()))
        assertEquals(base, decoded.base)
        assertEquals(listOf(10L to 15L, 15L to 20L), decoded.pages.map { it.from to it.to })
    }

    @Test
    fun `Token-Hash ist SHA-256 wie im Frontend`() {
        assertEquals("2bb80d537b1da3e38bd30361aa855686bde0eacd7162fef6a25fe97bf527a25b", NoteSyncPrefetch.tokenHash("secret"))
    }
}
