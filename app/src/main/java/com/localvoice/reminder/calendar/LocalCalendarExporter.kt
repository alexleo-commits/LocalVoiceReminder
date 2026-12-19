package com.localvoice.reminder.calendar

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.provider.CalendarContract
import android.util.Log
import androidx.core.content.ContextCompat
import com.localvoice.reminder.data.ReminderEntity
import java.util.TimeZone

/**
 * Экспорт и обновление событий в локальном календаре Samsung / Android без облачной синхронизации.
 */
class LocalCalendarExporter(private val context: Context) {

    companion object {
        private const val TAG = "LocalCalendarExporter"
        private const val LOCAL_CALENDAR_NAME = "Local Voice Calendar"
        private const val LOCAL_ACCOUNT_NAME = "Local Voice Offline"
    }

    fun hasCalendarPermissions(): Boolean {
        val readGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED
        val writeGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED
        return readGranted && writeGranted
    }

    /**
     * Записывает новое событие в локальный календарь или обновляет существующее,
     * если reminder.calendarEventId != null.
     * Возвращает ID события в CalendarContract или null при ошибке.
     */
    fun exportOrUpdateReminder(reminder: ReminderEntity): Long? {
        if (!hasCalendarPermissions()) {
            Log.w(TAG, "Calendar permissions not granted")
            return null
        }

        val calendarId = findOrCreateLocalCalendarId() ?: run {
            Log.e(TAG, "Could not find or create local calendar")
            return null
        }

        val timeZoneId = TimeZone.getDefault().id
        val dtStart = reminder.startEpochMs
        val dtEnd = if (reminder.endEpochMs >= reminder.startEpochMs) {
            reminder.endEpochMs
        } else {
            reminder.startEpochMs
        }

        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendarId)
            put(CalendarContract.Events.TITLE, reminder.title)
            put(CalendarContract.Events.DTSTART, dtStart)
            put(CalendarContract.Events.DTEND, dtEnd)
            put(CalendarContract.Events.EVENT_TIMEZONE, timeZoneId)
            put(CalendarContract.Events.HAS_ALARM, 1)
        }

        return try {
            val existingEventId = reminder.calendarEventId
            if (existingEventId != null && eventExists(existingEventId)) {
                val updateUri = ContentUris.withAppendedId(
                    CalendarContract.Events.CONTENT_URI,
                    existingEventId
                )
                context.contentResolver.update(updateUri, values, null, null)
                syncEventReminder(existingEventId, reminder.reminderMinutes)
                Log.i(TAG, "Updated existing calendar event id=$existingEventId")
                existingEventId
            } else {
                val insertedUri = context.contentResolver.insert(
                    CalendarContract.Events.CONTENT_URI,
                    values
                ) ?: return null
                val newEventId = ContentUris.parseId(insertedUri)
                syncEventReminder(newEventId, reminder.reminderMinutes)
                Log.i(TAG, "Inserted new calendar event id=$newEventId")
                newEventId
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to export/update event in CalendarContract", e)
            null
        }
    }

    private fun eventExists(eventId: Long): Boolean {
        val projection = arrayOf(CalendarContract.Events._ID)
        val selection = "${CalendarContract.Events._ID} = ? AND ${CalendarContract.Events.DELETED} = 0"
        val args = arrayOf(eventId.toString())
        context.contentResolver.query(
            CalendarContract.Events.CONTENT_URI,
            projection,
            selection,
            args,
            null
        )?.use { cursor ->
            return cursor.moveToFirst()
        }
        return false
    }

    private fun syncEventReminder(eventId: Long, reminderMinutes: Int) {
        // Удаляем старые напоминания события, чтобы не дублировать при обновлении
        context.contentResolver.delete(
            CalendarContract.Reminders.CONTENT_URI,
            "${CalendarContract.Reminders.EVENT_ID} = ?",
            arrayOf(eventId.toString())
        )

        val reminderValues = ContentValues().apply {
            put(CalendarContract.Reminders.EVENT_ID, eventId)
            put(CalendarContract.Reminders.MINUTES, reminderMinutes.coerceAtLeast(0))
            put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
        }
        context.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, reminderValues)
    }

    /**
     * Ищет локальный календарь (ACCOUNT_TYPE_LOCAL или «Мой календарь» на Samsung).
     * Если не найден — создаёт локальный календарь "Local Voice Calendar".
     */
    private fun findOrCreateLocalCalendarId(): Long? {
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.NAME
        )

        // 1. Поиск локального календаря Samsung / Android
        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            null,
            null,
            null
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(CalendarContract.Calendars._ID)
            val accTypeIdx = cursor.getColumnIndexOrThrow(CalendarContract.Calendars.ACCOUNT_TYPE)
            val dispNameIdx = cursor.getColumnIndexOrThrow(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME)

            var samsungMyCalendarId: Long? = null
            var anyLocalCalendarId: Long? = null

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIdx)
                val accType = cursor.getString(accTypeIdx) ?: ""
                val displayName = cursor.getString(dispNameIdx) ?: ""

                if (accType == CalendarContract.ACCOUNT_TYPE_LOCAL) {
                    if (displayName.equals("Мой календарь", ignoreCase = true) ||
                        displayName.equals("My calendar", ignoreCase = true) ||
                        displayName.equals(LOCAL_CALENDAR_NAME, ignoreCase = true)
                    ) {
                        samsungMyCalendarId = id
                    } else if (anyLocalCalendarId == null) {
                        anyLocalCalendarId = id
                    }
                }
            }

            if (samsungMyCalendarId != null) return samsungMyCalendarId
            if (anyLocalCalendarId != null) return anyLocalCalendarId
        }

        // 2. Если локальных календарей нет — создаём свой через sync adapter URI
        return createLocalCalendar()
    }

    private fun createLocalCalendar(): Long? {
        val syncUri: Uri = CalendarContract.Calendars.CONTENT_URI.buildUpon()
            .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, LOCAL_ACCOUNT_NAME)
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            .build()

        val values = ContentValues().apply {
            put(CalendarContract.Calendars.ACCOUNT_NAME, LOCAL_ACCOUNT_NAME)
            put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            put(CalendarContract.Calendars.NAME, LOCAL_CALENDAR_NAME)
            put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, LOCAL_CALENDAR_NAME)
            put(CalendarContract.Calendars.CALENDAR_COLOR, Color.parseColor("#1976D2"))
            put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
            put(CalendarContract.Calendars.OWNER_ACCOUNT, LOCAL_ACCOUNT_NAME)
            put(CalendarContract.Calendars.CALENDAR_TIME_ZONE, TimeZone.getDefault().id)
            put(CalendarContract.Calendars.SYNC_EVENTS, 1)
            put(CalendarContract.Calendars.VISIBLE, 1)
        }

        return try {
            val uri = context.contentResolver.insert(syncUri, values) ?: return null
            val id = ContentUris.parseId(uri)
            Log.i(TAG, "Created new local calendar id=$id")
            id
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create local calendar", e)
            null
        }
    }
}
