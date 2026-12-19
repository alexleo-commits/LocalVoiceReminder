package com.localvoice.reminder.nativebridge

import android.util.Log
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/**
 * Потокобезопасная обёртка над JNI-мостом whisper.cpp.
 * Весь нативный инференс и инициализация выполняются строго на выделенном однопоточном исполнителе.
 */
class WhisperEngine {

    companion object {
        private const val TAG = "WhisperEngine"

        init {
            System.loadLibrary("whisper_jni")
        }
    }

    // Выделенный однопоточный диспетчер для нативных вызовов whisper.cpp
    private val whisperDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "WhisperNativeThread").apply {
            priority = Thread.NORM_PRIORITY + 1
        }
    }.asCoroutineDispatcher()

    private val mutex = Mutex()
    private var contextPtr: Long = 0L
    private var loadedModelPath: String? = null

    private external fun nativeInit(modelPath: String): Long
    private external fun nativeTranscribe(contextPtr: Long, audioData: FloatArray, nThreads: Int): String
    private external fun nativeFree(contextPtr: Long)

    /**
     * Загружает модель в память. Если та же модель уже загружена — повторная инициализация не требуется.
     * Возвращает true при успешной инициализации.
     */
    suspend fun loadModel(modelFile: File): Boolean = mutex.withLock {
        withContext(whisperDispatcher) {
            if (!modelFile.exists() || !modelFile.isFile || modelFile.length() <= 0L) {
                Log.e(TAG, "Model file does not exist or empty: ${modelFile.absolutePath}")
                return@withContext false
            }

            if (contextPtr != 0L && loadedModelPath == modelFile.absolutePath) {
                return@withContext true
            }

            if (contextPtr != 0L) {
                nativeFree(contextPtr)
                contextPtr = 0L
                loadedModelPath = null
            }

            val ptr = nativeInit(modelFile.absolutePath)
            if (ptr != 0L) {
                contextPtr = ptr
                loadedModelPath = modelFile.absolutePath
                Log.i(TAG, "Model loaded successfully: ${modelFile.name}")
                true
            } else {
                Log.e(TAG, "Failed to load model: ${modelFile.name}")
                false
            }
        }
    }

    /**
     * Быстрая проверка валидности файла модели путём пробной инициализации в whisper.cpp.
     * Используется для верификации скачанных и ручных .bin файлов.
     */
    suspend fun validateModelFile(modelFile: File): Boolean = mutex.withLock {
        withContext(whisperDispatcher) {
            if (!modelFile.exists() || modelFile.length() < 1024L) return@withContext false
            // Если эта модель уже активно загружена — она валидна
            if (contextPtr != 0L && loadedModelPath == modelFile.absolutePath) {
                return@withContext true
            }
            val testPtr = nativeInit(modelFile.absolutePath)
            if (testPtr != 0L) {
                nativeFree(testPtr)
                true
            } else {
                false
            }
        }
    }

    /**
     * Распознаёт речь из массива аудиосэмплов (16 kHz, mono, float [-1.0..1.0]).
     */
    suspend fun transcribe(samples: FloatArray): String = mutex.withLock {
        withContext(whisperDispatcher) {
            if (contextPtr == 0L) {
                Log.e(TAG, "Cannot transcribe: model is not loaded")
                return@withContext ""
            }
            if (samples.isEmpty()) {
                return@withContext ""
            }

            // Для Galaxy Note 20 (8 ядер) оптимально использовать 4 производительных потока
            val optimalThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            val rawText = nativeTranscribe(contextPtr, samples, optimalThreads)
            cleanWhisperArtifacts(rawText)
        }
    }

    /**
     * Очищает служебные токены whisper вроде [Музыка], [Шум], (тишина) и лишние пробелы.
     */
    private fun cleanWhisperArtifacts(raw: String): String {
        val noBrackets = raw
            .replace(Regex("\[[^\]]*\]"), " ")
            .replace(Regex("\([^)]*\)"), " ")
            .replace(Regex("\*[^*]*\*"), " ")
        val normalized = noBrackets.replace(Regex("\s+"), " ").trim()
        // Если после удаления шумовых маркеров остались только знаки препинания
        if (normalized.none { it.isLetterOrDigit() }) {
            return ""
        }
        return normalized
    }

    suspend fun release() = mutex.withLock {
        withContext(whisperDispatcher) {
            if (contextPtr != 0L) {
                nativeFree(contextPtr)
                contextPtr = 0L
                loadedModelPath = null
            }
        }
    }
}
