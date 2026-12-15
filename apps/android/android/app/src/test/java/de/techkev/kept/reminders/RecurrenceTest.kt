package de.techkev.kept.reminders

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

/**
 * Erwartete Werte stammen aus server/reminder-recurrence.js (nextRepeatDueAt),
 * damit App und Server dieselben Folgetermine berechnen.
 */
class RecurrenceTest {

    private fun next(due: String, rule: String, zone: String, now: String, anchor: String? = null): String {
        val parsed = Recurrence.parseRule(rule)!!
        val result = Recurrence.nextDueAt(
            Instant.parse(due), parsed, zone, Instant.parse(now), Instant.parse(anchor ?: due)
        )!!
        return Recurrence.format(result)
    }

    @Test fun dailyAcrossSpringForward() =
        assertEquals("2026-03-29T07:30:00.000Z", next("2026-03-28T08:30:00.000Z", """{"type":"daily"}""", "Europe/Berlin", "2026-03-28T09:00:00.000Z"))

    @Test fun dailyAcrossFallBack() =
        assertEquals("2026-10-25T08:30:00.000Z", next("2026-10-24T07:30:00.000Z", """{"type":"daily"}""", "Europe/Berlin", "2026-10-24T08:00:00.000Z"))

    @Test fun monthlyClampsToMonthEnd() =
        assertEquals("2026-02-28T09:00:00.000Z", next("2026-01-31T09:00:00.000Z", """{"type":"monthly"}""", "Europe/Berlin", "2026-01-31T10:00:00.000Z"))

    @Test fun monthlyReturnsToAnchorDay() =
        assertEquals("2026-03-31T08:00:00.000Z", next("2026-02-28T09:00:00.000Z", """{"type":"monthly"}""", "Europe/Berlin", "2026-02-28T10:00:00.000Z", "2026-01-31T09:00:00.000Z"))

    @Test fun weeklyCatchesUp() =
        assertEquals("2026-03-02T18:00:00.000Z", next("2026-01-05T18:00:00.000Z", """{"type":"weekly"}""", "America/New_York", "2026-03-01T00:00:00.000Z"))

    @Test fun customDays() =
        assertEquals("2026-01-22T06:15:00.000Z", next("2026-01-01T06:15:00.000Z", """{"type":"custom_days","intervalDays":3}""", "Asia/Tokyo", "2026-01-20T00:00:00.000Z"))

    @Test fun dailyOnDstDay() =
        assertEquals("2026-03-29T23:30:00.000Z", next("2026-03-29T00:30:00.000Z", """{"type":"daily"}""", "Europe/Berlin", "2026-03-29T01:00:00.000Z"))

    // Fork tech-kev: 02:30 fällt am Umstellungstag auf 03:30, danach wieder 02:30.
    @Test fun dailyReturnsToAnchorTimeAfterDstGap() =
        assertEquals("2026-03-30T00:30:00.000Z", next("2026-03-29T01:30:00.000Z", """{"type":"daily"}""", "Europe/Berlin", "2026-03-29T02:00:00.000Z", "2026-03-28T01:30:00.000Z"))

    @Test fun monthlyAcrossYear() =
        assertEquals("2027-01-31T23:00:00.000Z", next("2026-12-31T23:00:00.000Z", """{"type":"monthly"}""", "UTC", "2027-01-01T00:00:00.000Z"))

    // Fork tech-kev (SOF-106): jährlich, Werte wie server/reminder-recurrence-yearly.test.js.
    @Test fun yearlySameDayNextYear() =
        assertEquals("2027-12-08T07:00:00.000Z", next("2026-12-08T07:00:00.000Z", """{"type":"yearly"}""", "Europe/Berlin", "2026-12-08T07:00:01.000Z"))

    @Test fun yearlyLeapDayClampsAndReturns() {
        assertEquals("2029-02-28T08:00:00.000Z", next("2028-02-29T08:00:00.000Z", """{"type":"yearly"}""", "UTC", "2028-02-29T09:00:00.000Z"))
        assertEquals("2032-02-29T08:00:00.000Z", next("2031-02-28T08:00:00.000Z", """{"type":"yearly"}""", "UTC", "2031-03-01T00:00:00.000Z", "2028-02-29T08:00:00.000Z"))
    }

    @Test fun noneIsNotARule() = assertEquals(null, Recurrence.parseRule("""{"type":"none"}"""))
}
