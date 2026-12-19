package com.localvoice.reminder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.localvoice.reminder.ui.MainScreen
import com.localvoice.reminder.ui.SettingsScreen
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as LocalVoiceApplication).container

        setContent {
            val darkTheme = isSystemInDarkTheme()
            val colorScheme = if (darkTheme) darkColorScheme() else lightColorScheme()
            val scope = rememberCoroutineScope()

            var showSettings by remember { mutableStateOf(false) }

            // Предзагрузка активной модели Whisper при старте приложения
            LaunchedEffect(Unit) {
                val activeFile = container.modelDownloader.getActiveReadyModelFile()
                if (activeFile != null) {
                    container.whisperEngine.loadModel(activeFile)
                }
            }

            // Запрос разрешения на показ уведомлений при первом запуске (Android 13+)
            val notificationPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { /* Обработка состояния разрешений происходит реактивно */ }

            LaunchedEffect(Unit) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val granted = ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                    if (!granted) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }

            // Лаунчер разрешения микрофона перед запуском записи
            val micPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                if (granted) {
                    launchRecordActivity()
                }
            }

            MaterialTheme(colorScheme = colorScheme) {
                if (showSettings) {
                    SettingsScreen(
                        container = container,
                        onBack = {
                            showSettings = false
                            scope.launch {
                                container.modelDownloader.getActiveReadyModelFile()?.let {
                                    container.whisperEngine.loadModel(it)
                                }
                            }
                        }
                    )
                } else {
                    MainScreen(
                        container = container,
                        onOpenSettings = { showSettings = true },
                        onStartVoiceRecording = {
                            val micGranted = ContextCompat.checkSelfPermission(
                                this@MainActivity,
                                Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED
                            if (micGranted) {
                                launchRecordActivity()
                            } else {
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                    )
                }
            }
        }
    }

    private fun launchRecordActivity() {
        val intent = Intent(this, RecordActivity::class.java).apply {
            putExtra(RecordActivity.EXTRA_LAUNCHED_FROM_WIDGET, false)
        }
        startActivity(intent)
    }
}
