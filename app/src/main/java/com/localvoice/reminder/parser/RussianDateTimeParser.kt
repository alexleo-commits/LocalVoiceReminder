package com.localvoice.reminder.parser

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/**
 * Результат разбора русской голосовой команды на создание события / напоминания.
 */
data class ParsedReminderResult(
    val originalText: String,
    val title: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val hasAmbiguity: Boolean,
    val ambiguityReasons: List<String>,
    val isStrictlyInFuture: Boolean,
    val isRecurringWeekly: Boolean = false,
    val recurringDayOfWeek: DayOfWeek? = null,
    val occurrences: List<Pair<Long, Long>> = listOf(startEpochMs to endEpochMs),
    val renewalReminderStartEpochMs: Long? = null,
    val dateHighlighted: Boolean = false,
    val timeHighlighted: Boolean = false
)

/**
 * Детерминированный локальный парсер русской речи для дат, времени, диапазонов и повторений.
 * Не использует нейросети и внешние библиотеки.
 */
class RussianDateTimeParser(
    private val zoneId: ZoneId = ZoneId.systemDefault()
) {

    companion object {
        // Порог "строго в будущем": >= now + 5 минут
        const val STRICT_FUTURE_THRESHOLD_MS = 5 * 60 * 1000L

        private val MONTHS_GENITIVE = mapOf(
            "января" to 1, "январь" to 1,
            "февраля" to 2, "февраль" to 2,
            "марта" to 3, "март" to 3,
            "апреля" to 4, "апрель" to 4,
            "мая" to 5, "май" to 5,
            "июня" to 6, "июнь" to 6,
            "июля" to 7, "июль" to 7,
            "августа" to 8, "август" to 8,
            "сентября" to 9, "сентябрь" to 9,
            "октября" to 10, "октябрь" to 10,
            "ноября" to 11, "ноябрь" to 11,
            "декабря" to 12, "декабрь" to 12
        )

        private val WEEKDAYS_MAP = mapOf(
            "понедельник" to DayOfWeek.MONDAY,
            "понедельника" to DayOfWeek.MONDAY,
            "вторник" to DayOfWeek.TUESDAY,
            "вторника" to DayOfWeek.TUESDAY,
            "среду" to DayOfWeek.WEDNESDAY,
            "среда" to DayOfWeek.WEDNESDAY,
            "четверг" to DayOfWeek.THURSDAY,
            "четверга" to DayOfWeek.THURSDAY,
            "пятницу" to DayOfWeek.FRIDAY,
            "пятница" to DayOfWeek.FRIDAY,
            "субботу" to DayOfWeek.SATURDAY,
            "суббота" to DayOfWeek.SATURDAY,
            "воскресенье" to DayOfWeek.SUNDAY,
            "воскресенья" to DayOfWeek.SUNDAY
        )

        // Явно неподдерживаемые в v1 числительные словами
        private val UNSUPPORTED_WORD_NUMBERS_REGEX = Regex(
            "(?iu)(?:^|\s)(?:в|во|через|с|до)?\s*(?:один|одна|одну|два|две|три|четыре|пять|шесть|семь|восемь|девять|десять|одиннадцать|двенадцать|тринадцать|четырнадцать|пятнадцать|шестнадцать|семнадцать|восемнадцать|девятнадцать|двадцать|тридцать|сорок|пятьдесят)(?:\s+(?:минут[уы]?|час(?:а|ов)?|утра|вечера|дня|ночи))?(?=$|[\s,.!?])"
        )
    }

    fun parse(rawInput: String, nowDateTime: LocalDateTime = LocalDateTime.now(zoneId)): ParsedReminderResult {
        val cleanedInput = rawInput.trim()
        val working = StringBuilder(cleanedInput)

        val ambiguities = mutableListOf<String>()
        var dateHighlighted = false
        var timeHighlighted = false

        var parsedDate: LocalDate? = null
        var parsedStartTime: LocalTime? = null
        var parsedEndTime: LocalTime? = null

        var isRelativeInterval = false
        var relativeTargetDateTime: LocalDateTime? = null

        var targetWeekday: DayOfWeek? = null
        var isNearestNextWeekday = false
        var isRecurringWeekly = false

        // 1. Проверка явно неподдерживаемых в v1 конструкций ("полночь", числительные словами)
        val midnightRegex = Regex("(?iu)(?:^|\s)(?:в\s+)?полночь(?=$|[\s,.!?])")
        if (midnightRegex.containsMatchIn(working)) {
            ambiguities.add("Слово «полночь» не поддерживается в v1 (укажите точное время)")
            timeHighlighted = true
            removeMatches(working, midnightRegex)
        }

        if (UNSUPPORTED_WORD_NUMBERS_REGEX.containsMatchIn(working)) {
            ambiguities.add("Числительные словами не поддерживаются в v1 (укажите цифрами)")
            timeHighlighted = true
        }

        // 2. Повторяющиеся шаблоны: "каждый понедельник / каждую пятницу / каждое воскресенье"
        val recurringWeekdayRegex = Regex(
            "(?iu)(?:^|\s)кажд(?:ый|ую|ое|ые)\s+(понедельник|вторник|среду|среда|четверг|пятницу|пятница|субботу|суббота|воскресенье)(?=$|[\s,.!?])"
        )
        recurringWeekdayRegex.find(working)?.let { match ->
            val dayStr = match.groupValues[1].lowercase()
            val dow = WEEKDAYS_MAP[dayStr]
            if (dow != null) {
                isRecurringWeekly = true
                targetWeekday = dow
                removeRange(working, match.range)
            }
        }

        // 3. Относительные интервалы: "через полчаса", "через N минут/минуту/минуты", "через N час/часа/часов"
        val halfHourRegex = Regex("(?iu)(?:^|\s)через\s+полчаса(?=$|[\s,.!?])")
        halfHourRegex.find(working)?.let { match ->
            isRelativeInterval = true
            relativeTargetDateTime = nowDateTime.plusMinutes(30)
            removeRange(working, match.range)
        }

        if (!isRelativeInterval) {
            val relMinutesRegex = Regex("(?iu)(?:^|\s)через\s+(\d{1,4})\s+минут[уы]?(?=$|[\s,.!?])")
            relMinutesRegex.find(working)?.let { match ->
                val mins = match.groupValues[1].toLongOrNull() ?: 0L
                isRelativeInterval = true
                relativeTargetDateTime = nowDateTime.plusMinutes(mins)
                removeRange(working, match.range)
            }
        }

        if (!isRelativeInterval) {
            val relHoursRegex = Regex("(?iu)(?:^|\s)через\s+(\d{1,3})\s+час(?:а|ов)?(?=$|[\s,.!?])")
            relHoursRegex.find(working)?.let { match ->
                val hours = match.groupValues[1].toLongOrNull() ?: 0L
                isRelativeInterval = true
                relativeTargetDateTime = nowDateTime.plusHours(hours)
                removeRange(working, match.range)
            }
        }

        // 4. Относительные дни: "послезавтра", "завтра", "сегодня"
        if (parsedDate == null && !isRelativeInterval) {
            val afterTomorrowRegex = Regex("(?iu)(?:^|\s)послезавтра(?=$|[\s,.!?])")
            afterTomorrowRegex.find(working)?.let { match ->
                parsedDate = nowDateTime.toLocalDate().plusDays(2)
                removeRange(working, match.range)
            }
        }
        if (parsedDate == null && !isRelativeInterval) {
            val tomorrowRegex = Regex("(?iu)(?:^|\s)завтра(?=$|[\s,.!?])")
            tomorrowRegex.find(working)?.let { match ->
                parsedDate = nowDateTime.toLocalDate().plusDays(1)
                removeRange(working, match.range)
            }
        }
        if (parsedDate == null && !isRelativeInterval) {
            val todayRegex = Regex("(?iu)(?:^|\s)сегодня(?=$|[\s,.!?])")
            todayRegex.find(working)?.let { match ->
                parsedDate = nowDateTime.toLocalDate()
                removeRange(working, match.range)
            }
        }

        // 5. Дни недели: "ближайшая/ближайший/ближайшее [день недели]" (минимум +7 дней)
        // и "в/во [день недели]"
        if (parsedDate == null && targetWeekday == null && !isRelativeInterval) {
            val nearestWeekdayRegex = Regex(
                "(?iu)(?:^|\s)(?:в\s+)?ближайш(?:ий|ая|ее|ую)\s+(понедельник|вторник|среду|среда|четверг|пятницу|пятница|субботу|суббота|воскресенье)(?=$|[\s,.!?])"
            )
            nearestWeekdayRegex.find(working)?.let { match ->
                val dayStr = match.groupValues[1].lowercase()
                val dow = WEEKDAYS_MAP[dayStr]
                if (dow != null) {
                    targetWeekday = dow
                    isNearestNextWeekday = true
                    removeRange(working, match.range)
                }
            }
        }

        if (parsedDate == null && targetWeekday == null && !isRelativeInterval) {
            val inWeekdayRegex = Regex(
                "(?iu)(?:^|\s)в(?:о)?\s+(понедельник|вторник|среду|среда|четверг|пятницу|пятница|субботу|суббота|воскресенье)(?=$|[\s,.!?])"
            )
            inWeekdayRegex.find(working)?.let { match ->
                val dayStr = match.groupValues[1].lowercase()
                val dow = WEEKDAYS_MAP[dayStr]
                if (dow != null) {
                    targetWeekday = dow
                    isNearestNextWeekday = false
                    removeRange(working, match.range)
                }
            }
        }

        // 6. Конкретные даты:
        // 6а) Формат с запятыми/точками/слэшами: "15.12", "15.12.2026", "21,21,2026"
        if (parsedDate == null && !isRelativeInterval) {
            val numericDateRegex = Regex(
                "(?iu)(?:^|\s)(\d{1,2})[.,/](\d{1,2})(?:[.,/](\d{2,4}))?(?=$|[\s,.!?])"
            )
            numericDateRegex.find(working)?.let { match ->
                val day = match.groupValues[1].toIntOrNull() ?: -1
                val month = match.groupValues[2].toIntOrNull() ?: -1
                val yearRaw = match.groupValues[3]
                val year = when {
                    yearRaw.isEmpty() -> nowDateTime.year
                    yearRaw.length == 2 -> 2000 + (yearRaw.toIntOrNull() ?: 0)
                    else -> yearRaw.toIntOrNull() ?: nowDateTime.year
                }
                removeRange(working, match.range)

                val validated = tryCreateValidDate(year, month, day)
                if (validated != null) {
                    // Если год не был указан явно и дата уже прошла в текущем году — берём следующий год
                    parsedDate = if (yearRaw.isEmpty() && validated.isBefore(nowDateTime.toLocalDate())) {
                        tryCreateValidDate(year + 1, month, day) ?: validated
                    } else {
                        validated
                    }
                } else {
                    ambiguities.add("Некорректная календарная дата: ${match.value.trim()}")
                    dateHighlighted = true
                }
            }
        }

        // 6б) Словесный месяц: "28 ноября", "5 декабря 2026"
        if (parsedDate == null && !isRelativeInterval) {
            val monthNamesPattern = MONTHS_GENITIVE.keys.joinToString("|")
            val textMonthRegex = Regex(
                "(?iu)(?:^|\s)(\d{1,2})\s+($monthNamesPattern)(?:\s+(\d{4})(?:\s*г(?:ода|\.)?)?)?(?=$|[\s,.!?])"
            )
            textMonthRegex.find(working)?.let { match ->
                val day = match.groupValues[1].toIntOrNull() ?: -1
                val monthName = match.groupValues[2].lowercase()
                val yearRaw = match.groupValues[3]
                val month = MONTHS_GENITIVE[monthName] ?: -1
                val year = if (yearRaw.isNotEmpty()) {
                    yearRaw.toIntOrNull() ?: nowDateTime.year
                } else {
                    nowDateTime.year
                }
                removeRange(working, match.range)

                val validated = tryCreateValidDate(year, month, day)
                if (validated != null) {
                    parsedDate = if (yearRaw.isEmpty() && validated.isBefore(nowDateTime.toLocalDate())) {
                        tryCreateValidDate(year + 1, month, day) ?: validated
                    } else {
                        validated
                    }
                } else {
                    ambiguities.add("Некорректная календарная дата: ${match.value.trim()}")
                    dateHighlighted = true
                }
            }
        }

        // 7. Диапазоны времени: "с 7 до 9", "с 07:30 до 09:15", "с 14 00 до 16 00"
        if (!isRelativeInterval) {
            val rangeTimeRegex = Regex(
                "(?iu)(?:^|\s)с\s+(\d{1,2})(?:[:.\s](\d{2}))?\s+до\s+(\d{1,2})(?:[:.\s](\d{2}))?(?=$|[\s,.!?])"
            )
            rangeTimeRegex.find(working)?.let { match ->
                val h1 = match.groupValues[1].toIntOrNull() ?: -1
                val m1 = match.groupValues[2].toIntOrNull() ?: 0
                val h2 = match.groupValues[3].toIntOrNull() ?: -1
                val m2 = match.groupValues[4].toIntOrNull() ?: 0
                removeRange(working, match.range)

                val t1 = tryCreateValidTime(h1, m1)
                val t2 = tryCreateValidTime(h2, m2)
                if (t1 != null && t2 != null) {
                    parsedStartTime = t1
                    parsedEndTime = t2
                } else {
                    ambiguities.add("Некорректный диапазон времени: ${match.value.trim()}")
                    timeHighlighted = true
                }
            }
        }

        // 8. Одиночное время:
        // 8а) "в полдень" -> 12:00
        if (parsedStartTime == null && !isRelativeInterval) {
            val noonRegex = Regex("(?iu)(?:^|\s)(?:в\s+)?полдень(?=$|[\s,.!?])")
            noonRegex.find(working)?.let { match ->
                parsedStartTime = LocalTime.of(12, 0)
                removeRange(working, match.range)
            }
        }

        // 8б) "в 14 часов 30 минут", "в 14 часов"
        if (parsedStartTime == null && !isRelativeInterval) {
            val verboseTimeRegex = Regex(
                "(?iu)(?:^|\s)(?:в(?:о)?\s+)?(\d{1,2})\s+час(?:а|ов)?(?:\s+(\d{1,2})\s+минут[уы]?)?(?=$|[\s,.!?])"
            )
            verboseTimeRegex.find(working)?.let { match ->
                val h = match.groupValues[1].toIntOrNull() ?: -1
                val m = match.groupValues[2].toIntOrNull() ?: 0
                removeRange(working, match.range)
                val t = tryCreateValidTime(h, m)
                if (t != null) {
                    parsedStartTime = t
                } else {
                    ambiguities.add("Некорректное время: ${match.value.trim()}")
                    timeHighlighted = true
                }
            }
        }

        // 8в) "в 9 утра", "в 6 вечера", "в 2 дня", "в 3 ночи"
        if (parsedStartTime == null && !isRelativeInterval) {
            val dayPartTimeRegex = Regex(
                "(?iu)(?:^|\s)(?:в(?:о)?\s+)?(\d{1,2})(?:[:.\s](\d{2}))?\s+(утра|вечера|дня|ночи)(?=$|[\s,.!?])"
            )
            dayPartTimeRegex.find(working)?.let { match ->
                val rawH = match.groupValues[1].toIntOrNull() ?: -1
                val m = match.groupValues[2].toIntOrNull() ?: 0
                val part = match.groupValues[3].lowercase()
                removeRange(working, match.range)

                val adjustedH = adjustHourForDayPart(rawH, part)
                val t = tryCreateValidTime(adjustedH, m)
                if (t != null) {
                    parsedStartTime = t
                } else {
                    ambiguities.add("Некорректное время: ${match.value.trim()}")
                    timeHighlighted = true
                }
            }
        }

        // 8г) "в 11:00", "в 11.00", "в 11 00", "в 9"
        if (parsedStartTime == null && !isRelativeInterval) {
            val standardTimeRegex = Regex(
                "(?iu)(?:^|\s)в(?:о)?\s+(\d{1,2})(?:[:.\s](\d{2}))?(?=$|[\s,.!?])"
            )
            standardTimeRegex.find(working)?.let { match ->
                val h = match.groupValues[1].toIntOrNull() ?: -1
                val m = match.groupValues[2].toIntOrNull() ?: 0
                removeRange(working, match.range)
                val t = tryCreateValidTime(h, m)
                if (t != null) {
                    parsedStartTime = t
                } else {
                    ambiguities.add("Некорректное время: ${match.value.trim()}")
                    timeHighlighted = true
                }
            }
        }

        // 9. Сборка финальных даты и времени с учётом правил по умолчанию
        val finalStartDateTime: LocalDateTime
        val finalEndDateTime: LocalDateTime

        if (isRelativeInterval && relativeTargetDateTime != null) {
            finalStartDateTime = relativeTargetDateTime!!.withSecond(0).withNano(0)
            finalEndDateTime = finalStartDateTime
        } else {
            // Если время не указано — ближайшее целое время (+1 час)
            val resolvedTime = parsedStartTime ?: run {
                ambiguities.add("Время не указано явно, предложено ближайшее целое (+1 час)")
                timeHighlighted = true
                nowDateTime.plusHours(1).withMinute(0).withSecond(0).withNano(0).toLocalTime()
            }

            // Разрешение дня недели, если он был указан
            val resolvedDate = when {
                parsedDate != null -> parsedDate!!
                targetWeekday != null -> resolveWeekdayDate(
                    now = nowDateTime,
                    targetDay = targetWeekday!!,
                    targetTime = resolvedTime,
                    forceNextWeek = isNearestNextWeekday
                )
                else -> {
                    // Если дата не указана — текущая дата
                    nowDateTime.toLocalDate()
                }
            }

            finalStartDateTime = LocalDateTime.of(resolvedDate, resolvedTime).withSecond(0).withNano(0)

            // Длительность: если задан диапазон, endTime; если endTime <= startTime, перенос на след. день
            finalEndDateTime = if (parsedEndTime != null) {
                val endCandidate = LocalDateTime.of(resolvedDate, parsedEndTime!!).withSecond(0).withNano(0)
                if (!endCandidate.isAfter(finalStartDateTime)) {
                    endCandidate.plusDays(1)
                } else {
                    endCandidate
                }
            } else {
                // Точечное напоминание: endEpochMs == startEpochMs
                finalStartDateTime
            }
        }

        val nowEpochMs = nowDateTime.atZone(zoneId).toInstant().toEpochMilli()
        val startEpochMs = finalStartDateTime.atZone(zoneId).toInstant().toEpochMilli()
        val endEpochMs = finalEndDateTime.atZone(zoneId).toInstant().toEpochMilli()

        // Проверка на прошлое или слишком близкое время (< now + 5 минут)
        if (startEpochMs < nowEpochMs) {
            ambiguities.add("Указанное время уже прошло")
            timeHighlighted = true
        } else if (startEpochMs < nowEpochMs + STRICT_FUTURE_THRESHOLD_MS) {
            ambiguities.add("Событие ближе чем через 5 минут — требуется подтверждение")
            timeHighlighted = true
        }

        // Генерация серии на 1 месяц вперёд для повторяющихся событий ("каждую пятницу в 18:00")
        val occurrencesList = mutableListOf<Pair<Long, Long>>()
        var renewalReminderMs: Long? = null

        if (isRecurringWeekly && targetWeekday != null) {
            val durationMs = (endEpochMs - startEpochMs).coerceAtLeast(0L)
            val limitDateTime = finalStartDateTime.plusMonths(1)
            var cursor = finalStartDateTime
            while (!cursor.isAfter(limitDateTime)) {
                val occStart = cursor.atZone(zoneId).toInstant().toEpochMilli()
                occurrencesList.add(occStart to (occStart + durationMs))
                cursor = cursor.plusWeeks(1)
            }
            if (occurrencesList.isNotEmpty()) {
                // В день последнего события серии создаётся отдельное напоминание о продлении
                renewalReminderMs = occurrencesList.last().first
            }
        } else {
            occurrencesList.add(startEpochMs to endEpochMs)
        }

        val cleanedTitle = cleanCommandTitle(working.toString(), cleanedInput)

        val isStrictlyFuture = (startEpochMs >= nowEpochMs + STRICT_FUTURE_THRESHOLD_MS) && ambiguities.isEmpty()

        return ParsedReminderResult(
            originalText = cleanedInput,
            title = cleanedTitle,
            startEpochMs = startEpochMs,
            endEpochMs = endEpochMs,
            hasAmbiguity = ambiguities.isNotEmpty(),
            ambiguityReasons = ambiguities,
            isStrictlyInFuture = isStrictlyFuture,
            isRecurringWeekly = isRecurringWeekly,
            recurringDayOfWeek = targetWeekday,
            occurrences = occurrencesList,
            renewalReminderStartEpochMs = renewalReminderMs,
            dateHighlighted = dateHighlighted,
            timeHighlighted = timeHighlighted
        )
    }

    /**
     * Вычисляет дату для дня недели:
     * - "в [день недели]": ближайший такой день в будущем (если сегодня тот же день и время ещё не наступило — сегодня;
     *   если указанное время уже прошло — +7 дней).
     * - "ближайшая [день недели]": всегда следующий такой день (минимум +7 дней от ближайшего совпадения / от сегодня).
     */
    private fun resolveWeekdayDate(
        now: LocalDateTime,
        targetDay: DayOfWeek,
        targetTime: LocalTime,
        forceNextWeek: Boolean
    ): LocalDate {
        val today = now.toLocalDate()
        val sameOrNext = today.with(TemporalAdjusters.nextOrSame(targetDay))

        if (forceNextWeek) {
            // "ближайшая пятница" -> минимум +7 дней от текущего момента
            val candidate = if (sameOrNext.isEqual(today)) today.plusWeeks(1) else sameOrNext
            return if (java.time.temporal.ChronoUnit.DAYS.between(today, candidate) < 7) {
                candidate.plusWeeks(1)
            } else {
                candidate
            }
        }

        // Обычное "в пятницу"
        return if (sameOrNext.isEqual(today)) {
            if (targetTime.isAfter(now.toLocalTime())) {
                today
            } else {
                today.plusWeeks(1)
            }
        } else {
            sameOrNext
        }
    }

    private fun adjustHourForDayPart(hour: Int, part: String): Int {
        if (hour !in 0..23) return -1
        return when (part) {
            "утра" -> if (hour == 12) 0 else hour
            "дня" -> if (hour in 1..11) hour + 12 else hour
            "вечера" -> if (hour in 1..11) hour + 12 else hour
            "ночи" -> if (hour == 12) 0 else hour
            else -> hour
        }
    }

    private fun tryCreateValidDate(year: Int, month: Int, day: Int): LocalDate? {
        return try {
            if (year !in 1970..2100) return null
            LocalDate.of(year, month, day)
        } catch (_: Exception) {
            null
        }
    }

    private fun tryCreateValidTime(hour: Int, minute: Int): LocalTime? {
        return try {
            LocalTime.of(hour, minute)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Убирает явные служебные команды ("напомни", "создай событие", "запиши", "поставь напоминание"),
     * лишнюю пунктуацию по краям и приводит первую букву к верхнему регистру.
     */
    private fun cleanCommandTitle(remainder: String, fallbackOriginal: String): String {
        var text = remainder
            .replace(Regex("\s+"), " ")
            .trim()
            .trim(',', '.', ';', ':', '-', '—')
            .trim()

        val commandPrefixes = listOf(
            Regex("(?iu)^поставь\s+напоминание(?:\s+(?:о\s+том\s+что|что|про|о))?\s*"),
            Regex("(?iu)^создай\s+(?:событие|напоминание|задачу)(?:\s+(?:на|про))?\s*"),
            Regex("(?iu)^запиши(?:\s+(?:событие|напоминание|меня))?\s*"),
            Regex("(?iu)^напомни(?:\s+мне)?(?:\s+(?:о\s+том\s+что|что|про|о|об))?\s*"),
            Regex("(?iu)^напомнить(?:\s+мне)?(?:\s+(?:о\s+том\s+что|что|про|о|об))?\s*")
        )

        var changed: Boolean
        do {
            changed = false
            for (prefix in commandPrefixes) {
                val updated = text.replaceFirst(prefix, "").trim()
                if (updated != text) {
                    text = updated
                    changed = true
                }
            }
        } while (changed)

        text = text.trim(',', '.', ';', ':', '-', '—').trim()
        if (text.isEmpty()) {
            text = fallbackOriginal.trim()
        }
        return text.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase() else ch.toString()
        }
    }

    private fun removeRange(sb: StringBuilder, range: IntRange) {
        val start = range.first.coerceIn(0, sb.length)
        val end = (range.last + 1).coerceIn(start, sb.length)
        sb.replace(start, end, " ")
    }

    private fun removeMatches(sb: StringBuilder, regex: Regex) {
        val replaced = regex.replace(sb.toString(), " ")
        sb.clear()
        sb.append(replaced)
    }
}
