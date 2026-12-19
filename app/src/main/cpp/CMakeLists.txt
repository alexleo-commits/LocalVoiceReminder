cmake_minimum_required(VERSION 3.22.1)
project(whisper_jni LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)

# Путь к скопированному репозиторию whisper.cpp (включая подкаталог ggml/)
set(WHISPER_DIR ${CMAKE_CURRENT_SOURCE_DIR}/whisper.cpp)

# Проверка наличия исходников whisper.cpp
if(NOT EXISTS "${WHISPER_DIR}/CMakeLists.txt")
    message(FATAL_ERROR
        "Исходники whisper.cpp не найдены в ${WHISPER_DIR}! "
        "Скопируйте содержимое репозитория ggerganov/whisper.cpp (включая папку ggml) в app/src/main/cpp/whisper.cpp/"
    )
endif()

# Отключаем сборку примеров, тестов и лишних бэкендов (используем CPU + ARM NEON на Galaxy Note 20)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
set(GGML_CUDA OFF CACHE BOOL "" FORCE)
set(GGML_METAL OFF CACHE BOOL "" FORCE)
set(GGML_BLAS OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)

# Включаем оптимизации ARMv8 / NEON для Samsung Galaxy Note 20 (Exynos 990 / Snapdragon 865+)
if(${ANDROID_ABI} STREQUAL "arm64-v8a")
    add_compile_options(-march=armv8.2-a+fp16+dotprod -O3 -DNDEBUG)
endif()

# Подключаем CMake-проект whisper.cpp (он автоматически соберёт таргеты whisper и ggml)
add_subdirectory(${WHISPER_DIR} ${CMAKE_CURRENT_BINARY_DIR}/whisper_build)

# Собираем нашу JNI-библиотеку libwhisper_jni.so
add_library(whisper_jni SHARED
    whisper_jni.cpp
)

# Заголовки whisper.cpp (в свежих версиях лежат в include/, в более ранних — в корне whisper.cpp/)
target_include_directories(whisper_jni PRIVATE
    ${WHISPER_DIR}/include
    ${WHISPER_DIR}
    ${WHISPER_DIR}/ggml/include
    ${WHISPER_DIR}/ggml/src
)

find_library(LOG_LIB log)
find_library(ANDROID_LIB android)

target_link_libraries(whisper_jni
    whisper
    ${LOG_LIB}
    ${ANDROID_LIB}
)
