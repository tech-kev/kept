package de.techkev.kept.reminders

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ReminderPlannerTest {

    private fun item(vararg pairs: Pair<String, Any?>) = JSONObject().apply {
        put("id", 7); put("syncId", "rem-1"); put("noteId", 3); put("status", "pending")
        put("timezone", "Europe/Berlin"); put("title", "<b>Milch</b> kaufen")
        pairs.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
    }

    private fun parse(json: JSONObject) = ReminderPlanner.parse(json, "ws", "gen", "Erinnerung")

    private fun ms(text: String) = Instant.parse(text).toEpochMilli()

    @Test fun parsesTimeReminder() {
        val parsed = parse(item("dueAtUtc" to "2026-05-01T08:00:00.000Z")) as ReminderPlanner.Parsed.Schedulable
        assertEquals(ms("2026-05-01T08:00:00.000Z"), parsed.schedule.dueMs)
        assertEquals("Milch kaufen", parsed.schedule.title)
        assertEquals("kept://note/3?workspace=ws&generation=gen", parsed.schedule.deepLink)
    }

    @Test fun locationReminderHasNoTime() {
        val parsed = parse(item(
            "dueAtUtc" to "2026-05-01T08:00:00.000Z", "locationName" to "Supermarkt",
            "latitude" to 51.3, "longitude" to 12.4, "locationTrigger" to "leave"
        )) as ReminderPlanner.Parsed.Schedulable
        assertNull(parsed.schedule.dueMs)
        assertEquals("leave", parsed.schedule.location!!.trigger)
        assertEquals(120.0, parsed.schedule.location!!.radiusMeters, 0.0)
    }

    @Test fun firedRemindersAreInactive() =
        assertTrue(parse(item("status" to "fired", "dueAtUtc" to "2026-05-01T08:00:00.000Z")) is ReminderPlanner.Parsed.Inactive)

    @Test fun missingTimeAndPlaceIsInvalid() =
        assertTrue(parse(item()) is ReminderPlanner.Parsed.Invalid)

    @Test fun mergeKeepsNativeProgress() {
        val incoming = (parse(item("dueAtUtc" to "2026-05-01T08:00:00.000Z")) as ReminderPlanner.Parsed.Schedulable).schedule
        val advanced = incoming.copy(dueMs = ms("2026-05-02T08:00:00.000Z"), lastOccurrenceId = "x")
        val plan = ReminderPlanner.merge(listOf(advanced), listOf(ReminderPlanner.Parsed.Schedulable(incoming)))
        assertEquals(ms("2026-05-02T08:00:00.000Z"), plan.schedules.single().dueMs)
        assertEquals("x", plan.schedules.single().lastOccurrenceId)
    }

    @Test fun mergeRemovesMissing() {
        val schedule = (parse(item("dueAtUtc" to "2026-05-01T08:00:00.000Z")) as ReminderPlanner.Parsed.Schedulable).schedule
        val plan = ReminderPlanner.merge(listOf(schedule), emptyList())
        assertEquals(listOf(schedule.key), plan.removedKeys)
    }

    @Test fun firingRepeatingAdvances() {
        val schedule = (parse(item("dueAtUtc" to "2026-05-01T08:00:00.000Z", "repeatRule" to """{"type":"daily"}""")) as ReminderPlanner.Parsed.Schedulable).schedule
        val outcome = ReminderPlanner.fire(schedule, null, null, ms("2026-05-01T08:00:05.000Z")) as ReminderPlanner.FireOutcome.Deliver
        assertEquals(ms("2026-05-02T08:00:00.000Z"), outcome.updated.dueMs)
        assertEquals("rem-1@2026-05-01T08:00:00.000Z#v1", outcome.occurrence.occurrenceId)
        assertEquals("2026-05-02T08:00:00.000Z", outcome.occurrence.payload().getString("nextDueAtUtc"))
        assertTrue(outcome.occurrence.alert)
    }

    @Test fun staleOccurrencesAreRecordedSilently() {
        val schedule = (parse(item("dueAtUtc" to "2026-05-01T08:00:00.000Z")) as ReminderPlanner.Parsed.Schedulable).schedule
        val outcome = ReminderPlanner.fire(schedule, null, null, ms("2026-05-20T08:00:00.000Z")) as ReminderPlanner.FireOutcome.Deliver
        assertTrue(!outcome.occurrence.alert)
        assertTrue(outcome.updated.isDone)
    }

    @Test fun earlyAlarmIsIgnored() {
        val schedule = (parse(item("dueAtUtc" to "2026-05-01T08:00:00.000Z")) as ReminderPlanner.Parsed.Schedulable).schedule
        assertTrue(ReminderPlanner.fire(schedule, null, null, ms("2026-05-01T07:59:00.000Z")) is ReminderPlanner.FireOutcome.Ignore)
    }
}
