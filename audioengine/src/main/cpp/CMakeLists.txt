cmake_minimum_required(VERSION 3.22.1)
project(sona_audio LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(oboe REQUIRED CONFIG)

add_library(sona_audio SHARED
        engine.cpp
        jni_bridge.cpp)

# Vendored header-only DSP (see third_party/README.md). SYSTEM silences their warnings.
target_include_directories(sona_audio SYSTEM PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}/third_party/signalsmith-stretch/include
        ${CMAKE_CURRENT_SOURCE_DIR}/third_party/signalsmith-linear/include)

# The stretcher is far too slow unoptimized, so optimize even in debug builds.
target_compile_options(sona_audio PRIVATE -O2 -Wall -Wextra)

target_link_libraries(sona_audio PRIVATE oboe::oboe android log)
