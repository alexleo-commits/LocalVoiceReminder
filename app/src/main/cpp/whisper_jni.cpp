#include <jni.h>
#include <android/log.h>
#include <string>
#include <vector>
#include <cstring>

// ============================================================================
// ПРИМЕЧАНИЕ ПО ВЕРСИЯМ WHISPER.CPP:
// Начиная с whisper.cpp v1.6.x - v1.7.x (2024-2026), публичный заголовок
// перенесён из корня репозитория в "whisper.cpp/include/whisper.h",
// а бэкенд ggml вынесен в "whisper.cpp/ggml/include/ggml.h".
// В CMakeLists.txt добавлены оба пути (${WHISPER_DIR}/include и ${WHISPER_DIR}),
// поэтому #include "whisper.h" работает без правок независимо от релиза.
//
// Как проверить актуальные сигнатуры в вашей копии whisper.cpp:
// 1. Откройте app/src/main/cpp/whisper.cpp/include/whisper.h
// 2. Проверьте наличие функций:
//    - whisper_context_default_params()
//    - whisper_init_from_file_with_params(const char * path_model, struct whisper_context_params params)
//    - whisper_full_default_params(enum whisper_sampling_strategy strategy)
//    - whisper_full(struct whisper_context * ctx, struct whisper_full_params params, const float * samples, int n_samples)
//    - whisper_full_n_segments(struct whisper_context * ctx)
//    - whisper_full_get_segment_text(struct whisper_context * ctx, int i_segment)
//    - whisper_free(struct whisper_context * ctx)
// ============================================================================
#include "whisper.h"

#define LOG_TAG "WhisperJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

extern "C" {

/**
 * Инициализирует контекст whisper.cpp из .bin файла модели.
 * Возвращает указатель (jlong) на struct whisper_context или 0 при ошибке.
 */
JNIEXPORT jlong JNICALL
Java_com_localvoice_reminder_nativebridge_WhisperEngine_nativeInit(
        JNIEnv *env,
        jobject /* thiz */,
        jstring jModelPath) {
    if (jModelPath == nullptr) {
        LOGE("Model path is null");
        return 0L;
    }

    const char *modelPath = env->GetStringUTFChars(jModelPath, nullptr);
    if (modelPath == nullptr) {
        LOGE("Failed to get UTF chars for modelPath");
        return 0L;
    }

    LOGI("Initializing whisper context from: %s", modelPath);

    struct whisper_context_params cparams = whisper_context_default_params();
    // Используем CPU (ARM NEON), GPU отключён для стабильности на всех ревизиях Note 20
    cparams.use_gpu = false;

    struct whisper_context *ctx = whisper_init_from_file_with_params(modelPath, cparams);
    env->ReleaseStringUTFChars(jModelPath, modelPath);

    if (ctx == nullptr) {
        LOGE("Failed to initialize whisper_context!");
        return 0L;
    }

    LOGI("Whisper context initialized successfully: %p", ctx);
    return reinterpret_cast<jlong>(ctx);
}

/**
 * Выполняет инференс на PCM FloatArray (16 kHz, mono, нормализованный [-1.0, 1.0]).
 * Жёстко задаёт язык "ru" и translate = false согласно ТЗ.
 */
JNIEXPORT jstring JNICALL
Java_com_localvoice_reminder_nativebridge_WhisperEngine_nativeTranscribe(
        JNIEnv *env,
        jobject /* thiz */,
        jlong contextPtr,
        jfloatArray jAudioData,
        jint nThreads) {
    if (contextPtr == 0L) {
        LOGE("nativeTranscribe called with null contextPtr");
        return env->NewStringUTF("");
    }
    if (jAudioData == nullptr) {
        LOGE("nativeTranscribe called with null audioData");
        return env->NewStringUTF("");
    }

    jsize nSamples = env->GetArrayLength(jAudioData);
    if (nSamples <= 0) {
        LOGI("Empty audio buffer (0 samples)");
        return env->NewStringUTF("");
    }

    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);

    std::vector<float> pcmf32(static_cast<size_t>(nSamples));
    env->GetFloatArrayRegion(jAudioData, 0, nSamples, pcmf32.data());

    // Настройка параметров декодирования: жадный поиск (GREEDY) для минимальной задержки
    struct whisper_full_params wparams = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    wparams.print_realtime   = false;
    wparams.print_progress   = false;
    wparams.print_timestamps = false;
    wparams.print_special    = false;
    wparams.translate        = false;       // Строго без перевода на английский
    wparams.language         = "ru";        // Жёстко русский язык
    wparams.detect_language  = false;
    wparams.n_threads        = (nThreads > 0) ? nThreads : 4;
    wparams.offset_ms        = 0;
    wparams.duration_ms      = 0;
    wparams.no_context       = true;        // Каждый голосовой ввод независим
    wparams.single_segment   = false;
    wparams.suppress_blank   = true;
    // В свежих версиях whisper.cpp поле suppress_non_speech_tokens может называться suppress_nst
    wparams.suppress_nst     = true;

    LOGI("Running whisper_full on %d samples with %d threads...", nSamples, wparams.n_threads);
    int ret = whisper_full(ctx, wparams, pcmf32.data(), static_cast<int>(nSamples));
    if (ret != 0) {
        LOGE("whisper_full failed with error code: %d", ret);
        return env->NewStringUTF("");
    }

    const int nSegments = whisper_full_n_segments(ctx);
    std::string resultText;
    for (int i = 0; i < nSegments; ++i) {
        const char *segText = whisper_full_get_segment_text(ctx, i);
        if (segText != nullptr) {
            resultText += segText;
        }
    }

    LOGI("Transcription completed (%d segments): %s", nSegments, resultText.c_str());
    return env->NewStringUTF(resultText.c_str());
}

/**
 * Освобождает нативный контекст whisper_context и память модели.
 */
JNIEXPORT void JNICALL
Java_com_localvoice_reminder_nativebridge_WhisperEngine_nativeFree(
        JNIEnv * /* env */,
        jobject /* thiz */,
        jlong contextPtr) {
    if (contextPtr != 0L) {
        auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
        LOGI("Freeing whisper context: %p", ctx);
        whisper_free(ctx);
    }
}

} // extern "C"
