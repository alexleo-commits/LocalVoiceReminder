package com.localvoice.reminder.model

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.localvoice.reminder.nativebridge.WhisperEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

enum class WhisperModelType(
    val id: String,
    val displayName: String,
    val fileName: String,
    val approxSizeLabel: String,
    val expectedSizeBytes: Long,
    val defaultUrl: String,
    val expectedSha256: String
) {
    BASE(
        id = "base",
        displayName = "Base (Быстрая, ~142 МБ)",
        fileName = "ggml-base.bin",
        approxSizeLabel = "~142 МБ",
        expectedSizeBytes = 147_951_465L,
        defaultUrl = ModelDownloader.DEFAULT_URL_BASE,
        expectedSha256 = ModelDownloader.EXPECTED_SHA256_BASE
    ),
    SMALL(
        id = "small",
        displayName = "Small (Точная для русского, ~466 МБ)",
        fileName = "ggml-small.bin",
        approxSizeLabel = "~466 МБ",
        expectedSizeBytes = 487_601_967L,
        defaultUrl = ModelDownloader.DEFAULT_URL_SMALL,
        expectedSha256 = ModelDownloader.EXPECTED_SHA256_SMALL
    ),
    CUSTOM(
        id = "custom",
        displayName = "Пользовательская модель (.bin)",
        fileName = "ggml-custom.bin",
        approxSizeLabel = "Произвольный размер",
        expectedSizeBytes = -1L,
        defaultUrl = "",
        expectedSha256 = ""
    );

    companion object {
        fun fromId(id: String?): WhisperModelType =
            entries.find { it.id == id } ?: BASE
    }
}

sealed interface DownloadState {
    data object Idle : DownloadState
    data class Downloading(
        val modelType: WhisperModelType,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val progressPercent: Int
    ) : DownloadState
    data class Validating(val modelType: WhisperModelType) : DownloadState
    data class Success(val modelType: WhisperModelType) : DownloadState
    data class Failed(
        val modelType: WhisperModelType,
        val message: String,
        val consecutiveFailures: Int
    ) : DownloadState
}

/**
 * Менеджер моделей Whisper:
 * - Хранит модели в filesDir/models/
 * - Поддерживает докачку через HTTP Range (.part файл)
 * - Проверяет SHA-256 (если константа заполнена), размер файла и валидность через whisper.cpp
 * - Поддерживает кастомный URL и ручное размещение .bin файла пользователем
 */
class ModelDownloader(
    private val context: Context,
    private val whisperEngine: WhisperEngine
) {
    companion object {
        private const val TAG = "ModelDownloader"
        private const val PREFS_NAME = "whisper_models_prefs"
        private const val KEY_ACTIVE_MODEL_ID = "active_model_id"
        private const val KEY_CUSTOM_URL = "custom_model_url"
        private const val KEY_MANUAL_FILENAME = "manual_model_filename"

        // Стабильный тег релиза whisper.cpp на HuggingFace (не main)
        private const val RELEASE_TAG = "v1.5.4"
        const val DEFAULT_URL_BASE =
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/$RELEASE_TAG/ggml-base.bin"
        const val DEFAULT_URL_SMALL =
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/$RELEASE_TAG/ggml-small.bin"

        // ЗАПОЛНИТЬ: реальный хэш скачанного файла
        const val EXPECTED_SHA256_BASE = ""
        // ЗАПОЛНИТЬ: реальный хэш скачанного файла
        const val EXPECTED_SHA256_SMALL = ""
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val modelsDir: File = File(context.filesDir, "models").apply {
        if (!exists()) mkdirs()
    }

    private val _downloadState = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val downloadState: StateFlow<DownloadState> = _downloadState.asStateFlow()

    private val _activeModelType = MutableStateFlow(
        WhisperModelType.fromId(prefs.getString(KEY_ACTIVE_MODEL_ID, WhisperModelType.BASE.id))
    )
    val activeModelType: StateFlow<WhisperModelType> = _activeModelType.asStateFlow()

    private var consecutiveFailures = 0

    @Volatile
    private var cancelRequested = false

    fun getCustomUrl(): String = prefs.getString(KEY_CUSTOM_URL, "") ?: ""

    fun setCustomUrl(url: String) {
        prefs.edit().putString(KEY_CUSTOM_URL, url.trim()).apply()
    }

    fun getManualFileName(): String =
        prefs.getString(KEY_MANUAL_FILENAME, WhisperModelType.CUSTOM.fileName)
            ?: WhisperModelType.CUSTOM.fileName

    fun setManualFileName(fileName: String) {
        val clean = fileName.trim().ifEmpty { WhisperModelType.CUSTOM.fileName }
        prefs.edit().putString(KEY_MANUAL_FILENAME, clean).apply()
    }

    fun getModelFile(type: WhisperModelType): File {
        return when (type) {
            WhisperModelType.BASE -> File(modelsDir, WhisperModelType.BASE.fileName)
            WhisperModelType.SMALL -> File(modelsDir, WhisperModelType.SMALL.fileName)
            WhisperModelType.CUSTOM -> File(modelsDir, getManualFileName())
        }
    }

    fun isModelDownloaded(type: WhisperModelType): Boolean {
        val file = getModelFile(type)
        if (!file.exists() || !file.isFile || file.length() <= 1024L) return false
        return if (type.expectedSizeBytes > 0L) {
            file.length() == type.expectedSizeBytes
        } else {
            true
        }
    }

    fun hasAnyReadyModel(): Boolean {
        return WhisperModelType.entries.any { isModelDownloaded(it) } ||
            (modelsDir.listFiles()?.any { it.isFile && it.name.endsWith(".bin") && it.length() > 1024L } == true)
    }

    /**
     * Возвращает активный готовый файл модели или null, если ни одна модель ещё не готова.
     */
    fun getActiveReadyModelFile(): File? {
        val current = getModelFile(_activeModelType.value)
        if (current.exists() && current.length() > 1024L) {
            return current
        }
        // Если выбранная модель отсутствует, но есть другая скачанная — возвращаем её
        for (type in WhisperModelType.entries) {
            val f = getModelFile(type)
            if (f.exists() && f.length() > 1024L) {
                setActiveModel(type)
                return f
            }
        }
        // Проверяем произвольный .bin файл, положенный пользователем вручную в filesDir/models/
        val manualBin = modelsDir.listFiles()?.firstOrNull {
            it.isFile && it.name.endsWith(".bin") && it.length() > 1024L
        }
        if (manualBin != null) {
            setManualFileName(manualBin.name)
            setActiveModel(WhisperModelType.CUSTOM)
            return manualBin
        }
        return null
    }

    fun setActiveModel(type: WhisperModelType) {
        prefs.edit().putString(KEY_ACTIVE_MODEL_ID, type.id).apply()
        _activeModelType.value = type
    }

    fun deleteModel(type: WhisperModelType): Boolean {
        val target = getModelFile(type)
        val part = File(modelsDir, "${target.name}.part")
        if (part.exists()) part.delete()
        val deleted = if (target.exists()) target.delete() else true
        // Если удалили активную модель, переключаемся на другую доступную
        if (_activeModelType.value == type) {
            val fallback = WhisperModelType.entries.firstOrNull { it != type && isModelDownloaded(it) }
            if (fallback != null) {
                setActiveModel(fallback)
            }
        }
        return deleted
    }

    fun cancelDownload() {
        cancelRequested = true
    }

    fun resetErrorState() {
        _downloadState.value = DownloadState.Idle
    }

    /**
     * Скачивает или обновляет модель (forceUpdate = true удаляет старую копию перед скачиванием).
     * Поддерживает докачку через HTTP Range во временный .part-файл.
     */
    suspend fun downloadModel(
        type: WhisperModelType,
        customUrlOverride: String? = null,
        forceUpdate: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        cancelRequested = false
        val targetUrl = when {
            !customUrlOverride.isNullOrBlank() -> customUrlOverride.trim()
            type == WhisperModelType.CUSTOM -> getCustomUrl()
            else -> type.defaultUrl
        }

        if (targetUrl.isBlank()) {
            consecutiveFailures++
            _downloadState.value = DownloadState.Failed(
                modelType = type,
                message = "Не указан URL для скачивания модели.",
                consecutiveFailures = consecutiveFailures
            )
            return@withContext false
        }

        val isOfficialDefault = (type == WhisperModelType.BASE && targetUrl == DEFAULT_URL_BASE) ||
            (type == WhisperModelType.SMALL && targetUrl == DEFAULT_URL_SMALL)

        val finalFile = getModelFile(type)
        val partFile = File(modelsDir, "${finalFile.name}.part")

        if (forceUpdate) {
            if (finalFile.exists()) finalFile.delete()
            if (partFile.exists()) partFile.delete()
        }

        try {
            val existingBytes = if (partFile.exists()) partFile.length() else 0L
            val url = URL(targetUrl)
            var connection = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                if (existingBytes > 0L) {
                    setRequestProperty("Range", "bytes=$existingBytes-")
                }
            }

            var responseCode = connection.responseCode
            // Ручная обработка кросс-доменных редиректов (HuggingFace -> CDN) с сохранением заголовка Range
            var redirectCount = 0
            while (responseCode in listOf(301, 302, 303, 307, 308) && redirectCount < 5) {
                val location = connection.getHeaderField("Location") ?: break
                connection.disconnect()
                connection = (URL(location).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = true
                    if (existingBytes > 0L) {
                        setRequestProperty("Range", "bytes=$existingBytes-")
                    }
                }
                responseCode = connection.responseCode
                redirectCount++
            }

            val appendMode: Boolean
            val startOffset: Long
            when (responseCode) {
                HttpURLConnection.HTTP_PARTIAL -> {
                    appendMode = true
                    startOffset = existingBytes
                }
                HttpURLConnection.HTTP_OK -> {
                    appendMode = false
                    startOffset = 0L
                    if (partFile.exists()) partFile.delete()
                }
                416 -> {
                    // Range Not Satisfiable — удаляем битый .part и пробуем с нуля
                    if (partFile.exists()) partFile.delete()
                    throw IllegalStateException("Сервер отклонил диапазон докачки (HTTP 416). Повторите попытку.")
                }
                else -> {
                    throw IllegalStateException("Ошибка сервера: HTTP $responseCode")
                }
            }

            val contentLength = connection.contentLengthLong
            val totalBytes = when {
                contentLength > 0L -> startOffset + contentLength
                isOfficialDefault && type.expectedSizeBytes > 0L -> type.expectedSizeBytes
                else -> -1L
            }

            var downloaded = startOffset
            _downloadState.value = DownloadState.Downloading(
                modelType = type,
                downloadedBytes = downloaded,
                totalBytes = totalBytes,
                progressPercent = if (totalBytes > 0) ((downloaded * 100) / totalBytes).toInt() else 0
            )

            connection.inputStream.use { input ->
                FileOutputStream(partFile, appendMode).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var lastEmitTime = 0L
                    while (isActive && !cancelRequested) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read

                        val now = System.currentTimeMillis()
                        if (now - lastEmitTime >= 150L) {
                            lastEmitTime = now
                            val pct = if (totalBytes > 0L) {
                                ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            } else {
                                0
                            }
                            _downloadState.value = DownloadState.Downloading(
                                modelType = type,
                                downloadedBytes = downloaded,
                                totalBytes = totalBytes,
                                progressPercent = pct
                            )
                        }
                    }
                    output.flush()
                }
            }
            connection.disconnect()

            if (cancelRequested) {
                _downloadState.value = DownloadState.Idle
                return@withContext false
            }

            // Этап валидации скачанного файла
            _downloadState.value = DownloadState.Validating(type)

            // 1. Проверка ожидаемого размера для официальных моделей
            if (isOfficialDefault && type.expectedSizeBytes > 0L && partFile.length() != type.expectedSizeBytes) {
                partFile.delete()
                throw IllegalStateException(
                    "Несовпадение размера файла: получено ${partFile.length()} байт, ожидалось ${type.expectedSizeBytes} байт."
                )
            }

            // 2. Проверка SHA-256 (только для официальных URL и только если константа заполнена)
            if (isOfficialDefault && type.expectedSha256.isNotBlank()) {
                val actualHash = computeSha256(partFile)
                if (!actualHash.equals(type.expectedSha256.trim(), ignoreCase = true)) {
                    partFile.delete()
                    throw IllegalStateException("Контрольная сумма SHA-256 не совпала. Повреждённый файл удалён.")
                }
            }

            // 3. Валидация через нативную инициализацию в whisper.cpp
            val isWhisperValid = whisperEngine.validateModelFile(partFile)
            if (!isWhisperValid) {
                partFile.delete()
                throw IllegalStateException("Файл не прошёл проверку инициализации в whisper.cpp.")
            }

            // Перемещаем проверенный файл из .part в финальный .bin
            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }

            setActiveModel(type)
            whisperEngine.loadModel(finalFile)
            consecutiveFailures = 0
            _downloadState.value = DownloadState.Success(type)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Download failed for ${type.name}", e)
            consecutiveFailures++
            _downloadState.value = DownloadState.Failed(
                modelType = type,
                message = e.message ?: "Ошибка сети при скачивании модели",
                consecutiveFailures = consecutiveFailures
            )
            false
        }
    }

    /**
     * Проверяет локальный .bin-файл, положенный пользователем вручную в filesDir/models/.
     * SHA-256 для ручных файлов не проверяется — критерий валидности: загрузка в whisper.cpp.
     */
    suspend fun registerAndValidateManualFile(fileName: String): Boolean {
        val cleanName = fileName.trim()
        if (cleanName.isEmpty()) return false
        val target = File(modelsDir, cleanName)
        if (!target.exists() || !target.isFile) return false

        val valid = whisperEngine.validateModelFile(target)
        if (valid) {
            setManualFileName(cleanName)
            setActiveModel(WhisperModelType.CUSTOM)
            whisperEngine.loadModel(target)
        }
        return valid
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(64 * 1024)
            var bytesRead: Int
            while (fis.read(buf).also { bytesRead = it } != -1) {
                digest.update(buf, 0, bytesRead)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
