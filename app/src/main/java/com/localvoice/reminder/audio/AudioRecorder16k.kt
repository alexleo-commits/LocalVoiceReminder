package com.localvoice.reminder.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Режимы авто-остановки записи по тишине.
 */
enum class SilenceTimeoutMode(val seconds: Int, val label: String) {
    TWO_SECONDS(2, "2 сек тишины"),
    THREE_SECONDS(3, "3 сек тишины"),
    MANUAL_ONLY(0, "Только по кнопке Стоп");

    companion object {
        fun fromSeconds(sec: Int): SilenceTimeoutMode =
            entries.find { it.seconds == sec } ?: TWO_SECONDS
    }
}

enum class StopReason {
    MANUAL,
    SILENCE_TIMEOUT,
    MAX_DURATION_LIMIT,
    ERROR
}

data class RecordingResult(
    val samples: FloatArray,
    val stopReason: StopReason,
    val durationMs: Long
)

/**
 * Захват аудио через AudioRecord в формате PCM 16 kHz, mono, 16-bit -> FloatArray.
 * Поддерживает детектор тишины по RMS и лимит длительности 10 минут.
 */
class AudioRecorder16k {

    companion object {
        private const val TAG = "AudioRecorder16k"
        const val SAMPLE_RATE = 16000
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT

        // Порог RMS для тишины (в шкале 16-bit PCM [-32768..32767]).
        // Константа по умолчанию для микрофона Samsung Galaxy Note 20 без калибровки в v1.
        const val SILENCE_RMS_THRESHOLD = 450.0

        // Максимальная длительность записи: 10 минут (600 000 мс)
        const val MAX_RECORDING_DURATION_MS = 10 * 60 * 1000L

        // Минимальное время перед срабатыванием детектора тишины, чтобы пользователь успел начать говорить
        private const val INITIAL_GRACE_PERIOD_MS = 1200L
    }

    @Volatile
    private var stopRequested = false

    private val _currentRms = MutableStateFlow(0f)
    val currentRms: StateFlow<Float> = _currentRms.asStateFlow()

    private val _elapsedMs = MutableStateFlow(0L)
    val elapsedMs: StateFlow<Long> = _elapsedMs.asStateFlow()

    fun stop() {
        stopRequested = true
    }

    /**
     * Запускает блокирующий цикл чтения с микрофона на Dispatchers.IO.
     * Требует заранее выданного разрешения android.permission.RECORD_AUDIO.
     */
    @SuppressLint("MissingPermission")
    suspend fun record(silenceMode: SilenceTimeoutMode): RecordingResult = withContext(Dispatchers.IO) {
        stopRequested = false
        _currentRms.value = 0f
        _elapsedMs.value = 0L

        val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        if (minBufferSize == AudioRecord.ERROR || minBufferSize == AudioRecord.ERROR_BAD_VALUE) {
            Log.e(TAG, "Invalid minBufferSize: $minBufferSize")
            return@withContext RecordingResult(FloatArray(0), StopReason.ERROR, 0L)
        }

        // Читаем чанками по ~100 мс (1600 сэмплов = 3200 байт) для точного расчёта RMS и тишины
        val chunkSamples = SAMPLE_RATE / 10
        val bufferSize = maxOf(minBufferSize * 2, chunkSamples * 2 * 4)

        val audioRecord = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                bufferSize
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to construct AudioRecord", e)
            return@withContext RecordingResult(FloatArray(0), StopReason.ERROR, 0L)
        }

        if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord failed to initialize")
            audioRecord.release()
            return@withContext RecordingResult(FloatArray(0), StopReason.ERROR, 0L)
        }

        val pcmOutputStream = ByteArrayOutputStream(SAMPLE_RATE * 2 * 10)
        val readBuffer = ShortArray(chunkSamples)
        val byteBuffer = ByteBuffer.allocate(chunkSamples * 2).order(ByteOrder.LITTLE_ENDIAN)

        var stopReason = StopReason.MANUAL
        val startTime = SystemClock.elapsedRealtime()
        var lastSpeechTime = startTime
        var hasDetectedSpeech = false

        try {
            audioRecord.startRecording()
            Log.i(TAG, "Recording started (mode=${silenceMode.name})")

            while (isActive && !stopRequested) {
                val now = SystemClock.elapsedRealtime()
                val elapsed = now - startTime
                _elapsedMs.value = elapsed

                if (elapsed >= MAX_RECORDING_DURATION_MS) {
                    Log.i(TAG, "Max recording duration (10 min) reached")
                    stopReason = StopReason.MAX_DURATION_LIMIT
                    break
                }

                val readCount = audioRecord.read(readBuffer, 0, readBuffer.size)
                if (readCount > 0) {
                    byteBuffer.clear()
                    var sumSquares = 0.0
                    for (i in 0 until readCount) {
                        val s = readBuffer[i]
                        byteBuffer.putShort(s)
                        sumSquares += s.toDouble() * s.toDouble()
                    }
                    pcmOutputStream.write(byteBuffer.array(), 0, readCount * 2)

                    val rms = sqrt(sumSquares / readCount)
                    _currentRms.value = rms.toFloat()

                    if (rms >= SILENCE_RMS_THRESHOLD) {
                        hasDetectedSpeech = true
                        lastSpeechTime = now
                    } else if (silenceMode != SilenceTimeoutMode.MANUAL_ONLY) {
                        val silenceTimeoutMs = silenceMode.seconds * 1000L
                        // Авто-стоп срабатывает либо после обнаружения речи и паузы N сек,
                        // либо если пользователь молчит дольше (grace period + N сек)
                        val referenceTime = if (hasDetectedSpeech) lastSpeechTime else (startTime + INITIAL_GRACE_PERIOD_MS)
                        if (now > referenceTime && (now - referenceTime) >= silenceTimeoutMs) {
                            Log.i(TAG, "Silence timeout (${silenceMode.seconds}s) triggered")
                            stopReason = StopReason.SILENCE_TIMEOUT
                            break
                        }
                    }
                } else if (readCount < 0) {
                    Log.e(TAG, "AudioRecord.read error: $readCount")
                    stopReason = StopReason.ERROR
                    break
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error during recording loop", e)
            stopReason = StopReason.ERROR
        } finally {
            try {
                if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping AudioRecord", e)
            }
            audioRecord.release()
            _currentRms.value = 0f
        }

        val totalDuration = SystemClock.elapsedRealtime() - startTime
        val rawBytes = pcmOutputStream.toByteArray()
        val sampleCount = rawBytes.size / 2
        val floatSamples = FloatArray(sampleCount)
        val shortView = ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()

        for (i in 0 until sampleCount) {
            floatSamples[i] = (shortView.get(i) / 32768.0f).coerceIn(-1.0f, 1.0f)
        }

        Log.i(TAG, "Recording finished: samples=$sampleCount, durationMs=$totalDuration, reason=$stopReason")
        RecordingResult(
            samples = floatSamples,
            stopReason = stopReason,
            durationMs = totalDuration
        )
    }
}
