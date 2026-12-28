cmake_minimum_required(VERSION 3.22.1)
project(nexo4k_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

include(FetchContent)

# Configure ggml & stable-diffusion.cpp for Android static linking into libnexo4k_native.so
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(SD_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(SD_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(SD_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(SD_BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(SD_BUILD_SHARED_GGML_LIB OFF CACHE BOOL "" FORCE)
set(SD_BUILD_PCH OFF CACHE BOOL "" FORCE)

set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)
set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
set(GGML_AVX OFF CACHE BOOL "" FORCE)
set(GGML_AVX2 OFF CACHE BOOL "" FORCE)
set(GGML_FMA OFF CACHE BOOL "" FORCE)
set(GGML_F16C OFF CACHE BOOL "" FORCE)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
endif()

# Locate Android NDK bundled glslc host shader compiler across host OS folders
file(GLOB _NEXO_NDK_GLSLC_DIRS "${ANDROID_NDK}/shader-tools/*")
find_program(HOST_GLSLC glslc
    HINTS ${_NEXO_NDK_GLSLC_DIRS}
    NO_CMAKE_FIND_ROOT_PATH
)

# Enable Vulkan SPIR-V shader compilation automatically on GitHub Actions CI
# or when explicitly requested via -DNEXO_ENABLE_SD_VULKAN=ON.
if(DEFINED ENV{GITHUB_ACTIONS})
    set(_NEXO_DEFAULT_GPU_BUILDS ON)
else()
    set(_NEXO_DEFAULT_GPU_BUILDS OFF)
endif()
option(NEXO_ENABLE_SD_VULKAN "Build ggml-vulkan SPIR-V shaders for GPU SD 1.5 acceleration" ${_NEXO_DEFAULT_GPU_BUILDS})
option(NEXO_ENABLE_NCNN "Fetch & link prebuilt Tencent/ncnn Android Vulkan FP16 for Real-ESRGAN" ${_NEXO_DEFAULT_GPU_BUILDS})
option(NEXO_ENABLE_LIBRAW "Fetch & build LibRaw 0.21.3 for RAW DNG/CR2/NEF/ARW decoding" ${_NEXO_DEFAULT_GPU_BUILDS})

set(NEXO_HAVE_SD_VULKAN OFF)
if(NEXO_ENABLE_SD_VULKAN AND ANDROID AND (ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64"))
    find_library(ANDROID_VULKAN_LIBRARY vulkan)
    if(ANDROID_VULKAN_LIBRARY AND HOST_GLSLC)
        FetchContent_Declare(vulkan_headers
            URL https://codeload.github.com/KhronosGroup/Vulkan-Headers/tar.gz/v1.4.363
            URL_HASH SHA256=cbaf687d3c59b9666fe080e7f8396b6b4f4d344a768ee6b337c59852f4526b68
        )
        FetchContent_Declare(spirv_headers
            URL https://codeload.github.com/KhronosGroup/SPIRV-Headers/tar.gz/vulkan-sdk-1.4.341.0
            URL_HASH SHA256=cab0a654c4917e16367483296b44cdb1d614e3120c721beafcd37e3a8580486c
        )
        FetchContent_MakeAvailable(vulkan_headers spirv_headers)
        set(Vulkan_INCLUDE_DIR "${vulkan_headers_SOURCE_DIR}/include" CACHE PATH "" FORCE)
        set(Vulkan_LIBRARY "${ANDROID_VULKAN_LIBRARY}" CACHE FILEPATH "" FORCE)
        set(Vulkan_GLSLC_EXECUTABLE "${HOST_GLSLC}" CACHE FILEPATH "" FORCE)
        file(MAKE_DIRECTORY "${CMAKE_BINARY_DIR}/spirv-config")
        file(WRITE "${CMAKE_BINARY_DIR}/spirv-config/SPIRV-HeadersConfig.cmake" "set(SPIRV-Headers_FOUND TRUE)\n")
        set(SPIRV-Headers_DIR "${CMAKE_BINARY_DIR}/spirv-config")
        include_directories("${spirv_headers_SOURCE_DIR}/include")
        set(GGML_VULKAN ON CACHE BOOL "" FORCE)
        set(SD_VULKAN ON CACHE BOOL "" FORCE)
        set(NEXO_HAVE_SD_VULKAN ON)
        message(STATUS "Nexo4K: SD_VULKAN enabled (glslc=${HOST_GLSLC})")
    else()
        set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
        set(SD_VULKAN OFF CACHE BOOL "" FORCE)
        message(STATUS "Nexo4K: glslc or libvulkan not found, building SD CPU NEON backend")
    endif()
else()
    set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
    set(SD_VULKAN OFF CACHE BOOL "" FORCE)
endif()

FetchContent_Declare(
    stablediffusion
    GIT_REPOSITORY https://github.com/leejet/stable-diffusion.cpp.git
    GIT_TAG master
    GIT_SHALLOW TRUE
    GIT_SUBMODULES "ggml"
)
FetchContent_GetProperties(stablediffusion)
if(NOT stablediffusion_POPULATED)
    FetchContent_Populate(stablediffusion)
endif()

# Ensure Android Vulkan-Hpp dynamic dispatcher resolves Vulkan 1.1 physical device calls
# AND initializes device-level function pointers right after logical device creation.
# Without VULKAN_HPP_DEFAULT_DISPATCHER.init(device->device), Android ICDs (e.g. Adreno/Mali)
# can leave device-level/extension pointers null -> SIGSEGV (pc=0x0) after "Initializing backend: Vulkan0".
if(NEXO_HAVE_SD_VULKAN AND EXISTS "${stablediffusion_SOURCE_DIR}/ggml/src/ggml-vulkan/ggml-vulkan.cpp")
    set(sd_vulkan_src "${stablediffusion_SOURCE_DIR}/ggml/src/ggml-vulkan/ggml-vulkan.cpp")
    file(READ "${sd_vulkan_src}" sd_vulkan_orig)
    set(sd_vulkan_patched "${sd_vulkan_orig}")

    # 1. Resolve direct Vulkan 1.1 calls through the instance dispatcher (safe on Android API 24/26+).
    set(_nexo_vk11_patched 0)
    foreach(_vk_fn IN ITEMS
        vkGetPhysicalDeviceFeatures2
        vkGetPhysicalDeviceProperties2
        vkGetPhysicalDeviceMemoryProperties2
    )
        set(_vk_before "${sd_vulkan_patched}")
        string(REPLACE
            "    ${_vk_fn}("
            "    VULKAN_HPP_DEFAULT_DISPATCHER.${_vk_fn}("
            sd_vulkan_patched "${sd_vulkan_patched}")
        string(REPLACE
            "\t${_vk_fn}("
            "\tVULKAN_HPP_DEFAULT_DISPATCHER.${_vk_fn}("
            sd_vulkan_patched "${sd_vulkan_patched}")
        if(NOT _vk_before STREQUAL sd_vulkan_patched)
            math(EXPR _nexo_vk11_patched "${_nexo_vk11_patched} + 1")
        endif()
    endforeach()

    # 2. Bind VULKAN_HPP_DEFAULT_DISPATCHER to the created logical VkDevice
    #    (aligned with upstream ggml-org/llama.cpp PR #28593 fix for null device-level pointers).
    set(_nexo_dev_init_status "already-present")
    if(NOT sd_vulkan_patched MATCHES "VULKAN_HPP_DEFAULT_DISPATCHER\\.init\\([ \t]*device->device[ \t]*\\)")
        string(REGEX REPLACE
            "([ \t]*)(device->device[ \t]*=[ \t]*device->physical_device\\.createDevice\\([^;\r\n]+\\);)"
            "\\1\\2\n\\1// Nexo4K Android Vulkan fix: populate device-level function pointers via vkGetDeviceProcAddr\n\\1VULKAN_HPP_DEFAULT_DISPATCHER.init(device->device);"
            sd_vulkan_patched "${sd_vulkan_patched}")
        if(sd_vulkan_patched MATCHES "VULKAN_HPP_DEFAULT_DISPATCHER\\.init\\(device->device\\)")
            set(_nexo_dev_init_status "patched-device->device")
        elseif(NOT sd_vulkan_patched MATCHES "VULKAN_HPP_DEFAULT_DISPATCHER\\.init\\([ \t]*ctx->device\\.lock\\(\\)->device[ \t]*\\)")
            string(REGEX REPLACE
                "([ \t]*)(ctx->device\\.lock\\(\\)->device[ \t]*=[ \t]*ctx->device\\.lock\\(\\)->physical_device\\.createDevice\\([^;\r\n]+\\);)"
                "\\1\\2\n\\1// Nexo4K Android Vulkan fix: populate device-level function pointers via vkGetDeviceProcAddr\n\\1VULKAN_HPP_DEFAULT_DISPATCHER.init(ctx->device.lock()->device);"
                sd_vulkan_patched "${sd_vulkan_patched}")
            if(sd_vulkan_patched MATCHES "VULKAN_HPP_DEFAULT_DISPATCHER\\.init\\(ctx->device\\.lock\\(\\)->device\\)")
                set(_nexo_dev_init_status "patched-ctx->device")
            else()
                set(_nexo_dev_init_status "UNMATCHED")
                string(REGEX MATCH "[^\r\n]*createDevice\\([^\r\n]*" _nexo_cd_sample "${sd_vulkan_patched}")
                message(WARNING "Nexo4K-VK: Could not patch createDevice! First match in ggml-vulkan.cpp: ${_nexo_cd_sample}")
            endif()
        endif()
    endif()

    # 3. Guard buffer_device_address when vkGetBufferDeviceAddress is still null and emit
    #    one diagnostic line into logcat (via GGML_LOG_INFO -> Nexo4KSD) for Android triage.
    set(_nexo_diag_status "skipped")
    if(NOT sd_vulkan_patched MATCHES "Nexo4K-VK dispatch:"
       AND sd_vulkan_patched MATCHES "VULKAN_HPP_DEFAULT_DISPATCHER\\.init\\(device->device\\);")
        if(sd_vulkan_patched MATCHES "device->buffer_device_address")
            string(REPLACE
                "VULKAN_HPP_DEFAULT_DISPATCHER.init(device->device);"
                "VULKAN_HPP_DEFAULT_DISPATCHER.init(device->device);\n    if (!VULKAN_HPP_DEFAULT_DISPATCHER.vkGetBufferDeviceAddress) { device->buffer_device_address = false; }\n    GGML_LOG_INFO(\"Nexo4K-VK dispatch: bda=%d pfn_bda=0x%llx pfn_q2=0x%llx pfn_buf=0x%llx pfn_p2=0x%llx\\n\", (int)device->buffer_device_address, (unsigned long long)(size_t)VULKAN_HPP_DEFAULT_DISPATCHER.vkGetBufferDeviceAddress, (unsigned long long)(size_t)VULKAN_HPP_DEFAULT_DISPATCHER.vkGetDeviceQueue2, (unsigned long long)(size_t)VULKAN_HPP_DEFAULT_DISPATCHER.vkCreateBuffer, (unsigned long long)(size_t)VULKAN_HPP_DEFAULT_DISPATCHER.vkGetPhysicalDeviceProperties2);"
                sd_vulkan_patched "${sd_vulkan_patched}")
            set(_nexo_diag_status "injected-with-bda-guard")
        else()
            string(REPLACE
                "VULKAN_HPP_DEFAULT_DISPATCHER.init(device->device);"
                "VULKAN_HPP_DEFAULT_DISPATCHER.init(device->device);\n    GGML_LOG_INFO(\"Nexo4K-VK dispatch: bda=-1 pfn_bda=0x%llx pfn_q2=0x%llx pfn_buf=0x%llx pfn_p2=0x%llx\\n\", (unsigned long long)(size_t)VULKAN_HPP_DEFAULT_DISPATCHER.vkGetBufferDeviceAddress, (unsigned long long)(size_t)VULKAN_HPP_DEFAULT_DISPATCHER.vkGetDeviceQueue2, (unsigned long long)(size_t)VULKAN_HPP_DEFAULT_DISPATCHER.vkCreateBuffer, (unsigned long long)(size_t)VULKAN_HPP_DEFAULT_DISPATCHER.vkGetPhysicalDeviceProperties2);"
                sd_vulkan_patched "${sd_vulkan_patched}")
            set(_nexo_diag_status "injected-no-bda-field")
        endif()
    elseif(sd_vulkan_patched MATCHES "Nexo4K-VK dispatch:")
        set(_nexo_diag_status "already-present")
    endif()

    # 4. Redirect compute pipeline creation failures from std::cerr (/dev/null on Android)
    #    to GGML_LOG_ERROR so logcat shows the exact shader name that failed to link.
    set(_nexo_pipe_err_status "UNMATCHED")
    if(sd_vulkan_patched MATCHES "Nexo4K-VK pipe_err")
        set(_nexo_pipe_err_status "already-present")
    else()
        set(_nexo_pipe_before "${sd_vulkan_patched}")
        string(REPLACE
            "std::cerr << \"ggml_vulkan: compute pipeline creation failed for \" << pipeline->name << \": \" << e.what() << std::endl;"
            "GGML_LOG_ERROR(\"Nexo4K-VK pipe_err: compute pipeline creation failed for %s: %s\\n\", pipeline->name.c_str(), e.what());"
            sd_vulkan_patched "${sd_vulkan_patched}")
        if(NOT _nexo_pipe_before STREQUAL sd_vulkan_patched)
            set(_nexo_pipe_err_status "patched")
        endif()
    endif()

    set(_nexo_wrote_patch "no")
    if(NOT sd_vulkan_orig STREQUAL sd_vulkan_patched)
        file(WRITE "${sd_vulkan_src}" "${sd_vulkan_patched}")
        set(_nexo_wrote_patch "yes")
    endif()

    # Emit as WARNING so Gradle always surfaces this summary in normal GitHub Actions logs.
    message(WARNING "Nexo4K-VK [${ANDROID_ABI}]: vk11_fns_patched=${_nexo_vk11_patched}, dev_init=${_nexo_dev_init_status}, diag=${_nexo_diag_status}, pipe_err=${_nexo_pipe_err_status}, wrote_file=${_nexo_wrote_patch}")
endif()

# Keep minSdk = 24: Bionic exposes posix_spawn* functions only at __ANDROID_API__ >= 28.
# Patch stable-diffusion.cpp's unused desktop ffmpeg subprocess helper before compiling.
set(_sd_ffmpeg_src "${stablediffusion_SOURCE_DIR}/src/dgl/ops/ffmpeg_process.cpp")
if(ANDROID AND EXISTS "${_sd_ffmpeg_src}")
    file(READ "${_sd_ffmpeg_src}" _sd_ffmpeg_orig)
    if(NOT _sd_ffmpeg_orig MATCHES "Nexo4K Android API < 28 posix_spawn shim")
        set(_nexo_spawn_shim
"#if defined(__ANDROID__) && (__ANDROID_API__ < 28)
// Nexo4K Android API < 28 posix_spawn shim (ffmpeg subprocess is unused on Android)
#include <errno.h>
#include <sys/types.h>
static inline int posix_spawn_file_actions_init(posix_spawn_file_actions_t*) { return ENOSYS; }
static inline int posix_spawn_file_actions_destroy(posix_spawn_file_actions_t*) { return 0; }
static inline int posix_spawn_file_actions_adddup2(posix_spawn_file_actions_t*, int, int) { return ENOSYS; }
static inline int posix_spawn_file_actions_addclose(posix_spawn_file_actions_t*, int) { return ENOSYS; }
static inline int posix_spawn_file_actions_addopen(posix_spawn_file_actions_t*, int, const char*, int, mode_t) { return ENOSYS; }
static inline int posix_spawn(
    pid_t*,
    const char*,
    const posix_spawn_file_actions_t*,
    const posix_spawnattr_t*,
    char* const[],
    char* const[]) { return ENOSYS; }
static inline int posix_spawnp(
    pid_t*,
    const char*,
    const posix_spawn_file_actions_t*,
    const posix_spawnattr_t*,
    char* const[],
    char* const[]) { return ENOSYS; }
#endif")
        string(REGEX REPLACE
            "(#include[ \t]*<spawn\\.h>[^\r\n]*)"
            "\\1\n${_nexo_spawn_shim}"
            _sd_ffmpeg_patched "${_sd_ffmpeg_orig}")
        if(NOT _sd_ffmpeg_orig STREQUAL _sd_ffmpeg_patched)
            file(WRITE "${_sd_ffmpeg_src}" "${_sd_ffmpeg_patched}")
            message(STATUS "Nexo4K: Patched src/dgl/ops/ffmpeg_process.cpp with Android API < 28 posix_spawn shim")
        else()
            message(WARNING "Nexo4K: Could not locate #include <spawn.h> in ${_sd_ffmpeg_src}")
        endif()
    endif()
endif()

add_subdirectory("${stablediffusion_SOURCE_DIR}" "${stablediffusion_BINARY_DIR}")

# Optional prebuilt Tencent/ncnn Android Vulkan FP16 for Real-ESRGAN super-resolution
set(NEXO_HAVE_NCNN OFF)
if(NEXO_ENABLE_NCNN AND ANDROID AND (ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64"))
    FetchContent_Declare(
        ncnn_android_vulkan
        URL https://github.com/Tencent/ncnn/releases/download/20250916/ncnn-20250916-android-vulkan.zip
    )
    FetchContent_GetProperties(ncnn_android_vulkan)
    if(NOT ncnn_android_vulkan_POPULATED)
        FetchContent_Populate(ncnn_android_vulkan)
    endif()
    set(_NEXO_NCNN_CMAKE_DIR "${ncnn_android_vulkan_SOURCE_DIR}/${ANDROID_ABI}/lib/cmake/ncnn")
    if(EXISTS "${_NEXO_NCNN_CMAKE_DIR}/ncnnConfig.cmake")
        set(ncnn_DIR "${_NEXO_NCNN_CMAKE_DIR}" CACHE PATH "" FORCE)
        find_package(ncnn QUIET)
        if(ncnn_FOUND)
            # Prebuilt Tencent/ncnn Android archives set INTERFACE_COMPILE_OPTIONS "-fno-rtti;-fno-exceptions"
            # which overrides consumer target flags and breaks try/catch/throw in nexo4k_native & LibRaw.
            foreach(_ncnn_tgt IN ITEMS ncnn glslang SPIRV OGLCompiler OSDependent GenericCodeGen MachineIndependent)
                if(TARGET ${_ncnn_tgt})
                    get_target_property(_ncnn_iface_opts ${_ncnn_tgt} INTERFACE_COMPILE_OPTIONS)
                    if(_ncnn_iface_opts)
                        list(REMOVE_ITEM _ncnn_iface_opts "-fno-exceptions" "-fno-rtti")
                        set_target_properties(${_ncnn_tgt} PROPERTIES INTERFACE_COMPILE_OPTIONS "${_ncnn_iface_opts}")
                    endif()
                endif()
            endforeach()
            set(NEXO_HAVE_NCNN ON)
            message(STATUS "Nexo4K: ncnn Vulkan enabled (${ncnn_DIR})")
        endif()
    else()
        message(WARNING "Nexo4K: ncnn archive did not contain ${_NEXO_NCNN_CMAKE_DIR}; building without ncnn SR")
    endif()
endif()

# Optional LibRaw 0.21.3 via LibRaw-cmake wrapper for RAW DNG/CR2/NEF/ARW AHD/DHT demosaicing
set(NEXO_HAVE_LIBRAW OFF)
set(_NEXO_LIBRAW_TARGET "")
if(NEXO_ENABLE_LIBRAW AND ANDROID)
    set(ENABLE_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(ENABLE_OPENMP OFF CACHE BOOL "" FORCE)
    set(ENABLE_LCMS OFF CACHE BOOL "" FORCE)
    set(ENABLE_JASPER OFF CACHE BOOL "" FORCE)
    set(ENABLE_RAWSPEED OFF CACHE BOOL "" FORCE)
    set(ENABLE_DNGSDK OFF CACHE BOOL "" FORCE)
    set(ENABLE_X3FTOOLS OFF CACHE BOOL "" FORCE)
    set(ENABLE_6BY9RPI OFF CACHE BOOL "" FORCE)
    FetchContent_Declare(
        libraw_src
        GIT_REPOSITORY https://github.com/LibRaw/LibRaw.git
        GIT_TAG 0.21.3
        GIT_SHALLOW TRUE
    )
    FetchContent_Declare(
        libraw_cmake
        GIT_REPOSITORY https://github.com/LibRaw/LibRaw-cmake.git
        GIT_TAG master
        GIT_SHALLOW TRUE
    )
    FetchContent_GetProperties(libraw_src)
    if(NOT libraw_src_POPULATED)
        FetchContent_Populate(libraw_src)
    endif()
    FetchContent_GetProperties(libraw_cmake)
    if(NOT libraw_cmake_POPULATED)
        FetchContent_Populate(libraw_cmake)
    endif()
    if(EXISTS "${libraw_cmake_SOURCE_DIR}/CMakeLists.txt" AND EXISTS "${libraw_src_SOURCE_DIR}/libraw/libraw.h")
        file(COPY "${libraw_cmake_SOURCE_DIR}/CMakeLists.txt" DESTINATION "${libraw_src_SOURCE_DIR}")
        if(EXISTS "${libraw_cmake_SOURCE_DIR}/cmake")
            file(COPY "${libraw_cmake_SOURCE_DIR}/cmake" DESTINATION "${libraw_src_SOURCE_DIR}")
        endif()
        # LibRaw 0.21.x uses legacy C++14 constructs & requires exceptions + LIBRAW_OWN_SWAB on Android API < 28
        set(CMAKE_CXX_STANDARD 14)
        add_subdirectory("${libraw_src_SOURCE_DIR}" "${CMAKE_BINARY_DIR}/libraw_build" EXCLUDE_FROM_ALL)
        set(CMAKE_CXX_STANDARD 20)
        if(TARGET raw_r)
            set(_NEXO_LIBRAW_TARGET raw_r)
            set(NEXO_HAVE_LIBRAW ON)
        elseif(TARGET raw)
            set(_NEXO_LIBRAW_TARGET raw)
            set(NEXO_HAVE_LIBRAW ON)
        endif()
        if(NEXO_HAVE_LIBRAW AND _NEXO_LIBRAW_TARGET)
            target_compile_definitions(${_NEXO_LIBRAW_TARGET} PRIVATE LIBRAW_OWN_SWAB)
            target_compile_options(${_NEXO_LIBRAW_TARGET} PRIVATE
                $<$<COMPILE_LANGUAGE:CXX>:-fexceptions -frtti -Wno-register>
            )
            message(STATUS "Nexo4K: LibRaw 0.21.3 enabled (target=${_NEXO_LIBRAW_TARGET})")
        endif()
    else()
        message(WARNING "Nexo4K: LibRaw overlay unavailable; building without LibRaw")
    endif()
endif()

# Compile Nexo4K studio post-processing GLSL compute shader to SPIR-V into APK assets when glslc is present
set(_NEXO_SPV_OUT "${CMAKE_CURRENT_SOURCE_DIR}/../assets/shaders/photo_post.comp.spv")
set(_NEXO_COMP_SRC "${CMAKE_CURRENT_SOURCE_DIR}/shaders/photo_post.comp")
set(_NEXO_SHADER_DEPS "")
if(HOST_GLSLC AND EXISTS "${_NEXO_COMP_SRC}")
    file(MAKE_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}/../assets/shaders")
    add_custom_command(
        OUTPUT "${_NEXO_SPV_OUT}"
        COMMAND "${HOST_GLSLC}" --target-env=vulkan1.1 -O -o "${_NEXO_SPV_OUT}" "${_NEXO_COMP_SRC}"
        DEPENDS "${_NEXO_COMP_SRC}"
        COMMENT "Nexo4K: Compiling photo_post.comp -> SPIR-V"
        VERBATIM
    )
    set_source_files_properties("${_NEXO_SPV_OUT}" PROPERTIES GENERATED TRUE)
    set(_NEXO_SHADER_DEPS "${_NEXO_SPV_OUT}")
endif()

add_library(
    nexo4k_native
    SHARED
    photo_types.hpp
    photo_parallel.hpp
    photo_filters.hpp
    model_registry.hpp
    model_registry.cpp
    sd_engine.hpp
    sd_engine.cpp
    sr_engine.hpp
    sr_engine.cpp
    face_engine.hpp
    face_engine.cpp
    rife_engine.hpp
    rife_engine.cpp
    vk_post.hpp
    vk_post.cpp
    raw_decoder.hpp
    raw_decoder.cpp
    photo_upscale.cpp
    photo_hdr.cpp
    photo_engine.cpp
    video_engine.hpp
    video_engine.cpp
    nexo_jni.cpp
    ${_NEXO_SHADER_DEPS}
)

target_compile_features(nexo4k_native PRIVATE cxx_std_20)

# Enable hardware FMA contraction (-ffp-contract=fast) without sacrificing IEEE NaN/Inf safety
target_compile_options(
    nexo4k_native
    PRIVATE
    -O3
    -ffp-contract=fast
    -fno-math-errno
    $<$<COMPILE_LANGUAGE:CXX>:-fexceptions -frtti -Wno-register>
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
    )
endif()

target_include_directories(
    nexo4k_native
    PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${stablediffusion_SOURCE_DIR}
    ${stablediffusion_SOURCE_DIR}/include
)

find_library(log-lib log)
find_library(jnigraphics-lib jnigraphics)

target_link_libraries(
    nexo4k_native
    PRIVATE
    stable-diffusion
    ${jnigraphics-lib}
    ${log-lib}
)

if(NEXO_HAVE_NCNN)
    target_link_libraries(nexo4k_native PRIVATE ncnn)
    target_compile_definitions(nexo4k_native PRIVATE NEXO_HAVE_NCNN=1)
endif()

if(NEXO_HAVE_SD_VULKAN)
    target_compile_definitions(nexo4k_native PRIVATE NEXO_SD_VULKAN=1)
endif()

if(NEXO_HAVE_LIBRAW AND _NEXO_LIBRAW_TARGET)
    target_link_libraries(nexo4k_native PRIVATE ${_NEXO_LIBRAW_TARGET})
    target_compile_definitions(nexo4k_native PRIVATE NEXO_HAVE_LIBRAW=1)
endif()

# Android 15/16+ 16 KB page size compliance (matches Play policy requirement)
target_link_options(
    nexo4k_native
    PRIVATE
    "-Wl,-z,max-page-size=16384"
)
