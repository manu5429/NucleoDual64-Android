cmake_minimum_required(VERSION 3.18)
project(drastic64 C CXX ASM)

# Numero de version de la app para jugar en Wi-Fi local / ZeroTier: los dos jugadores deben tener el mismo.
# Subirlo en cada version nueva (o pasar -DSEEDLESS_APP_BUILD=N). Lo usan LAN.cpp y wifi_session.cpp.
set(SEEDLESS_APP_BUILD 31 CACHE STRING "App build number that both players must share")
add_compile_definitions(SEEDLESS_APP_BUILD=${SEEDLESS_APP_BUILD})

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_EXTENSIONS ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CORE "${CMAKE_CURRENT_SOURCE_DIR}/core")

# Build flags for every target in this project (core, wifi, third party).
# Rendimiento. Cada opcion se puede apagar para comparar (p. ej. -DDRASTIC_LTO=OFF en build.yml).
option(DRASTIC_O3 "Compilar con -O3 en vez de -O2" ON)
option(DRASTIC_LTO "Optimizacion en el enlazado (ThinLTO)" ON)
option(DRASTIC_3D_DYNAMIC "Reparto dinamico de bandas entre hilos (3D de alta resolucion)" ON)

if(DRASTIC_O3)
    set(DRASTIC_OPT -O3)
else()
    set(DRASTIC_OPT -O2)
endif()
add_compile_options(${DRASTIC_OPT} -fno-strict-aliasing -fno-delete-null-pointer-checks -w)
if(DRASTIC_LTO)
    add_compile_options(-flto=thin)
    add_link_options(-flto=thin -Wl,--lto-O3)
endif()
if(DRASTIC_3D_DYNAMIC)
    add_compile_definitions(DRASTIC_3D_DYNAMIC=1)
else()
    add_compile_definitions(DRASTIC_3D_DYNAMIC=0)
endif()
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
# Estos dos tienen ensamblador global (__asm__ fuera de funciones): LTO no ve lo que usan.
if(DRASTIC_LTO)
    set_source_files_properties(
        "${CORE}/src/frontend/script/script.c"
        "${CORE}/src/gpu/gpu3d/matrix.c"
        PROPERTIES COMPILE_OPTIONS -fno-lto)
endif()

# Tiny CPU-detection library: libdrastic_cpu.so
add_library(drastic_cpu SHARED ${CMAKE_CURRENT_SOURCE_DIR}/jni/drastic_cpu.c)
