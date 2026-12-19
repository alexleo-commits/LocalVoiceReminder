package com.localvoice.reminder.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.localvoice.reminder.AppContainer
import com.localvoice.reminder.audio.SilenceTimeoutMode
import com.localvoice.reminder.model.DownloadState
import com.localvoice.reminder.model.WhisperModelType
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val activeModel by container.modelDownloader.activeModelType.collectAsState()
    val downloadState by container.modelDownloader.downloadState.collectAsState()
    val duplicateToCalendar by container.duplicateToSystemCalendar.collectAsState()
    val silenceMode by container.silenceTimeoutMode.collectAsState()

    var refreshTrigger by remember { mutableIntStateOf(0) }
    var customUrlInput by remember { mutableStateOf(container.modelDownloader.getCustomUrl()) }
    var manualFileNameInput by remember { mutableStateOf(container.modelDownloader.getManualFileName()) }

    val calendarPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        val allGranted = perms.values.all { it }
        container.setDuplicateToSystemCalendar(allGranted)
        refreshTrigger++
        if (!allGranted) {
            scope.launch {
                snackbarHostState.showSnackbar("Для дублирования нужны разрешения Календаря")
            }
        }
    }

    val generalPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshTrigger++
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Настройки") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 1. Управление локальными моделями Whisper
            Text(
                text = "Локальные модели Whisper (офлайн)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            // Прогресс скачивания / проверки
            when (val state = downloadState) {
                is DownloadState.Downloading -> {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("Загрузка ${state.modelType.displayName}: ${state.progressPercent}%")
                            Spacer(modifier = Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { state.progressPercent / 100f },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
                is DownloadState.Validating -> {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("Валидация модели ${state.modelType.displayName} в whisper.cpp...")
                            Spacer(modifier = Modifier.height(6.dp))
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
                is DownloadState.Failed -> {
                    Text(
                        text = "Ошибка загрузки: ${state.message}",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                else -> Unit
            }

            listOf(WhisperModelType.BASE, WhisperModelType.SMALL).forEach { modelType ->
                val isDownloaded = remember(refreshTrigger, downloadState) {
                    container.modelDownloader.isModelDownloaded(modelType)
                }
                val isActive = activeModel == modelType

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            RadioButton(
                                selected = isActive,
                                enabled = isDownloaded,
                                onClick = {
                                    container.modelDownloader.setActiveModel(modelType)
                                    scope.launch {
                                        container.whisperEngine.loadModel(
                                            container.modelDownloader.getModelFile(modelType)
                                        )
                                    }
                                }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = modelType.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = if (isDownloaded) "Скачана и проверена" else "Не установлена",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isDownloaded) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(top = 6.dp)
                        ) {
                            if (!isDownloaded) {
                                Button(onClick = {
                                    scope.launch {
                                        container.modelDownloader.downloadModel(modelType)
                                        refreshTrigger++
                                    }
                                }) {
                                    Icon(Icons.Default.Download, contentDescription = null)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Скачать")
                                }
                            } else {
                                // Ручное обновление модели только по явному нажатию
                                OutlinedButton(onClick = {
                                    scope.launch {
                                        container.modelDownloader.downloadModel(
                                            type = modelType,
                                            forceUpdate = true
                                        )
                                        refreshTrigger++
                                    }
                                }) {
                                    Icon(Icons.Default.Refresh, contentDescription = null)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Обновить модель")
                                }
                                OutlinedButton(onClick = {
                                    container.modelDownloader.deleteModel(modelType)
                                    refreshTrigger++
                                }) {
                                    Icon(Icons.Default.Delete, contentDescription = null)
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Удалить")
                                }
                            }
                        }
                    }
                }
            }

            // Кастомный URL и ручное размещение .bin файла
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Свой URL или ручной файл модели (.bin)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Папка для ручного копирования файла:
${container.modelDownloader.modelsDir.absolutePath}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    OutlinedTextField(
                        value = customUrlInput,
                        onValueChange = { customUrlInput = it },
                        label = { Text("Свой URL модели (.bin)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(onClick = {
                        container.modelDownloader.setCustomUrl(customUrlInput)
                        scope.launch {
                            val ok = container.modelDownloader.downloadModel(
                                type = WhisperModelType.CUSTOM,
                                customUrlOverride = customUrlInput
                            )
                            refreshTrigger++
                            snackbarHostState.showSnackbar(
                                if (ok) "Кастомная модель скачана и активирована" else "Не удалось загрузить модель"
                            )
                        }
                    }) {
                        Text("Скачать по своему URL")
                    }

                    HorizontalDivider()

                    OutlinedTextField(
                        value = manualFileNameInput,
                        onValueChange = { manualFileNameInput = it },
                        label = { Text("Имя файла в папке models (например ggml-medium.bin)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(onClick = {
                        scope.launch {
                            val ok = container.modelDownloader.registerAndValidateManualFile(manualFileNameInput)
                            refreshTrigger++
                            snackbarHostState.showSnackbar(
                                if (ok) {
                                    "Файл проверен whisper.cpp и выбран активным"
                                } else {
                                    "Файл не найден или не прошёл проверку whisper.cpp"
                                }
                            )
                        }
                    }) {
                        Text("Проверить и активировать ручной файл")
                    }
                }
            }

            HorizontalDivider()

            // 2. Режим авто-стопа по тишине
            Text(
                text = "Авто-стоп записи по тишине",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            SilenceTimeoutMode.entries.forEach { mode ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    RadioButton(
                        selected = silenceMode == mode,
                        onClick = { container.setSilenceTimeoutMode(mode) }
                    )
                    Text(text = mode.label, style = MaterialTheme.typography.bodyMedium)
                }
            }

            HorizontalDivider()

            // 3. Дублирование в локальный календарь Samsung
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Дублировать в системный календарь",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Локальный календарь устройства (без облачной синхронизации)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = duplicateToCalendar,
                    onCheckedChange = { enabled ->
                        if (enabled) {
                            if (container.calendarExporter.hasCalendarPermissions()) {
                                container.setDuplicateToSystemCalendar(true)
                            } else {
                                calendarPermissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.READ_CALENDAR,
                                        Manifest.permission.WRITE_CALENDAR
                                    )
                                )
                            }
                        } else {
                            container.setDuplicateToSystemCalendar(false)
                        }
                    }
                )
            }

            HorizontalDivider()

            // 4. Разрешения и оптимизация батареи One UI (Samsung Galaxy Note 20)
            Text(
                text = "Разрешения и работа в фоне (One UI)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            val micGranted = remember(refreshTrigger) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
            }
            val notifGranted = remember(refreshTrigger) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                        PackageManager.PERMISSION_GRANTED
                } else {
                    true
                }
            }
            val exactAlarmGranted = remember(refreshTrigger) {
                container.reminderScheduler.canScheduleExactAlarms()
            }
            val calGranted = remember(refreshTrigger) {
                container.calendarExporter.hasCalendarPermissions()
            }

            PermissionStatusRow("Микрофон (RECORD_AUDIO)", micGranted) {
                generalPermissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            }
            PermissionStatusRow("Уведомления (POST_NOTIFICATIONS)", notifGranted) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    generalPermissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                }
            }
            PermissionStatusRow("Точные будильники (SCHEDULE_EXACT_ALARM)", exactAlarmGranted) {
                context.startActivity(container.reminderScheduler.createExactAlarmSettingsIntent())
            }
            PermissionStatusRow("Локальный календарь (CALENDAR)", calGranted) {
                calendarPermissionLauncher.launch(
                    arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
                )
            }

            // Исключение из оптимизации батареи One UI
            val powerManager = context.getSystemService(PowerManager::class.java)
            val isIgnoringBattery = remember(refreshTrigger) {
                powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: false
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (isIgnoringBattery) Icons.Default.CheckCircle else Icons.Default.BatteryAlert,
                            contentDescription = null,
                            tint = if (isIgnoringBattery) Color(0xFF2E7D32) else Color(0xFFEF6C00)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isIgnoringBattery) {
                                "Исключение из оптимизации батареи активно"
                            } else {
                                "Оптимизация батареи One UI включена"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "Внимание: без исключения из оптимизации батареи оболочка Samsung One UI может задерживать точные будильники в режиме глубокого сна (Doze) и блокировать перерегистрацию напоминаний после перезагрузки.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!isIgnoringBattery) {
                        Button(onClick = {
                            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:${context.packageName}")
                            }
                            context.startActivity(intent)
                        }) {
                            Text("Отключить ограничения батареи для приложения")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionStatusRow(
    label: String,
    isGranted: Boolean,
    onRequestClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            Text(
                text = if (isGranted) "Разрешено" else "Не разрешено",
                style = MaterialTheme.typography.labelSmall,
                color = if (isGranted) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error
            )
        }
        if (!isGranted) {
            OutlinedButton(onClick = onRequestClick) {
                Text("Настроить")
            }
        }
    }
}
