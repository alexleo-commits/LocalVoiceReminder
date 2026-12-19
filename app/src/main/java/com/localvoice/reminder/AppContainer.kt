package com.localvoice.reminder

import android.content.Context
import android.content.SharedPreferences
import com.localvoice.reminder.alarm.ReminderScheduler
import com.localvoice.reminder.audio.AudioRecorder16k
import com.localvoice.reminder.audio.SilenceTimeoutMode
import com.localvoice.reminder.calendar.LocalCalendarExporter
import com.localvoice.reminder.data.ReminderDatabase
import com.localvoice.reminder.data.ReminderEntity
import com.localvoice.reminder.data.ReminderStatus
import com.localvoice.reminder.model.ModelDownloader
import com.localvoice.reminder.nativebridge.WhisperEngine
import com.localvoice.reminder.parser.ParsedReminderResult
import com.localvoice.reminder.parser.RussianDateTimeParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Ручной контейнер зависимостей (без Hilt/Dagger) и единый репозиторий операций приложения.
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    private val appPrefs: SharedPreferences =
        appContext.getSharedPreferences("local_voice_app_settings", Context.MODE_PRIVATE)

    val database: ReminderDatabase = ReminderDatabase.getInstance(appContext)
    val reminderDao = database.reminderDao()

    val whisperEngine: WhisperEngine = WhisperEngine()
    val modelDownloader: ModelDownloader = ModelDownloader(appContext, whisperEngine)
    val audioRecorder: AudioRecorder16k = AudioRecorder16k()
    val parser: RussianDateTimeParser = RussianDateTimeParser()
    val reminderScheduler: ReminderScheduler = ReminderScheduler(appContext)
    val calendarExporter: LocalCalendarExporter = LocalCalendarExporter(appContext)

    // Настройки приложения
    private val _duplicateToSystemCalendar = MutableStateFlow(
        appPrefs.getBoolean("duplicate_to_calendar", false)
    )
    val duplicateToSystemCalendar: StateFlow<Boolean> = _duplicateToSystemCalendar.asStateFlow()

    private val _silenceTimeoutMode = MutableStateFlow(
        SilenceTimeoutMode.fromSeconds(appPrefs.getInt("silence_timeout_seconds", 2))
    )
    val silenceTimeoutMode: StateFlow<SilenceTimeoutMode> = _silenceTimeoutMode.asStateFlow()

    // Ожидающий подтверждения результат голосового ввода (передаётся из RecordActivity в MainScreen)
    private val _pendingConfirmation = MutableStateFlow<ParsedReminderResult?>(null)
    val pendingConfirmation: StateFlow<ParsedReminderResult?> = _pendingConfirmation.asStateFlow()

    // Последнее сохранённое голосом событие (для снэкбара с кнопкой «Изменить»)
    private val _recentlySavedReminder = MutableStateFlow<ReminderEntity?>(null)
    val recentlySavedReminder: StateFlow<ReminderEntity?> = _recentlySavedReminder.asStateFlow()

    fun setDuplicateToSystemCalendar(enabled: Boolean) {
        appPrefs.edit().putBoolean("duplicate_to_calendar", enabled).apply()
        _duplicateToSystemCalendar.value = enabled
    }

    fun setSilenceTimeoutMode(mode: SilenceTimeoutMode) {
        appPrefs.edit().putInt("silence_timeout_seconds", mode.seconds).apply()
        _silenceTimeoutMode.value = mode
    }

    fun setPendingConfirmation(result: ParsedReminderResult?) {
        _pendingConfirmation.value = result
    }

    fun setRecentlySavedReminder(entity: ReminderEntity?) {
        _recentlySavedReminder.value = entity
    }

    /**
     * Сохраняет одиночное или повторяющееся событие (серию на 1 месяц + напоминание о продлении),
     * планирует точные будильники и при необходимости экспортирует в локальный календарь.
     */
    suspend fun createFromParsedResult(
        parsed: ParsedReminderResult,
        titleOverride: String = parsed.title,
        startEpochMsOverride: Long = parsed.startEpochMs,
        endEpochMsOverride: Long = parsed.endEpochMs,
        reminderMinutes: Int = 0,
        exportToCalendar: Boolean = _duplicateToSystemCalendar.value
    ): ReminderEntity {
        val durationMs = (endEpochMsOverride - startEpochMsOverride).coerceAtLeast(0L)

        // Если это серия повторяющихся событий ("каждую пятницу в 18:00") и пользователь не сдвинул дату вручную
        val instances: List<Pair<Long, Long>> = if (parsed.isRecurringWeekly && parsed.occurrences.size > 1) {
            val delta = startEpochMsOverride - parsed.startEpochMs
            parsed.occurrences.map { (occStart, _) ->
                val adjustedStart = occStart + delta
                adjustedStart to (adjustedStart + durationMs)
            }
        } else {
            listOf(startEpochMsOverride to endEpochMsOverride)
        }

        var firstSaved: ReminderEntity? = null

        for ((occStart, occEnd) in instances) {
            var entity = ReminderEntity(
                title = titleOverride,
                startEpochMs = occStart,
                endEpochMs = occEnd,
                reminderMinutes = reminderMinutes,
                status = ReminderStatus.SCHEDULED
            )
            val newId = reminderDao.insert(entity).toInt()
            entity = entity.copy(id = newId)

            reminderScheduler.scheduleExact(entity)

            if (exportToCalendar && _duplicateToSystemCalendar.value) {
                val calId = calendarExporter.exportOrUpdateReminder(entity)
                if (calId != null) {
                    entity = entity.copy(calendarEventId = calId)
                    reminderDao.update(entity)
                }
            }

            if (firstSaved == null) {
                firstSaved = entity
            }
        }

        // Отдельное напоминание в день последнего события серии о продлении на 1 месяц
        if (parsed.isRecurringWeekly && instances.size > 1) {
            val lastStart = instances.last().first
            var renewalEntity = ReminderEntity(
                title = "Продлить серию «$titleOverride» ещё на 1 месяц?",
                startEpochMs = lastStart,
                endEpochMs = lastStart,
                reminderMinutes = 0,
                status = ReminderStatus.SCHEDULED
            )
            val renewalId = reminderDao.insert(renewalEntity).toInt()
            renewalEntity = renewalEntity.copy(id = renewalId)
            reminderScheduler.scheduleExact(renewalEntity)
        }

        return firstSaved!!
    }

    /**
     * Обновляет существующее событие. Если статус SCHEDULED/POSTPONED и изменилась дата/время —
     * перепланирует точный будильник. Для DONE/CANCELLED будильник не ставится.
     */
    suspend fun updateExistingReminder(
        original: ReminderEntity,
        updated: ReminderEntity
    ): ReminderEntity {
        reminderDao.update(updated)

        if (updated.status == ReminderStatus.SCHEDULED || updated.status == ReminderStatus.POSTPONED) {
            val timeChanged = original.startEpochMs != updated.startEpochMs ||
                original.reminderMinutes != updated.reminderMinutes ||
                original.postponedUntilEpochMs != updated.postponedUntilEpochMs ||
                original.status != updated.status
            if (timeChanged) {
                reminderScheduler.cancel(updated.id)
                reminderScheduler.scheduleExact(updated)
            }
        } else {
            // DONE или CANCELLED — будильник не планируется и старый отменяется
            reminderScheduler.cancel(updated.id)
        }
        return updated
    }

    /**
     * Ручное дублирование / обновление события в системном локальном календаре.
     * Если calendarEventId уже задан — обновляет существующую запись без дубликата.
     */
    suspend fun duplicateSingleReminderToCalendar(reminder: ReminderEntity): ReminderEntity? {
        val eventId = calendarExporter.exportOrUpdateReminder(reminder) ?: return null
        val updated = reminder.copy(calendarEventId = eventId)
        reminderDao.update(updated)
        return updated
    }

    suspend fun deleteReminder(reminder: ReminderEntity) {
        reminderScheduler.cancel(reminder.id)
        reminderDao.delete(reminder)
    }
}
