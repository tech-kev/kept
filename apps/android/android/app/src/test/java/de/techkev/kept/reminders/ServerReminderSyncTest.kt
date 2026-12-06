package de.techkev.kept.reminders

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ServerReminderSyncTest {

    private val now = ms("2026-12-06T20:00:00Z")

    private fun ms(text: String) = Instant.parse(text).toEpochMilli()

    private fun reminder(vararg pairs: Pair<String, Any?>) = JSONObject().apply {
        put("id", 7); put("syncId", "rem-7"); put("noteId", 3); put("status", "pending")
        put("title", "Milch kaufen"); put("body", JSONObject.NULL); put("latitude", JSONObject.NULL)
        put("dueAtUtc", "2026-12-06T21:00:00.000Z")
        pairs.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
    }

    private fun frontend(syncId: String, due: String?) = ReminderSchedule(
        workspaceId = "ws", generation = "gen", syncId = syncId, reminderId = 7, noteId = 3,
        title = "Milch kaufen", body = null, deepLink = null, timezone = "UTC", repeatRuleJson = null,
        scheduleVersion = 1, anchorMs = null, dueMs = due?.let(::ms), location = null
    )

    private fun plan(vararg items: JSONObject, existing: List<ReminderSchedule> = emptyList()) =
        ServerReminderSync.plan(JSONArray(items.toList()), existing, now, "Erinnerung")

    @Test fun futureReminderIsArmed() {
        val schedule = plan(reminder()).schedules.single()
        assertEquals(ms("2026-12-06T21:00:00Z"), schedule.dueMs)
        assertEquals(LegacyReminders.WORKSPACE, schedule.workspaceId)
        assertEquals(ServerReminderSync.GENERATION, schedule.generation)
        assertEquals("rem-7", schedule.syncId)
        assertEquals("kept://note/3", schedule.deepLink)
    }

    @Test fun reminderAlreadyPlannedByFrontendIsSkipped() =
        assertTrue(plan(reminder(), existing = listOf(frontend("rem-7", "2026-12-06T21:00:00Z"))).schedules.isEmpty())

    @Test fun reminderMovedOnTheWebIsArmedAtTheNewTime() =
        assertEquals(1, plan(reminder(), existing = listOf(frontend("rem-7", "2026-12-06T23:00:00Z"))).schedules.size)

    @Test fun locationRemindersStayWithTheFrontend() {
        val result = plan(reminder("latitude" to 51.3, "longitude" to 12.4))
        assertTrue(result.schedules.isEmpty() && result.catchUp.isEmpty())
    }

    @Test fun missingTitleUsesDefault() =
        assertEquals("Erinnerung", plan(reminder("title" to null)).schedules.single().title)

    @Test fun recentlyFiredReminderUnknownToThePhoneIsCaughtUp() {
        val result = plan(reminder("status" to "fired", "dueAtUtc" to "2026-12-06T19:50:00Z"))
        assertTrue(result.schedules.isEmpty())
        assertEquals("rem-7", result.catchUp.single().syncId)
    }

    @Test fun firedReminderThePhoneKnewIsNotRepeated() =
        assertTrue(plan(reminder("status" to "fired", "dueAtUtc" to "2026-12-06T19:50:00Z"),
            existing = listOf(frontend("rem-7", null))).catchUp.isEmpty())

    @Test fun oldFiredAndDismissedRemindersAreIgnored() {
        val result = plan(
            reminder("status" to "fired", "dueAtUtc" to "2026-12-06T18:00:00Z"),
            reminder("id" to 8, "syncId" to "rem-8", "status" to "dismissed")
        )
        assertTrue(result.schedules.isEmpty() && result.catchUp.isEmpty())
    }

    @Test fun parsesServerTimestamps() {
        assertEquals(ms("2026-12-06T21:00:00Z"), ServerReminderSync.parseUtc("2026-12-06T21:00:00.000Z"))
        assertEquals(ms("2026-12-06T21:00:00Z"), ServerReminderSync.parseUtc("2026-12-06 21:00:00"))
        assertEquals(null, ServerReminderSync.parseUtc("morgen"))
    }
}
