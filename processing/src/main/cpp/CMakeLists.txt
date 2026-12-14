cmake_minimum_required(VERSION 3.22.1)
project(sona_demucs CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(TP ${CMAKE_CURRENT_SOURCE_DIR}/third_party)
file(GLOB DEMUCS_SOURCES ${TP}/demucs.cpp/src/*.cpp)

# demucs.cpp core, built as a static lib shared by the JNI library and the optional benchmark.
add_library(demucs_core STATIC ${DEMUCS_SOURCES})
target_include_directories(demucs_core SYSTEM PUBLIC ${TP}/eigen)
target_include_directories(demucs_core PUBLIC ${TP}/demucs.cpp/src)
# Always optimize (even in Debug builds: -O0 Eigen is unusably slow). Upstream release flags minus -march=native.
target_compile_options(demucs_core PUBLIC
        -O3 -fno-math-errno -freciprocal-math -fno-signed-zeros -fno-trapping-math
        -fopenmp -w)
target_compile_definitions(demucs_core PUBLIC NDEBUG EIGEN_NO_DEBUG)
target_link_options(demucs_core PUBLIC -fopenmp -static-openmp)

add_library(sona_demucs SHARED sona_demucs_jni.cpp)
target_link_libraries(sona_demucs PRIVATE demucs_core log)
target_link_options(sona_demucs PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)

# Standalone benchmark executable (not built by Gradle): cmake -DSONA_DEMUCS_BENCH=ON ...
option(SONA_DEMUCS_BENCH "Build the demucs benchmark executable" OFF)
if (SONA_DEMUCS_BENCH)
    add_executable(demucs_bench bench/demucs_bench.cpp)
    target_include_directories(demucs_bench PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_link_libraries(demucs_bench PRIVATE demucs_core)
endif ()
