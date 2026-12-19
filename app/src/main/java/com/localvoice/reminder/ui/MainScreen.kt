package com.localvoice.reminder.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EventAvailable
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.localvoice.reminder.AppContainer
import com.localvoice.reminder.data.ReminderEntity
import com.localvoice.reminder.data.ReminderStatus
import com.localvoice.reminder.model.DownloadState
import com.localvoice.reminder.model.WhisperModelType
import com.localvoice.reminder.parser.ParsedReminderResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private enum class MainTab(val title: String) {
    UPCOMING("Предстоящие"),
    HISTORY("История")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    container: AppContainer,
    onOpenSettings: () -> Unit,
    onStartVoiceRecording: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val allReminders by container.reminderDao.observeAllReminders().collectAsState(initial = emptyList())
    val pendingConfirmation by container.pendingConfirmation.collectAsState()
    val recentlySaved by container.recentlySavedReminder.collectAsState()
    val downloadState by container.modelDownloader.downloadState.collectAsState()
    val duplicateEnabled by container.duplicateToSystemCalendar.collectAsState()

    var hasReadyModel by remember { mutableStateOf(container.modelDownloader.hasAnyReadyModel()) }
    LaunchedEffect(downloadState) {
        hasReadyModel = container.modelDownloader.hasAnyReadyModel()
    }

    // Периодический тикер для актуального определения просроченных SCHEDULED («Не сработало»)
    var currentNowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            currentNowMs = System.currentTimeMillis()
        }
    }

    // Снэкбар с кнопкой «Изменить» после мгновенного сохранения голосового события
    var editingReminder by remember { mutableStateOf<ReminderEntity?>(null) }
    LaunchedEffect(recentlySaved) {
        val saved = recentlySaved ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = "Сохранено: ${saved.title}",
            actionLabel = "Изменить",
            duration = SnackbarDuration.Long
        )
        if (result == SnackbarResult.ActionPerformed) {
            editingReminder = saved
        }
        container.setRecentlySavedReminder(null)
    }

    // Состояние календаря месяца и фильтра по выбранному дню
    var visibleMonth by remember { mutableStateOf(YearMonth.now()) }
    var selectedFilterDate by remember { mutableStateOf<LocalDate?>(null) }
    var selectedTab by remember { mutableStateOf(MainTab.UPCOMING) }

    // Диалог ручного создания (+)
    var showManualCreateDialog by remember { mutableStateOf(false) }

    // Диалог выбора действий при 2 неудачах скачивания подряд
    var showDownloadFailureDialog by remember { mutableStateOf<DownloadState.Failed?>(null) }
    var showCustomUrlPrompt by remember { mutableStateOf<WhisperModelType?>(null) }

    LaunchedEffect(downloadState) {
        val failed = downloadState as? DownloadState.Failed
        if (failed != null && failed.consecutiveFailures >= 2) {
            showDownloadFailureDialog = failed
        }
    }

    val zoneId = ZoneId.systemDefault()
    val datesWithEvents = remember(allReminders) {
        allReminders.map {
            Instant.ofEpochMilli(it.startEpochMs).atZone(zoneId).toLocalDate()
        }.toSet()
    }

    // Разделение на «Предстоящие» и «История»
    val filteredReminders = remember(allReminders, selectedTab, selectedFilterDate, currentNowMs) {
        val tabFiltered = when (selectedTab) {
            MainTab.UPCOMING -> allReminders.filter { r ->
                when (r.status) {
                    ReminderStatus.POSTPONED -> true
                    ReminderStatus.SCHEDULED -> r.startEpochMs >= currentNowMs
                    ReminderStatus.DONE, ReminderStatus.CANCELLED -> false
                }
            }
            MainTab.HISTORY -> allReminders.filter { r ->
                when (r.status) {
                    ReminderStatus.DONE, ReminderStatus.CANCELLED -> true
                    ReminderStatus.SCHEDULED -> r.startEpochMs < currentNowMs
                    ReminderStatus.POSTPONED -> false
                }
            }.sortedByDescending { it.startEpochMs }
        }

        if (selectedFilterDate != null) {
            tabFiltered.filter { r ->
                Instant.ofEpochMilli(r.startEpochMs).atZone(zoneId).toLocalDate() == selectedFilterDate
            }
        } else {
            tabFiltered
        }
    }

    // Группировка по дням (в стиле Microsoft Teams / Slack)
    val groupedByDay = remember(filteredReminders) {
        filteredReminders.groupBy { r ->
            Instant.ofEpochMilli(r.startEpochMs).atZone(zoneId).toLocalDate()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Голосовой Календарь",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "100% офлайн • Whisper JNI",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "Настройки")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Кнопка + (ручное создание)
                FloatingActionButton(
                    onClick = { showManualCreateDialog = true },
                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Создать вручную")
                }

                // Кнопка микрофона (неактивна, пока не готова хотя бы одна модель)
                FloatingActionButton(
                    onClick = {
                        if (hasReadyModel) {
                            onStartVoiceRecording()
                        } else {
                            scope.launch {
                                snackbarHostState.showSnackbar("Сначала скачайте модель Whisper")
                            }
                        }
                    },
                    containerColor = if (hasReadyModel) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                ) {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = "Голосовая запись",
                        tint = if (hasReadyModel) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Баннер первоначальной настройки, если ни одна модель не готова
            if (!hasReadyModel) {
                FirstLaunchSetupBanner(
                    downloadState = downloadState,
                    onDownloadClick = { modelType ->
                        scope.launch {
                            container.modelDownloader.downloadModel(modelType)
                            hasReadyModel = container.modelDownloader.hasAnyReadyModel()
                        }
                    },
                    onOpenSettings = onOpenSettings
                )
            }

            // Баннер предупреждения, если не выдано разрешение на точные будильники
            if (!container.reminderScheduler.canScheduleExactAlarms()) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Нет разрешения на точные будильники",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                context.startActivity(
                                    container.reminderScheduler.createExactAlarmSettingsIntent()
                                )
                            }
                        ) {
                            Text("Разрешить")
                        }
                    }
                }
            }

            // Компактный календарь месяца с точками на днях, где есть события
            CompactMonthCalendar(
                visibleMonth = visibleMonth,
                selectedDate = selectedFilterDate,
                datesWithEvents = datesWithEvents,
                onPreviousMonth = { visibleMonth = visibleMonth.minusMonths(1) },
                onNextMonth = { visibleMonth = visibleMonth.plusMonths(1) },
                onDateClick = { clickedDate ->
                    // Повторное нажатие по тому же дню снимает фильтр
                    selectedFilterDate = if (selectedFilterDate == clickedDate) null else clickedDate
                }
            )

            // Вкладки «Предстоящие» и «История»
            TabRow(selectedTabIndex = selectedTab.ordinal) {
                MainTab.entries.forEach { tab ->
                    Tab(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        text = { Text(tab.title) }
                    )
                }
            }

            // Список событий, сгруппированный по дням (референс Teams / Slack)
            if (groupedByDay.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (selectedFilterDate != null) {
                            "На выбранную дату записей нет"
                        } else if (selectedTab == MainTab.UPCOMING) {
                            "Нет предстоящих напоминаний.
Нажмите микрофон или «+» для создания."
                        } else {
                            "История пуста"
                        },
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 92.dp, top = 8.dp)
                ) {
                    groupedByDay.forEach { (date, dayItems) ->
                        item(key = "header_$date") {
                            DaySectionHeader(date = date)
                        }
                        items(dayItems, key = { it.id }) { reminder ->
                            ReminderTeamsRow(
                                reminder = reminder,
                                nowMs = currentNowMs,
                                duplicateFeatureEnabled = duplicateEnabled,
                                onEdit = { editingReminder = reminder },
                                onMarkDone = {
                                    scope.launch {
                                        container.updateExistingReminder(
                                            reminder,
                                            reminder.copy(
                                                status = ReminderStatus.DONE,
                                                postponedUntilEpochMs = null
                                            )
                                        )
                                    }
                                },
                                onDuplicateToCalendar = {
                                    scope.launch {
                                        val res = container.duplicateSingleReminderToCalendar(reminder)
                                        snackbarHostState.showSnackbar(
                                            if (res != null) {
                                                "Записано в локальный календарь"
                                            } else {
                                                "Не удалось записать в календарь (проверьте разрешения)"
                                            }
                                        )
                                    }
                                },
                                onDelete = {
                                    scope.launch {
                                        container.deleteReminder(reminder)
                                    }
                                }
                            )
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                            )
                        }
                    }
                }
            }
        }
    }

    // Экран / диалог подтверждения голосового распознавания (при неоднозначностях / прошлом / <5 мин)
    pendingConfirmation?.let { parsed ->
        VoiceConfirmationDialog(
            parsed = parsed,
            duplicateSettingEnabled = duplicateEnabled,
            onDismiss = { container.setPendingConfirmation(null) },
            onSave = { title, startMs, endMs, reminderMin, exportToCal ->
                scope.launch {
                    container.createFromParsedResult(
                        parsed = parsed,
                        titleOverride = title,
                        startEpochMsOverride = startMs,
                        endEpochMsOverride = endMs,
                        reminderMinutes = reminderMin,
                        exportToCalendar = exportToCal
                    )
                    container.setPendingConfirmation(null)
                    snackbarHostState.showSnackbar("Напоминание сохранено")
                }
            }
        )
    }

    // Диалог ручного создания (+) с возможностью додиктовать название голосом
    if (showManualCreateDialog) {
        ManualCreateOrEditDialog(
            existing = null,
            container = container,
            hasReadyModel = hasReadyModel,
            duplicateSettingEnabled = duplicateEnabled,
            onDismiss = { showManualCreateDialog = false },
            onSaveNew = { title, startMs, endMs, reminderMin, exportToCal ->
                scope.launch {
                    val syntheticParsed = ParsedReminderResult(
                        originalText = title,
                        title = title,
                        startEpochMs = startMs,
                        endEpochMs = endMs,
                        hasAmbiguity = false,
                        ambiguityReasons = emptyList(),
                        isStrictlyInFuture = true
                    )
                    container.createFromParsedResult(
                        parsed = syntheticParsed,
                        titleOverride = title,
                        startEpochMsOverride = startMs,
                        endEpochMsOverride = endMs,
                        reminderMinutes = reminderMin,
                        exportToCalendar = exportToCal
                    )
                    showManualCreateDialog = false
                    snackbarHostState.showSnackbar("Событие сохранено")
                }
            },
            onSaveEdited = { _, _ -> }
        )
    }

    // Диалог редактирования существующего события
    editingReminder?.let { target ->
        ManualCreateOrEditDialog(
            existing = target,
            container = container,
            hasReadyModel = hasReadyModel,
            duplicateSettingEnabled = duplicateEnabled,
            onDismiss = { editingReminder = null },
            onSaveNew = { _, _, _, _, _ -> },
            onSaveEdited = { updatedEntity, shouldExportCalendar ->
                scope.launch {
                    var finalEntity = container.updateExistingReminder(target, updatedEntity)
                    if (shouldExportCalendar && duplicateEnabled) {
                        val exported = container.duplicateSingleReminderToCalendar(finalEntity)
                        if (exported != null) finalEntity = exported
                    }
                    editingReminder = null
                    snackbarHostState.showSnackbar("Изменения сохранены")
                }
            }
        )
    }

    // Диалог выбора после двух неудач скачивания подряд
    showDownloadFailureDialog?.let { failedState ->
        AlertDialog(
            onDismissRequest = {
                showDownloadFailureDialog = null
                container.modelDownloader.resetErrorState()
            },
            title = { Text("Не удалось скачать модель") },
            text = {
                Text(
                    "Произошло ${failedState.consecutiveFailures} сбоя подряд: ${failedState.message}
Выберите дальнейшее действие:"
                )
            },
            confirmButton = {
                Button(onClick = {
                    val m = failedState.modelType
                    showDownloadFailureDialog = null
                    scope.launch { container.modelDownloader.downloadModel(m) }
                }) {
                    Text("Повторить")
                }
            },
            dismissButton = {
                Column {
                    TextButton(onClick = {
                        val alt = if (failedState.modelType == WhisperModelType.BASE) {
                            WhisperModelType.SMALL
                        } else {
                            WhisperModelType.BASE
                        }
                        showDownloadFailureDialog = null
                        scope.launch { container.modelDownloader.downloadModel(alt) }
                    }) {
                        Text("Выбрать другую модель")
                    }
                    TextButton(onClick = {
                        showCustomUrlPrompt = failedState.modelType
                        showDownloadFailureDialog = null
                    }) {
                        Text("Указать свой URL")
                    }
                    TextButton(onClick = {
                        showDownloadFailureDialog = null
                        onOpenSettings()
                    }) {
                        Text("Загрузить файл вручную")
                    }
                }
            }
        )
    }

    showCustomUrlPrompt?.let { modelType ->
        var urlInput by remember { mutableStateOf(container.modelDownloader.getCustomUrl()) }
        AlertDialog(
            onDismissRequest = { showCustomUrlPrompt = null },
            title = { Text("Указать свой URL модели (.bin)") },
            text = {
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text("HTTPS URL файла ggml-*.bin") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    container.modelDownloader.setCustomUrl(urlInput)
                    showCustomUrlPrompt = null
                    scope.launch {
                        container.modelDownloader.downloadModel(
                            type = WhisperModelType.CUSTOM,
                            customUrlOverride = urlInput
                        )
                    }
                }) {
                    Text("Скачать")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCustomUrlPrompt = null }) {
                    Text("Отмена")
                }
            }
        )
    }
}

@Composable
private fun FirstLaunchSetupBanner(
    downloadState: DownloadState,
    onDownloadClick: (WhisperModelType) -> Unit,
    onOpenSettings: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = "Первоначальная настройка офлайн-распознавания",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Для работы без интернета скачайте одну из локальных моделей Whisper (русский язык):",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(modifier = Modifier.height(10.dp))

            when (downloadState) {
                is DownloadState.Downloading -> {
                    Text(
                        text = "Скачивание ${downloadState.modelType.displayName}: ${downloadState.progressPercent}%",
                        style = MaterialTheme.typography.labelMedium
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { downloadState.progressPercent / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                is DownloadState.Validating -> {
                    Text(
                        text = "Проверка файла и инициализация в whisper.cpp...",
                        style = MaterialTheme.typography.labelMedium
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                else -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { onDownloadClick(WhisperModelType.BASE) },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text("Base (~142 МБ)", style = MaterialTheme.typography.labelMedium)
                        }
                        Button(
                            onClick = { onDownloadClick(WhisperModelType.SMALL) },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text("Small (~466 МБ)", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    TextButton(onClick = onOpenSettings) {
                        Text("Указать свой URL или скопировать файл вручную →")
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactMonthCalendar(
    visibleMonth: YearMonth,
    selectedDate: LocalDate?,
    datesWithEvents: Set<LocalDate>,
    onPreviousMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onDateClick: (LocalDate) -> Unit
) {
    val monthFormatter = remember {
        DateTimeFormatter.ofPattern("LLLL yyyy", Locale("ru"))
    }
    val today = LocalDate.now()

    Surface(
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onPreviousMonth, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.ChevronLeft, contentDescription = "Предыдущий месяц")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = visibleMonth.format(monthFormatter)
                            .replaceFirstChar { it.titlecase() },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (selectedDate != null) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "(фильтр: ${selectedDate.format(DateTimeFormatter.ofPattern("dd.MM"))})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                IconButton(onClick = onNextMonth, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.ChevronRight, contentDescription = "Следующий месяц")
                }
            }

            // Заголовки дней недели (Пн..Вс)
            val weekDays = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
            Row(modifier = Modifier.fillMaxWidth()) {
                weekDays.forEach { dayName ->
                    Text(
                        text = dayName,
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            val firstOfMonth = visibleMonth.atDay(1)
            val leadingEmptyCells = firstOfMonth.dayOfWeek.value - 1 // Monday = 1 -> 0
            val daysInMonth = visibleMonth.lengthOfMonth()
            val totalCells = ((leadingEmptyCells + daysInMonth + 6) / 7) * 7

            for (rowIndex in 0 until (totalCells / 7)) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    for (colIndex in 0 until 7) {
                        val cellIndex = rowIndex * 7 + colIndex
                        val dayNumber = cellIndex - leadingEmptyCells + 1
                        if (dayNumber in 1..daysInMonth) {
                            val date = visibleMonth.atDay(dayNumber)
                            val isSelected = date == selectedDate
                            val isToday = date == today
                            val hasEvents = datesWithEvents.contains(date)

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1.25f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        when {
                                            isSelected -> MaterialTheme.colorScheme.primary
                                            isToday -> MaterialTheme.colorScheme.secondaryContainer
                                            else -> Color.Transparent
                                        }
                                    )
                                    .clickable { onDateClick(date) },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = dayNumber.toString(),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (isToday || isSelected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.onPrimary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    }
                                )
                                Box(
                                    modifier = Modifier
                                        .size(4.dp)
                                        .clip(CircleShape)
                                        .background(
                                            when {
                                                !hasEvents -> Color.Transparent
                                                isSelected -> MaterialTheme.colorScheme.onPrimary
                                                else -> MaterialTheme.colorScheme.primary
                                            }
                                        )
                                )
                            }
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DaySectionHeader(date: LocalDate) {
    val today = LocalDate.now()
    val formatter = remember { DateTimeFormatter.ofPattern("d MMMM, EEEE", Locale("ru")) }
    val label = when (date) {
        today -> "Сегодня • ${date.format(formatter)}"
        today.plusDays(1) -> "Завтра • ${date.format(formatter)}"
        today.minusDays(1) -> "Вчера • ${date.format(formatter)}"
        else -> date.format(formatter).replaceFirstChar { it.titlecase() }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

@Composable
private fun ReminderTeamsRow(
    reminder: ReminderEntity,
    nowMs: Long,
    duplicateFeatureEnabled: Boolean,
    onEdit: () -> Unit,
    onMarkDone: () -> Unit,
    onDuplicateToCalendar: () -> Unit,
    onDelete: () -> Unit
) {
    val zoneId = ZoneId.systemDefault()
    val timeFmt = remember { DateTimeFormatter.ofPattern("HH:mm") }

    val startTimeStr = Instant.ofEpochMilli(reminder.startEpochMs).atZone(zoneId).format(timeFmt)
    val hasDuration = reminder.endEpochMs > reminder.startEpochMs
    val endTimeStr = if (hasDuration) {
        Instant.ofEpochMilli(reminder.endEpochMs).atZone(zoneId).format(timeFmt)
    } else {
        null
    }

    val isMissed = reminder.status == ReminderStatus.SCHEDULED && reminder.startEpochMs < nowMs

    val (statusLabel, statusColor) = when {
        reminder.status == ReminderStatus.DONE -> "Выполнено" to Color(0xFF2E7D32)
        reminder.status == ReminderStatus.CANCELLED -> "Отменено" to Color(0xFF757575)
        reminder.status == ReminderStatus.POSTPONED && reminder.postponedUntilEpochMs != null -> {
            val postponedStr = Instant.ofEpochMilli(reminder.postponedUntilEpochMs)
                .atZone(zoneId)
                .format(timeFmt)
            "Отложено до $postponedStr" to Color(0xFFEF6C00)
        }
        isMissed -> "Не сработало" to Color(0xFFC62828)
        else -> "Запланировано" to MaterialTheme.colorScheme.primary
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onEdit() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Левая колонка времени в стиле Teams / Slack
        Column(
            modifier = Modifier.width(56.dp),
            horizontalAlignment = Alignment.Start
        ) {
            Text(
                text = startTimeStr,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            if (endTimeStr != null) {
                Text(
                    text = "до $endTimeStr",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Вертикальный цветовой индикатор статуса
        Box(
            modifier = Modifier
                .width(4.dp)
                .height(40.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(statusColor)
        )

        Spacer(modifier = Modifier.width(10.dp))

        // Основное содержание карточки
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = reminder.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (reminder.calendarEventId != null) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Default.EventAvailable,
                        contentDescription = "Записано в локальный календарь",
                        tint = Color(0xFF1976D2),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor,
                    fontWeight = FontWeight.Medium
                )
                if (reminder.reminderMinutes > 0) {
                    Text(
                        text = " • за ${reminder.reminderMinutes} мин",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Быстрые действия справа
        if (reminder.status == ReminderStatus.SCHEDULED || reminder.status == ReminderStatus.POSTPONED) {
            IconButton(onClick = onMarkDone, modifier = Modifier.size(34.dp)) {
                Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = "Выполнено",
                    tint = Color(0xFF2E7D32),
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        if (duplicateFeatureEnabled) {
            IconButton(onClick = onDuplicateToCalendar, modifier = Modifier.size(34.dp)) {
                Icon(
                    Icons.Default.CalendarMonth,
                    contentDescription = "Дублировать в календарь",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
            Icon(
                Icons.Default.Delete,
                contentDescription = "Удалить",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(19.dp)
            )
        }
    }
}

@Composable
private fun VoiceConfirmationDialog(
    parsed: ParsedReminderResult,
    duplicateSettingEnabled: Boolean,
    onDismiss: () -> Unit,
    onSave: (title: String, startMs: Long, endMs: Long, reminderMinutes: Int, exportToCalendar: Boolean) -> Unit
) {
    val zoneId = ZoneId.systemDefault()
    val startDt = Instant.ofEpochMilli(parsed.startEpochMs).atZone(zoneId).toLocalDateTime()
    val initialDurationMin = ((parsed.endEpochMs - parsed.startEpochMs) / 60_000L).coerceAtLeast(0L)

    var title by remember { mutableStateOf(parsed.title) }
    var dateText by remember { mutableStateOf(startDt.toLocalDate().format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))) }
    var timeText by remember { mutableStateOf(startDt.toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm"))) }
    var durationMinText by remember { mutableStateOf(initialDurationMin.toString()) }
    var reminderMinText by remember { mutableStateOf("0") }
    var exportToCalendar by remember { mutableStateOf(duplicateSettingEnabled) }
    var validationError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Подтверждение напоминания") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Исходный распознанный текст
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Распознано: «${parsed.originalText}»",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(8.dp)
                    )
                }

                if (parsed.ambiguityReasons.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Warning,
                            contentDescription = null,
                            tint = Color(0xFFEF6C00),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = parsed.ambiguityReasons.joinToString("; "),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFEF6C00)
                        )
                    }
                }

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Название") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = dateText,
                        onValueChange = { dateText = it },
                        label = { Text("Дата (ДД.ММ.ГГГГ)") },
                        singleLine = true,
                        isError = parsed.dateHighlighted,
                        modifier = Modifier.weight(1.2f)
                    )
                    OutlinedTextField(
                        value = timeText,
                        onValueChange = { timeText = it },
                        label = { Text("Время (ЧЧ:ММ)") },
                        singleLine = true,
                        isError = parsed.timeHighlighted,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = durationMinText,
                        onValueChange = { durationMinText = it.filter { c -> c.isDigit() } },
                        label = { Text("Длит. (мин)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = reminderMinText,
                        onValueChange = { reminderMinText = it.filter { c -> c.isDigit() } },
                        label = { Text("Напомнить за (мин)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Чекбокс виден всегда, активен только при включённой настройке экспорта в системный календарь
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Checkbox(
                        checked = exportToCalendar && duplicateSettingEnabled,
                        onCheckedChange = { exportToCalendar = it },
                        enabled = duplicateSettingEnabled
                    )
                    Text(
                        text = "Записать также в локальный календарь",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (duplicateSettingEnabled) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }

                validationError?.let { err ->
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val parsedDate = try {
                    LocalDate.parse(dateText.trim(), DateTimeFormatter.ofPattern("dd.MM.yyyy"))
                } catch (_: Exception) {
                    validationError = "Неверный формат даты (ожидается ДД.ММ.ГГГГ)"
                    return@Button
                }
                val parsedTime = try {
                    LocalTime.parse(timeText.trim(), DateTimeFormatter.ofPattern("HH:mm"))
                } catch (_: Exception) {
                    validationError = "Неверный формат времени (ожидается ЧЧ:ММ)"
                    return@Button
                }
                val durMin = durationMinText.toLongOrNull() ?: 0L
                val remMin = reminderMinText.toIntOrNull() ?: 0

                val startMs = LocalDateTime.of(parsedDate, parsedTime)
                    .atZone(zoneId)
                    .toInstant()
                    .toEpochMilli()
                val endMs = startMs + durMin * 60_000L

                onSave(
                    title.trim().ifEmpty { "Напоминание" },
                    startMs,
                    endMs,
                    remMin,
                    exportToCalendar && duplicateSettingEnabled
                )
            }) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}

@Composable
private fun ManualCreateOrEditDialog(
    existing: ReminderEntity?,
    container: AppContainer,
    hasReadyModel: Boolean,
    duplicateSettingEnabled: Boolean,
    onDismiss: () -> Unit,
    onSaveNew: (title: String, startMs: Long, endMs: Long, reminderMinutes: Int, exportToCalendar: Boolean) -> Unit,
    onSaveEdited: (updated: ReminderEntity, exportToCalendar: Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zoneId = ZoneId.systemDefault()

    val baseDateTime = if (existing != null) {
        Instant.ofEpochMilli(existing.startEpochMs).atZone(zoneId).toLocalDateTime()
    } else {
        LocalDateTime.now(zoneId).plusHours(1).withMinute(0).withSecond(0).withNano(0)
    }

    val initialDurationMin = if (existing != null) {
        ((existing.endEpochMs - existing.startEpochMs) / 60_000L).coerceAtLeast(0L)
    } else {
        0L
    }

    var title by remember { mutableStateOf(existing?.title ?: "") }
    var dateText by remember { mutableStateOf(baseDateTime.toLocalDate().format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))) }
    var timeText by remember { mutableStateOf(baseDateTime.toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm"))) }
    var durationMinText by remember { mutableStateOf(initialDurationMin.toString()) }
    var reminderMinText by remember { mutableStateOf((existing?.reminderMinutes ?: 0).toString()) }
    var status by remember { mutableStateOf(existing?.status ?: ReminderStatus.SCHEDULED) }
    var exportToCalendar by remember { mutableStateOf(duplicateSettingEnabled) }
    var isDictatingInField by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<String?>(null) }

    val startInlineDictation = {
        scope.launch {
            val modelFile = container.modelDownloader.getActiveReadyModelFile() ?: return@launch
            if (!container.whisperEngine.loadModel(modelFile)) return@launch
            isDictatingInField = true
            val rec = container.audioRecorder.record(container.silenceTimeoutMode.value)
            val text = if (rec.samples.isNotEmpty()) {
                container.whisperEngine.transcribe(rec.samples)
            } else {
                ""
            }
            isDictatingInField = false

            if (text.isNotBlank()) {
                // Прогоняем додиктованный текст через RussianDateTimeParser и обновляем поля
                val parsed = container.parser.parse(text)
                title = parsed.title
                val dt = Instant.ofEpochMilli(parsed.startEpochMs).atZone(zoneId).toLocalDateTime()
                dateText = dt.toLocalDate().format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))
                timeText = dt.toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm"))
                val dur = ((parsed.endEpochMs - parsed.startEpochMs) / 60_000L).coerceAtLeast(0L)
                durationMinText = dur.toString()
            } else {
                validationError = "Речь не распознана, попробуйте ещё раз"
            }
        }
    }

    val inlineMicLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startInlineDictation()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Новое напоминание" else "Редактирование") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Поле Название со встроенной кнопкой микрофона для голосовой диктовки через парсер
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(if (isDictatingInField) "Слушаю..." else "Название (или продиктуйте)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        IconButton(
                            enabled = hasReadyModel,
                            onClick = {
                                if (isDictatingInField) {
                                    container.audioRecorder.stop()
                                } else {
                                    val granted = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.RECORD_AUDIO
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (granted) {
                                        startInlineDictation()
                                    } else {
                                        inlineMicLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Mic,
                                contentDescription = "Додиктовать голосом",
                                tint = if (isDictatingInField) Color.Red else MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = dateText,
                        onValueChange = { dateText = it },
                        label = { Text("Дата (ДД.ММ.ГГГГ)") },
                        singleLine = true,
                        modifier = Modifier.weight(1.2f)
                    )
                    OutlinedTextField(
                        value = timeText,
                        onValueChange = { timeText = it },
                        label = { Text("Время (ЧЧ:ММ)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = durationMinText,
                        onValueChange = { durationMinText = it.filter { c -> c.isDigit() } },
                        label = { Text("Длит. (мин)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = reminderMinText,
                        onValueChange = { reminderMinText = it.filter { c -> c.isDigit() } },
                        label = { Text("Напомнить за (мин)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                if (existing != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            ReminderStatus.SCHEDULED to "Активно",
                            ReminderStatus.DONE to "Выполнено",
                            ReminderStatus.CANCELLED to "Отменено"
                        ).forEach { (st, lbl) ->
                            OutlinedButton(
                                onClick = { status = st },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                modifier = Modifier.border(
                                    width = if (status == st) 2.dp else 0.dp,
                                    color = if (status == st) MaterialTheme.colorScheme.primary else Color.Transparent,
                                    shape = RoundedCornerShape(8.dp)
                                )
                            ) {
                                Text(lbl, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = exportToCalendar && duplicateSettingEnabled,
                        onCheckedChange = { exportToCalendar = it },
                        enabled = duplicateSettingEnabled
                    )
                    Text(
                        text = if (existing == null) {
                            "Записать также в локальный календарь"
                        } else {
                            "Дублировать / обновить в календаре"
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                validationError?.let { err ->
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val parsedDate = try {
                    LocalDate.parse(dateText.trim(), DateTimeFormatter.ofPattern("dd.MM.yyyy"))
                } catch (_: Exception) {
                    validationError = "Неверный формат даты (ДД.ММ.ГГГГ)"
                    return@Button
                }
                val parsedTime = try {
                    LocalTime.parse(timeText.trim(), DateTimeFormatter.ofPattern("HH:mm"))
                } catch (_: Exception) {
                    validationError = "Неверный формат времени (ЧЧ:ММ)"
                    return@Button
                }
                val durMin = durationMinText.toLongOrNull() ?: 0L
                val remMin = reminderMinText.toIntOrNull() ?: 0

                val startMs = LocalDateTime.of(parsedDate, parsedTime)
                    .atZone(zoneId)
                    .toInstant()
                    .toEpochMilli()
                val endMs = startMs + durMin * 60_000L
                val cleanTitle = title.trim().ifEmpty { "Напоминание" }

                if (existing == null) {
                    onSaveNew(
                        cleanTitle,
                        startMs,
                        endMs,
                        remMin,
                        exportToCalendar && duplicateSettingEnabled
                    )
                } else {
                    val updated = existing.copy(
                        title = cleanTitle,
                        startEpochMs = startMs,
                        endEpochMs = endMs,
                        reminderMinutes = remMin,
                        status = status,
                        postponedUntilEpochMs = if (status == ReminderStatus.POSTPONED) existing.postponedUntilEpochMs else null
                    )
                    onSaveEdited(updated, exportToCalendar && duplicateSettingEnabled)
                }
            }) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}
