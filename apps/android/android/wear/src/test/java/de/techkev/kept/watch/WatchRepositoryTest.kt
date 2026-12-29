package de.techkev.kept.watch

import de.techkev.kept.watch.data.Pending
import de.techkev.kept.watch.data.PhoneLink
import de.techkev.kept.watch.data.WatchData
import de.techkev.kept.watch.data.WatchRepository
import de.techkev.kept.watch.data.WatchStore
import de.techkev.kept.watch.ui.splitParagraphs
import de.techkev.kept.wear.PhoneStatus
import de.techkev.kept.wear.WearAction
import de.techkev.kept.wear.WearNote
import de.techkev.kept.wear.WearProtocol
import de.techkev.kept.wear.WearState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class WatchRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private class FakeLink : PhoneLink {
        val sent = LinkedHashMap<String, WearAction>()
        var state: PhoneLink.Snapshot? = null
        var reach = PhoneLink.Reach.OK
        var broken = false
        var refreshes = 0

        private fun check() { if (broken) throw IOException("Data Layer weg") }
        override suspend fun send(action: WearAction) { check(); sent[action.id] = action }
        override suspend fun sentIds(): Set<String> { check(); return sent.keys.toSet() }
        override suspend fun remove(ids: Collection<String>) { check(); ids.forEach(sent::remove) }
        override suspend fun snapshot(knownPublishedAtMs: Long): PhoneLink.Snapshot? { check(); return state }
        override suspend fun requestRefresh(): PhoneLink.Reach { check(); refreshes++; return reach }
    }

    private val link = FakeLink()
    private val file by lazy { File(folder.root, "watch.json") }
    private fun TestScope.repository() = WatchRepository(WatchStore(file), link, backgroundScope, { 1_000_000L })

    private fun note(id: Long, syncId: String = "note-$id", items: List<WearNote.Item> = emptyList()) =
        WearNote(id, syncId, "T$id", "", items, false, false, false, null, false, false, "u")

    private fun state(at: Long, done: List<String> = emptyList(), rejected: Map<String, String> = emptyMap(), status: PhoneStatus = PhoneStatus.OK) =
        WearState(status, at, done, rejected)

    @Test
    fun newNoteIsShownUntilThePhoneReturnsIt() = runTest {
        val repository = repository()
        repository.create("  Milch kaufen \n")
        testScheduler.runCurrent()
        val action = repository.view.value.data.drafts.single().action as WearAction.CreateNote
        assertEquals("Milch kaufen", action.text)
        assertEquals(setOf(action.id), link.sent.keys)

        link.state = PhoneLink.Snapshot(state(5, done = listOf(action.id)), listOf(note(9, action.syncId)))
        repository.receive()
        val data = repository.view.value.data
        assertTrue(data.drafts.isEmpty() && data.pending.isEmpty())
        assertEquals(9L, data.shownNotes.single().id)
        assertTrue("Zugestelltes wird aufgeräumt", link.sent.isEmpty())
    }

    @Test
    fun blankNotesAreIgnored() = runTest {
        val repository = repository()
        repository.create(" \n ")
        testScheduler.runCurrent()
        assertTrue(repository.view.value.data.pending.isEmpty())
    }

    @Test
    fun noteSurvivesRestartAndBrokenDataLayer() = runTest {
        link.broken = true
        repository().create("Wichtig")
        testScheduler.runCurrent()
        assertTrue(link.sent.isEmpty())

        link.broken = false
        link.reach = PhoneLink.Reach.NO_PHONE
        val restarted = repository()
        restarted.open()
        testScheduler.runCurrent()
        assertEquals("Wichtig", (link.sent.values.single() as WearAction.CreateNote).text)
        assertEquals(PhoneLink.Reach.NO_PHONE, restarted.view.value.reach)
        assertFalse(restarted.view.value.refreshing)
        assertEquals(1, restarted.view.value.data.drafts.size)
    }

    @Test
    fun deliveredNoteStaysVisibleWhileNotesAreStale() = runTest {
        val repository = repository()
        repository.create("Neu")
        testScheduler.runCurrent()
        val id = link.sent.keys.single()
        link.state = PhoneLink.Snapshot(state(5, done = listOf(id), status = PhoneStatus.OFFLINE), listOf(note(1)))
        repository.receive()
        assertEquals(Pending.State.DELIVERED, repository.view.value.data.drafts.single().state)
        assertTrue(link.sent.isEmpty())
    }

    @Test
    fun rejectedNoteCanBeSentAgainOrDeleted() = runTest {
        val repository = repository()
        repository.create("Abgelehnt")
        testScheduler.runCurrent()
        val first = link.sent.keys.single()
        link.state = PhoneLink.Snapshot(state(5, rejected = mapOf(first to "voll")), emptyList())
        repository.receive()
        assertEquals(Pending.State.FAILED, repository.view.value.data.drafts.single().state)

        repository.retry(first)
        testScheduler.runCurrent()
        val second = link.sent.keys.single()
        assertTrue(second != first)
        assertEquals("Abgelehnt", (repository.view.value.data.drafts.single().action as WearAction.CreateNote).text)

        repository.discard(second)
        testScheduler.runCurrent()
        assertTrue(repository.view.value.data.pending.isEmpty() && link.sent.isEmpty())
    }

    @Test
    fun ticksApplyAtOnceAndLastOneWins() = runTest {
        val target = note(3, items = listOf(WearNote.Item(1, "a", false, 0), WearNote.Item(2, "b", true, 0)))
        link.state = PhoneLink.Snapshot(state(1), listOf(target))
        val repository = repository()
        repository.receive()
        repository.setChecked(target, 1, true)
        testScheduler.runCurrent()
        assertEquals(listOf(true, true), repository.view.value.data.shownNotes.single().items.map { it.done })
        repository.setChecked(target, 1, false)
        testScheduler.runCurrent()
        assertEquals(listOf(false, true), repository.view.value.data.shownNotes.single().items.map { it.done })

        // Abgelehnt (Notiz nur lesbar): Häkchen springt auf den Stand vom Handy zurück.
        repository.setChecked(target, 2, false)
        testScheduler.runCurrent()
        link.state = PhoneLink.Snapshot(state(2, rejected = link.sent.keys.associateWith { "nur lesen" }), listOf(target))
        repository.receive()
        assertEquals(listOf(false, true), repository.view.value.data.shownNotes.single().items.map { it.done })
        assertTrue(repository.view.value.data.pending.isEmpty())
    }

    @Test
    fun unreadableNotesKeepTheOldOnes() {
        val pending = Pending(WearAction.CreateNote("a", 1, "x"), Pending.State.WAITING)
        val data = WatchData(listOf(note(1)), PhoneStatus.OK, 3, listOf(pending)).receive(state(4, done = listOf("a")), null)
        assertEquals(1, data.notes.size)
        assertEquals("Der nächste Versuch liest denselben Stand noch einmal", 3L, data.publishedAtMs)
        assertEquals(Pending.State.DELIVERED, data.pending.single().state)
    }

    @Test
    fun openAsksThePhoneOnlyOnceInAWhile() = runTest {
        link.state = PhoneLink.Snapshot(state(1), emptyList())
        val repository = repository()
        repository.open()
        // Das Handy antwortet nicht: Nach 30 Sekunden hört das Warten auf.
        testScheduler.runCurrent()
        assertTrue(repository.view.value.refreshing)
        testScheduler.advanceTimeBy(31_000)
        assertFalse(repository.view.value.refreshing)
        repository.open()
        testScheduler.runCurrent()
        assertEquals(1, link.refreshes)
        repository.refresh()
        testScheduler.runCurrent()
        assertEquals(2, link.refreshes)
    }

    @Test
    fun corruptFileStartsEmpty() {
        file.writeText("{kaputt")
        assertEquals(WatchData(), WatchStore(file).read())
    }

    @Test
    fun protocolRoundTrip() {
        val notes = listOf(note(1, items = listOf(WearNote.Item(5, "ä 🎉", true, 2))).copy(color = "#ffd84d", text = "a\nb"))
        assertEquals(notes, WearProtocol.decodeNotes(WearProtocol.encodeNotes(notes)))
        val create = WearAction.CreateNote("a", 1, "Text")
        val check = WearAction.SetChecked("b", 2, 3, "note-3", 4, true)
        assertEquals(create, WearAction.fromJson(create.toJson()))
        assertEquals(check, WearAction.fromJson(check.toJson()))
        val data = WatchData(notes, PhoneStatus.OFFLINE, 9, listOf(Pending(create, Pending.State.FAILED), Pending(check, Pending.State.WAITING)))
        assertEquals(data, WatchData.fromJson(data.toJson()))
        assertNull(WearAction.fromJson(create.toJson().put("kind", "neu")))
    }

    @Test
    fun longParagraphsAreSplitAtWords() {
        val text = "Wort ".repeat(300).trim() + "\n\n" + "x".repeat(900)
        val parts = splitParagraphs(text)
        assertTrue(parts.all { it.length <= 400 && it.isNotEmpty() })
        assertEquals(text.filterNot { it.isWhitespace() }, parts.joinToString("").filterNot { it.isWhitespace() })
    }
}
