cmake_minimum_required(VERSION 3.18)
project(drastic64 C CXX ASM)

# Numero de version de la app para jugar en Wi-Fi local / ZeroTier: los dos jugadores deben tener el mismo.
# Subirlo en cada version nueva (o pasar -DSEEDLESS_APP_BUILD=N). Lo usan LAN.cpp y wifi_session.cpp.
set(SEEDLESS_APP_BUILD 30 CACHE STRING "App build number that both players must share")
add_compile_definitions(SEEDLESS_APP_BUILD=${SEEDLESS_APP_BUILD})

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_EXTENSIONS ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CORE "${CMAKE_CURRENT_SOURCE_DIR}/core")

# Build flags for every target in this project (core, wifi, third party).
add_compile_options(-O2 -fno-strict-aliasing -fno-delete-null-pointer-checks -w)
if(CMAKE_SYSTEM_NAME STREQUAL "Android")
    add_link_options(-Wl,-z,max-page-size=16384 -Wl,--build-id=none -Wl,-Bsymbolic)
endif()

# Main engine: libdrastic_arm64.so (loaded by DraSticJNI when getCpuType() == 3)
add_library(recon_fn SHARED ${CMAKE_CURRENT_SOURCE_DIR}/jni/drastic_jni.c)
target_include_directories(recon_fn PRIVATE "${CORE}/include" "${CORE}/src")
include("${CORE}/src/CMakeLists.txt")
add_subdirectory("${CORE}/third_party" third_party)
target_link_libraries(recon_fn
    seedless_lua seedless_libarchive seedless_unarr seedless_lzma
    log android OpenSLES GLESv3 EGL z dl m)
set_target_properties(recon_fn PROPERTIES OUTPUT_NAME drastic_arm64)

# Tiny CPU-detection library: libdrastic_cpu.so
add_library(drastic_cpu SHARED ${CMAKE_CURRENT_SOURCE_DIR}/jni/drastic_cpu.c)
