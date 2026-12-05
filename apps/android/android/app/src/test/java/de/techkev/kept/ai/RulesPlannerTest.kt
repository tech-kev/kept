package de.techkev.kept.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class RulesPlannerTest {
    private val now = ZonedDateTime.of(2026, 12, 3, 14, 0, 0, 0, ZoneId.of("Europe/Berlin"))
    private val context = CaptureContext(
        now = now,
        language = "de-DE",
        notes = listOf(
            CaptureContext.ContextNote(11, "Einkaufsliste", true, "", emptyList()),
            CaptureContext.ContextNote(12, "Urlaub Norwegen", false, "Fähre buchen", emptyList()),
        ),
        labels = emptyList(),
        places = listOf(CaptureContext.Place("Zuhause", "home", 51.3, 12.4, 120.0)),
        resolvePlace = { phrase -> if (phrase.contains("Bäcker", true)) CaptureContext.Place("Bäckerei Schmidt", null, 51.2, 12.3, 120.0) else null }
    )

    private fun actions(text: String) = RulesPlanner.plan(text, context).getJSONArray("actions").let { array ->
        (0 until array.length()).map { array.getJSONObject(it) }
    }

    @Test fun zeiterinnerung() {
        val result = actions("Erinnere mich morgen um 9 an den Müll")
        assertEquals("create_text_note", result[0].getString("type"))
        assertEquals("Den Müll", result[0].getString("title"))
        assertEquals("set_reminder", result[1].getString("type"))
        assertEquals("2026-12-04T08:00:00.000Z", result[1].getString("dueAtUtc"))
        assertFalse(result[1].has("noteId"))
    }

    @Test fun ortserinnerung() {
        val result = actions("Erinnere mich wenn ich beim Bäcker bin an Brötchen")
        assertEquals("set_reminder", result[1].getString("type"))
        assertEquals("Bäckerei Schmidt", result[1].getString("locationName"))
        assertEquals("arrive", result[1].getString("locationTrigger"))
    }

    @Test fun zuhauseVerlassen() {
        val result = actions("wenn ich zuhause bin Wäsche aufhängen")
        assertEquals("Zuhause", result[1].getString("locationName"))
    }

    @Test fun zurListeHinzufuegen() {
        val result = actions("Füge Milch und Brot zur Einkaufsliste hinzu")
        assertEquals(1, result.size)
        assertEquals("add_checklist_items", result[0].getString("type"))
        assertEquals(11L, result[0].getLong("noteId"))
        assertEquals("[\"Milch\",\"Brot\"]", result[0].getJSONArray("items").toString())
    }

    @Test fun neueListe() {
        val result = actions("Packliste: Zelt, Schlafsack und Lampe")
        assertEquals("create_todo_note", result[0].getString("type"))
        assertEquals("Packliste", result[0].getString("title"))
        assertEquals(3, result[0].getJSONArray("items").length())
    }

    @Test fun kaufen() {
        val result = actions("Eier, Butter und Mehl kaufen")
        assertEquals("create_todo_note", result[0].getString("type"))
        assertEquals("Einkaufen", result[0].getString("title"))
    }

    @Test fun archivieren() {
        val result = actions("Archiviere die Notiz Urlaub Norwegen")
        assertEquals("archive_note", result[0].getString("type"))
        assertEquals(12L, result[0].getLong("noteId"))
    }

    @Test fun englishReminder() {
        val result = actions("remind me tomorrow at 7pm to water the plants")
        assertEquals("Water the plants", result[0].getString("title"))
        assertEquals("2026-12-04T18:00:00.000Z", result[1].getString("dueAtUtc"))
    }

    @Test fun einfacheNotiz() {
        val result = actions("Idee für den Blog über selbst gehostete Notizen")
        assertEquals(1, result.size)
        assertEquals("create_text_note", result[0].getString("type"))
        assertTrue(result[0].getString("title").startsWith("Idee"))
    }
}
