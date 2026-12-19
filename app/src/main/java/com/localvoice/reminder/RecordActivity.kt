package com.localvoice.reminder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

/**
 * Лёгкая Activity мгновенного голосового ввода.
 * - При запуске из виджета / лаунчера finish() возвращает на рабочий стол.
 * - При запуске изнутри приложения возврат происходит на MainActivity.
 * - Если нужно открыть карточку подтверждения при запуске из виджета — переводит в MainActivity.
 */
class RecordActivity : ComponentActivity() {

    companion object {
        const val EXTRA_LAUNCHED_FROM_WIDGET = "extra_launched_from_widget"
    }

    private enum class RecordUiState {
        CHECKING_MODEL,
        NO_MODEL,
        RECORDING,
        TRANSCRIBING,
        UNRECOGNIZED
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as LocalVoiceApplication).container
        val launchedFromOutside = intent?.getBooleanExtra(EXTRA_LAUNCHED_FROM_WIDGET, true) ?: true

        setContent {
            MaterialTheme {
                var uiState by remember { mutableStateOf(RecordUiState.CHECKING_MODEL) }
                var attemptTrigger by remember { mutableIntStateOf(0) }
                var hasMicPermission by remember {
                    mutableStateOf(
                        ContextCompat.checkSelfPermission(
                            this,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                    )
                }

                val micPermissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { granted ->
                    hasMicPermission = granted
                    if (granted) {
                        attemptTrigger++
                    } else {
                        finish()
                    }
                }

                LaunchedEffect(Unit) {
                    if (!hasMicPermission) {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }

                LaunchedEffect(hasMicPermission, attemptTrigger) {
                    if (!hasMicPermission) return@LaunchedEffect

                    val modelFile = container.modelDownloader.getActiveReadyModelFile()
                    if (modelFile == null) {
                        uiState = RecordUiState.NO_MODEL
                        return@LaunchedEffect
                    }

                    val loaded = container.whisperEngine.loadModel(modelFile)
                    if (!loaded) {
                        uiState = RecordUiState.NO_MODEL
                        return@LaunchedEffect
                    }

                    uiState = RecordUiState.RECORDING
                    val silenceMode = container.silenceTimeoutMode.value
                    val recResult = container.audioRecorder.record(silenceMode)

                    if (recResult.samples.isEmpty()) {
                        uiState = RecordUiState.UNRECOGNIZED
                        return@LaunchedEffect
                    }

                    uiState = RecordUiState.TRANSCRIBING
                    val recognizedText = container.whisperEngine.transcribe(recResult.samples)

                    if (recognizedText.isBlank()) {
                        uiState = RecordUiState.UNRECOGNIZED
                        return@LaunchedEffect
                    }

                    // Разбор текста детерминированным парсером
                    val parsed = container.parser.parse(recognizedText)

                    if (parsed.isStrictlyInFuture && !parsed.hasAmbiguity) {
                        // Строго в будущем (>= now + 5 мин) без неоднозначностей -> сохраняем сразу
                        val saved = container.createFromParsedResult(parsed)
                        container.setRecentlySavedReminder(saved)
                        if (launchedFromOutside) {
                            // Если запущено с виджета — возвращаем пользователя на рабочий стол
                            // (или открываем MainActivity со снэкбаром "Изменить" при желании)
                            val mainIntent = Intent(this@RecordActivity, MainActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                            }
                            startActivity(mainIntent)
                        }
                        finish()
                    } else {
                        // Неоднозначность / прошлое / ближе 5 минут -> карточка подтверждения
                        container.setPendingConfirmation(parsed)
                        if (launchedFromOutside) {
                            val mainIntent = Intent(this@RecordActivity, MainActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                            }
                            startActivity(mainIntent)
                        }
                        finish()
                    }
                }

                RecordDialogContent(
                    uiState = uiState,
                    container = container,
                    onStopClick = { container.audioRecorder.stop() },
                    onRetryClick = { attemptTrigger++ },
                    onOpenAppSettings = {
                        val mainIntent = Intent(this@RecordActivity, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        }
                        startActivity(mainIntent)
                        finish()
                    },
                    onCancelClick = {
                        container.audioRecorder.stop()
                        finish()
                    }
                )
            }
        }
    }

    @Composable
    private fun RecordDialogContent(
        uiState: RecordUiState,
        container: AppContainer,
        onStopClick: () -> Unit,
        onRetryClick: () -> Unit,
        onOpenAppSettings: () -> Unit,
        onCancelClick: () -> Unit
    ) {
        val rms by container.audioRecorder.currentRms.collectAsState()
        val elapsedMs by container.audioRecorder.elapsedMs.collectAsState()
        val silenceMode by container.silenceTimeoutMode.collectAsState()

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Голосовой ввод",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(onClick = onCancelClick) {
                        Icon(Icons.Default.Close, contentDescription = "Закрыть")
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                when (uiState) {
                    RecordUiState.CHECKING_MODEL -> {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(12.dp))
                        Text("Подготовка локальной модели Whisper...")
                    }

                    RecordUiState.NO_MODEL -> {
                        Text(
                            text = "Модель распознавания речи ещё не скачана.",
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(onClick = onOpenAppSettings) {
                            Text("Открыть приложение и скачать")
                        }
                    }

                    RecordUiState.RECORDING -> {
                        val infiniteTransition = rememberInfiniteTransition(label = "mic_pulse")
                        val pulse by infiniteTransition.animateFloat(
                            initialValue = 1.0f,
                            targetValue = 1.18f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(600),
                                repeatMode = RepeatMode.Reverse
                            ),
                            label = "pulse"
                        )
                        val rmsScale = (1.0f + (rms / 8000f).coerceIn(0f, 0.35f)) * pulse

                        Box(
                            modifier = Modifier
                                .size(84.dp)
                                .scale(rmsScale)
                                .background(Color(0xFFE53935).copy(alpha = 0.2f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(62.dp)
                                    .background(Color(0xFFE53935), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = "Идёт запись",
                                    tint = Color.White,
                                    modifier = Modifier.size(32.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        val totalSec = elapsedMs / 1000
                        val min = totalSec / 60
                        val sec = totalSec % 60
                        Text(
                            text = String.format("Говорите... %02d:%02d", min, sec),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Авто-стоп: ${silenceMode.label}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(modifier = Modifier.height(20.dp))

                        Button(
                            onClick = onStopClick,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE53935))
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Стоп")
                        }
                    }

                    RecordUiState.TRANSCRIBING -> {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Локальное распознавание (whisper.cpp)...",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }

                    RecordUiState.UNRECOGNIZED -> {
                        Text(
                            text = "Речь не распознана, попробуйте ещё раз",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedButton(onClick = onCancelClick) {
                                Text("Отмена")
                            }
                            Button(onClick = onRetryClick) {
                                Icon(Icons.Default.Refresh, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Повторить")
                            }
                        }
                    }
                }
            }
        }
    }
}
