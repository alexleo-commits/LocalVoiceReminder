# Пошаговая инструкция сборки APK в Android Studio (Samsung Galaxy Note 20)

## 1. Подготовка среды разработчика
Убедитесь в Android Studio (`Tools -> SDK Manager`):
1. **Android SDK Platform**: Android 15 (API 35) или Android 13+ (API 33).
2. **SDK Tools**:
   - **NDK (Side by side)**: версия `27.1.12297006` (или сверьте с `gradle/libs.versions.toml`).
   - **CMake**: версия `3.22.1`.

## 2. Размещение исходников `whisper.cpp` (КРИТИЧЕСКИЙ ШАГ)
Сборка C++ осуществляется напрямую из исходников через CMake без shell-скриптов (работает идентично на Windows и Ubuntu):
1. Скачайте или склонируйте официальный репозиторий `ggerganov/whisper.cpp` (рекомендуется стабильный тег релиза, например `v1.5.4` или `v1.7.x`).
2. Скопируйте **всё содержимое репозитория `whisper.cpp` целиком** (включая корневой `CMakeLists.txt`, папки `src/`, `include/`, и обязательно вложенную папку **`ggml/`**) в директорию:
   `LocalVoiceReminder/app/src/main/cpp/whisper.cpp/`
3. Проверьте контрольный путь: файл `app/src/main/cpp/whisper.cpp/CMakeLists.txt` и директория `app/src/main/cpp/whisper.cpp/ggml/` должны существовать.

## 3. Проверка `CMakeLists.txt` и `abiFilters`
1. Откройте `app/build.gradle.kts` и убедитесь, что заданы:
   - `abiFilters += listOf("arm64-v8a")` (целевая архитектура Samsung Galaxy Note 20).
   - `packaging { jniLibs { useLegacyPackaging = true } }`.
2. Откройте `app/src/main/cpp/CMakeLists.txt`:
   - Подключены оба пути заголовков (`${WHISPER_DIR}/include` и `${WHISPER_DIR}`), что обеспечивает совместимость со старыми и новыми версиями `whisper.cpp`.
   - При возникновении ошибки компиляции в `whisper_jni.cpp` на строке `wparams.suppress_nst = true;` (если используется более старая версия `whisper.cpp` до переименования поля) замените её на `wparams.suppress_non_speech_tokens = true;`.

## 4. Запуск Unit-тестов и сборка APK
1. Выполните **Sync Project with Gradle Files** в Android Studio.
2. Запустите unit-тесты парсера `RussianDateTimeParserTest` (ПКМ по файлу -> `Run 'RussianDateTimeParserTest'`) или через Gradle-задачу `testDebugUnitTest`.
3. Соберите APK через меню Android Studio:
   **Build -> Build Bundle(s) / APK(s) -> Build APK(s)**.
4. Готовый APK для установки на Samsung Galaxy Note 20 находится в:
   `app/build/outputs/apk/debug/app-debug.apk`.
5. После первого скачивания официальных моделей (`ggml-base.bin` и `ggml-small.bin`) вычислите их SHA-256 и впишите в константы `EXPECTED_SHA256_BASE` и `EXPECTED_SHA256_SMALL` в файле `ModelDownloader.kt`.
