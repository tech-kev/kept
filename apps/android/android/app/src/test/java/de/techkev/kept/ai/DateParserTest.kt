package de.techkev.kept.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class DateParserTest {
    // Donnerstag, 3. Dezember 2026, 14:00 in Berlin
    private val now = ZonedDateTime.of(2026, 12, 3, 14, 0, 0, 0, ZoneId.of("Europe/Berlin"))

    private fun due(text: String) = DateParser.parse(text, now)?.due?.toLocalDateTime()?.toString()

    @Test fun morgenUm9() = assertEquals("2026-12-04T09:00", due("Erinnere mich morgen um 9 an den Müll"))
    @Test fun tomorrowAt9pm() = assertEquals("2026-12-04T21:00", due("remind me tomorrow at 9pm to call mom"))
    @Test fun uhrzeitMitMinuten() = assertEquals("2026-12-03T18:30", due("heute um 18:30 Uhr Sport"))
    @Test fun vergangeneUhrzeitHeißtMorgen() = assertEquals("2026-12-04T08:00", due("um 8 Uhr Brötchen holen"))
    @Test fun inMinuten() = assertEquals("2026-12-03T14:20", due("in 20 Minuten Pizza aus dem Ofen"))
    @Test fun inWordHours() = assertEquals("2026-12-03T16:00", due("in two hours check the laundry"))
    @Test fun naechsterFreitagAbends() = assertEquals("2026-12-04T19:00", due("nächsten Freitag abends Kino"))
    @Test fun nextThursday() = assertEquals("2026-12-10T09:00", due("next thursday dentist"))
    @Test fun datumMitPunkt() = assertEquals("2026-12-24T18:00", due("am 24.12. um 18 Uhr Bescherung"))
    @Test fun monatsname() = assertEquals("2027-01-15T09:00", due("am 15. Januar Steuer"))
    @Test fun englishMonth() = assertEquals("2026-12-31T23:00", due("December 31st at 11pm party"))
    @Test fun halbAcht() = assertEquals("2026-12-04T07:30", due("morgen halb 8 Bus"))
    @Test fun morgenFrueh() = assertEquals("2026-12-04T09:00", due("morgen früh Brötchen"))
    @Test fun uebermorgen() = assertEquals("2026-12-05T09:00", due("übermorgen Paket abholen"))

    @Test fun jedenMontag() {
        val match = DateParser.parse("jeden Montag um 7 Mülltonne raus", now)!!
        assertEquals("2026-12-07T07:00", match.due.toLocalDateTime().toString())
        assertEquals("""{"type":"weekly"}""", match.repeatRule)
    }

    @Test fun taeglich() = assertEquals("""{"type":"daily"}""", DateParser.parse("täglich um 8 Tabletten", now)!!.repeatRule)

    @Test fun keineZeit() = assertNull(DateParser.parse("Milch und Brot kaufen", now))

    @Test fun stripRemovesTime() {
        val text = "Erinnere mich morgen um 9 an den Müll"
        val match = DateParser.parse(text, now)!!
        assertEquals("Erinnere mich an den Müll", DateParser.strip(text, match.ranges))
    }
}
