cmake_minimum_required(VERSION 3.22.1)
project(nexo4k_native LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

add_library(
    nexo4k_native
    SHARED
    photo_types.hpp
    photo_parallel.hpp
    photo_filters.hpp
    model_registry.hpp
    model_registry.cpp
    photo_upscale.cpp
    photo_hdr.cpp
    photo_engine.cpp
    video_engine.hpp
    video_engine.cpp
    nexo_jni.cpp
)

target_compile_options(
    nexo4k_native
    PRIVATE
    -O3
    -fno-fast-math
    -ffp-contract=off
    -Wall
    -Wextra
)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_options(
        nexo4k_native
        PRIVATE
        -mtune=cortex-a78
        -ftree-vectorize
        -funroll-loops
        -fno-math-errno
    )
endif()

target_include_directories(
    nexo4k_native
    PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
)

find_library(log-lib log)
find_library(jnigraphics-lib jnigraphics)

target_link_libraries(
    nexo4k_native
    PRIVATE
    ${jnigraphics-lib}
    ${log-lib}
)

# Android 15/16+ 16 KB page size compliance (matches Play policy requirement)
target_link_options(
    nexo4k_native
    PRIVATE
    "-Wl,-z,max-page-size=16384"
)

