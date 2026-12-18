package ru.maeschedule

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReminderTest {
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
