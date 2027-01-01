cmake_minimum_required(VERSION 3.22.1)
project(clearmusic_audio LANGUAGES C CXX)

set(RUBBERBAND_DIR ${CMAKE_CURRENT_SOURCE_DIR}/rubberband)

add_library(
    clearmusic_audio
    SHARED
    rubberband_jni.cpp
    ${RUBBERBAND_DIR}/single/RubberBandSingle.cpp
)

target_include_directories(
    clearmusic_audio
    PRIVATE
    ${RUBBERBAND_DIR}
    ${RUBBERBAND_DIR}/rubberband
    ${RUBBERBAND_DIR}/src
)

target_compile_features(clearmusic_audio PRIVATE cxx_std_17)

target_compile_options(
    clearmusic_audio
    PRIVATE
    -O3
    -fvisibility=hidden
    -Wno-unused-variable
    -Wno-unused-parameter
    -Wno-sign-compare
)

# Android 15/16+ requires 16 KB ELF page alignment on arm64-v8a
target_link_options(
    clearmusic_audio
    PRIVATE
    -Wl,-z,max-page-size=16384
)

find_library(log-lib log)

target_link_libraries(
    clearmusic_audio
    PRIVATE
    ${log-lib}
)
