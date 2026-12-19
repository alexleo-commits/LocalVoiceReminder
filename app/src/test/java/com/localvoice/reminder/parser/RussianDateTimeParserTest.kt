package com.localvoice.reminder.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class RussianDateTimeParserTest {

    private val zoneId = ZoneId.of("Europe/Moscow")
    private val parser = RussianDateTimeParser(zoneId)

    // Фиксированная опорная точка: Среда, 16 декабря 2026, 10:00
    private val fixedNow = LocalDateTime.of(2026, 12, 16, 10, 0)

    private fun toLocalDateTime(epochMs: Long): LocalDateTime =
        Instant.ofEpochMilli(epochMs).atZone(zoneId).toLocalDateTime()

    @Test
    fun testRelativeTomorrowAndTime() {
        val result = parser.parse("завтра в 11:00 к врачу", fixedNow)
        assertEquals("К врачу", result.title)
        assertEquals(LocalDateTime.of(2026, 12, 17, 11, 0), toLocalDateTime(result.startEpochMs))
        assertEquals(result.startEpochMs, result.endEpochMs)
        assertTrue(result.isStrictlyInFuture)
        assertFalse(result.hasAmbiguity)
    }

    @Test
    fun testDayAfterTomorrowAndToday() {
        val afterTomorrow = parser.parse("послезавтра в 14 часов 30 минут совещание", fixedNow)
        assertEquals("Совещание", afterTomorrow.title)
        assertEquals(LocalDateTime.of(2026, 12, 18, 14, 30), toLocalDateTime(afterTomorrow.startEpochMs))

        val today = parser.parse("сегодня в 6 вечера тренировка", fixedNow)
        assertEquals("Тренировка", today.title)
        assertEquals(LocalDateTime.of(2026, 12, 16, 18, 0), toLocalDateTime(today.startEpochMs))
    }

    @Test
    fun testRelativeIntervalsMinutesHoursHalfHour() {
        val in40Min = parser.parse("через 40 минут выключить духовку", fixedNow)
        assertEquals("Выключить духовку", in40Min.title)
        assertEquals(LocalDateTime.of(2026, 12, 16, 10, 40), toLocalDateTime(in40Min.startEpochMs))
        assertTrue(in40Min.isStrictlyInFuture)

        val in2Hours = parser.parse("напомни через 2 часа позвонить маме", fixedNow)
        assertEquals("Позвонить маме", in2Hours.title)
        assertEquals(LocalDateTime.of(2026, 12, 16, 12, 0), toLocalDateTime(in2Hours.startEpochMs))

        val halfHour = parser.parse("через полчаса проверить почту", fixedNow)
        assertEquals("Проверить почту", halfHour.title)
        assertEquals(LocalDateTime.of(2026, 12, 16, 10, 30), toLocalDateTime(halfHour.startEpochMs))
    }

    @Test
    fun testWeekdaysAndNearestWeekday() {
        // Сегодня среда 16.12.2026 10:00. "в среду в 15:00" -> сегодня, т.к. 15:00 ещё не наступило
        val sameDayFuture = parser.parse("в среду в 15:00 отчёт", fixedNow)
        assertEquals(LocalDateTime.of(2026, 12, 16, 15, 0), toLocalDateTime(sameDayFuture.startEpochMs))

        // "в среду в 9 утра" -> время уже прошло, должно перенести на +7 дней (23.12.2026)
        val sameDayPast = parser.parse("в среду в 9 утра планерка", fixedNow)
        assertEquals(LocalDateTime.of(2026, 12, 23, 9, 0), toLocalDateTime(sameDayPast.startEpochMs))

        // "ближайшая пятница" -> минимум +7 дней (25.12.2026, а не 18.12.2026)
        val nearestFriday = parser.parse("ближайшая пятница в 12:00 обед", fixedNow)
        assertEquals(LocalDateTime.of(2026, 12, 25, 12, 0), toLocalDateTime(nearestFriday.startEpochMs))
    }

    @Test
    fun testConcreteDatesAndInvalidDateAmbiguity() {
        val validDate = parser.parse("28 ноября в 11 00 конференция", fixedNow)
        assertEquals("Конференция", validDate.title)
        assertEquals(LocalDateTime.of(2027, 11, 28, 11, 0), toLocalDateTime(validDate.startEpochMs))
        assertFalse(validDate.hasAmbiguity)

        val explicitYear = parser.parse("25 декабря 2026 в полдень праздник", fixedNow)
        assertEquals("Праздник", explicitYear.title)
        assertEquals(LocalDateTime.of(2026, 12, 25, 12, 0), toLocalDateTime(explicitYear.startEpochMs))

        // Некорректная дата 21,21,2026 должна помечаться как неоднозначность
        val invalidDate = parser.parse("21,21,2026 в 11:00 встреча", fixedNow)
        assertTrue(invalidDate.hasAmbiguity)
        assertTrue(invalidDate.dateHighlighted)
        assertFalse(invalidDate.isStrictlyInFuture)
    }

    @Test
    fun testDurationTimeRange() {
        val rangeResult = parser.parse("завтра с 7 до 9 работа", fixedNow)
        assertEquals("Работа", rangeResult.title)
        assertEquals(LocalDateTime.of(2026, 12, 17, 7, 0), toLocalDateTime(rangeResult.startEpochMs))
        assertEquals(LocalDateTime.of(2026, 12, 17, 9, 0), toLocalDateTime(rangeResult.endEpochMs))
        assertTrue(rangeResult.isStrictlyInFuture)
    }

    @Test
    fun testRecurringWeeklySeriesAndRenewalReminder() {
        val recurring = parser.parse("каждую пятницу в 18:00 созвон", fixedNow)
        assertEquals("Созвон", recurring.title)
        assertTrue(recurring.isRecurringWeekly)
        assertEquals(DayOfWeek.FRIDAY, recurring.recurringDayOfWeek)
        // Первая пятница после среды 16.12.2026 -> 18.12.2026, далее 25.12, 01.01, 08.01, 15.01
        assertTrue(recurring.occurrences.size >= 4)
        assertEquals(
            LocalDateTime.of(2026, 12, 18, 18, 0),
            toLocalDateTime(recurring.occurrences.first().first)
        )
        assertNotNull(recurring.renewalReminderStartEpochMs)
        assertEquals(recurring.occurrences.last().first, recurring.renewalReminderStartEpochMs)
    }

    @Test
    fun testUnsupportedConstructsMidnightAndWordNumbers() {
        val midnight = parser.parse("завтра в полночь запустить бэкап", fixedNow)
        assertTrue(midnight.hasAmbiguity)
        assertTrue(midnight.timeHighlighted)
        assertFalse(midnight.isStrictlyInFuture)

        val wordNumber = parser.parse("завтра в одиннадцать встреча", fixedNow)
        assertTrue(wordNumber.hasAmbiguity)
        assertTrue(wordNumber.timeHighlighted)
        assertFalse(wordNumber.isStrictlyInFuture)
    }

    @Test
    fun testStrictFutureFiveMinuteThresholdAndDefaults() {
        // Через 3 минуты (< 5 мин) -> требуется экран подтверждения
        val tooClose = parser.parse("через 3 минуты проверить чайник", fixedNow)
        assertFalse(tooClose.isStrictlyInFuture)
        assertTrue(tooClose.hasAmbiguity)

        // Без даты и времени -> сегодня + ближайшее целое (+1 час), но помечается для подтверждения
        val noDateTime = parser.parse("запиши купить молоко", fixedNow)
        assertEquals("Купить молоко", noDateTime.title)
        assertEquals(LocalDateTime.of(2026, 12, 16, 11, 0), toLocalDateTime(noDateTime.startEpochMs))
        assertTrue(noDateTime.timeHighlighted)
    }
}
