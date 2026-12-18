package ru.maeschedule

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderTest {
    @Test
    fun supportsHoursAndMinutesWhileKeepingTotalMinutesInSettings() {
        assertEquals(95, reminderIntervalMinutes("1", "35"))
        assertEquals(45, reminderIntervalMinutes("", "45"))
        assertEquals(1440, reminderIntervalMinutes("24", "0"))
        assertNull(reminderIntervalMinutes("24", "1"))
        assertNull(reminderIntervalMinutes("1", "60"))
        assertNull(reminderIntervalMinutes("0", "0"))
        assertEquals("1 ч 35 мин", formatReminderInterval(95))
        assertEquals("1 ч", formatReminderInterval(60))
        assertEquals("45 мин", formatReminderInterval(45))
    }

    @Test
    fun recognizesGroupsFromAllCoursesIncludingEveningGroups() {
        assertEquals(3, groupInstitute("М3В-228БВк-25"))
        assertEquals(3, groupInstitute("М3О-501С-22"))
        assertEquals(8, groupInstitute("М8О-101Аап-26"))
        assertNull(groupInstitute("М2О-101БВ-26"))
        assertTrue(groupMatches("М8О-311БВ-24", "M80-311"))
        assertTrue(groupMatches("М3В-228БВк-25", "228бвк"))
        assertFalse(groupMatches("М3В-228БВк-25", "229"))
    }

    @Test
    fun schedulesAfterMidnightInMoscowUsingTheConfiguredInterval() {
        val lesson = lesson("00:05", "Практика")
        val reminder = nextReminder(listOf(lesson), 15, Instant.parse("2026-12-19T20:00:00Z"))
        assertEquals(Instant.parse("2026-12-19T20:50:00Z"), reminder?.at)
        assertEquals(Instant.parse("2026-12-19T21:05:00Z"), reminder?.starts)
    }

    @Test
    fun skipsExpiredRemindersAndCombinesClassesAtTheSameTime() {
        val reminder = nextReminder(
            listOf(lesson("08:55", "Физика"), lesson("09:30", "Алгебра"), lesson("09:30", "Анализ")),
            10,
            Instant.parse("2026-12-20T06:00:00Z"),
        )
        assertEquals(Instant.parse("2026-12-20T06:20:00Z"), reminder?.at)
        assertEquals("Алгебра / Анализ", reminder?.title)
        assertEquals("09:30 · 314", reminder?.body)
        assertNull(nextReminder(listOf(lesson("09:30", "Анализ")), 0, Instant.EPOCH))
    }

    @Test
    fun acceptsLocalHttpAndRejectsPublicCleartextAddresses() {
        assertEquals("http://192.168.1.10:5080", validateServerAddress("192.168.1.10:5080"))
        assertEquals("http://10.0.2.2:5080", validateServerAddress("http://10.0.2.2:5080/"))
        assertNull(validateServerAddress("http://example.com:5080"))
        assertNull(validateServerAddress("http://192.168.example.1.10:5080"))
        assertNull(validateServerAddress("http://192.168.1.10:5080/groups"))
    }

    private fun lesson(start: String, name: String) = Lesson(LocalDate.parse("2026-12-20"),
        LocalTime.parse(start), null, name, emptyList(), listOf("314"), emptyList())
}
