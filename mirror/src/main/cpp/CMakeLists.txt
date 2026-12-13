# SPDX-License-Identifier: GPL-3.0-only
# Copyright (c) 2026 Apadev
# Derived from CastBay airplay/src/main/cpp/CMakeLists.txt (https://github.com/weenas/castbay
# @ b56aeed, GPL-3.0, (c) CastBay contributors): no ALAC, no raop_ext/HLS, UxPlay 6bcf38e layout
# (fairplay_v2/), patches applied in a private git repo inside the build directory.
#
# Builds libnimovo_mirror.so: UxPlay's protocol library (lib/ only; its GStreamer renderers are
# replaced by MediaCodec in Java and its dns_sd/mdnsd publishers by NsdManager via
# dnssd_android.c), libplist (both compiled by ../../../third_party/CMakeLists.txt), and the
# JNI glue. libcrypto comes prebuilt per ABI (tools/build_openssl*.sh). Sources:
# ../../../third_party (git submodules or tools/fetch_third_party.sh).
cmake_minimum_required(VERSION 3.22.1)
project(nimovo_mirror LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)

get_filename_component(MODULE_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../.." ABSOLUTE)
set(THIRD_PARTY_ROOT ${MODULE_ROOT}/third_party)
set(UXPLAY_ROOT ${THIRD_PARTY_ROOT}/UxPlay)
set(LIBPLIST_ROOT ${THIRD_PARTY_ROOT}/libplist)
set(PATCH_DIR ${MODULE_ROOT}/patches)

foreach(required ${UXPLAY_ROOT}/lib/raop.c ${LIBPLIST_ROOT}/src/plist.c)
    if(NOT EXISTS ${required})
        message(FATAL_ERROR "Missing ${required}: run git -c core.autocrlf=false submodule update --init --depth 1 "
                            "(or mirror/tools/fetch_third_party.sh)")
    endif()
endforeach()

# ---------------------------------------------------------------- OpenSSL libcrypto (prebuilt)
# OpenSSL 3.5 LTS (Apache-2.0, compatible with GPL-3.0), static and trimmed.
set(OPENSSL_ANDROID ${MODULE_ROOT}/prebuilt/${ANDROID_ABI})
if(NOT EXISTS ${OPENSSL_ANDROID}/lib/libcrypto.a)
    message(FATAL_ERROR "No libcrypto for ${ANDROID_ABI}: run mirror/tools/build_openssl_docker.sh "
                        "(Windows) or mirror/tools/build_openssl.sh (Linux/macOS)")
endif()
add_library(openssl_crypto STATIC IMPORTED)
set_target_properties(openssl_crypto PROPERTIES
    IMPORTED_LOCATION ${OPENSSL_ANDROID}/lib/libcrypto.a
    INTERFACE_INCLUDE_DIRECTORIES ${OPENSSL_ANDROID}/include
)

# ---------------------------------------------------------------- UxPlay lib/ (GPL-3.0+ / LGPL-2.1+)
set(UXPLAY_LIB ${UXPLAY_ROOT}/lib)
file(GLOB UXPLAY_SRC ${UXPLAY_LIB}/*.c)
file(GLOB PLAYFAIR_SRC ${UXPLAY_LIB}/playfair/*.c)
file(GLOB FAIRPLAY_V2_SRC ${UXPLAY_LIB}/fairplay_v2/*.c)
file(GLOB LLHTTP_SRC ${UXPLAY_LIB}/llhttp/*.c)

# Local patches (../../../patches/*.patch, see patches/README.md) are applied to copies of the
# touched files in the build directory; the third_party checkout stays pristine. The copies
# live in a throw-away git repository of their own so `git apply` resolves the patch paths
# there, wherever the build directory is. The copies are written with LF line endings: a
# Windows checkout with core.autocrlf=true has CRLF sources, and the LF patches would not apply.
set(UXPLAY_PATCHED_SOURCES httpd.c raop.c raop_rtp.c raop_rtp_mirror.c)
# raop_handlers.h is included by raop.c with quotes, so the patched copy next to the patched
# raop.c is the one compiled (the compiler looks in the including file's directory first).
set(UXPLAY_PATCHED_HEADERS raop_handlers.h)
file(GLOB UXPLAY_PATCHES ${PATCH_DIR}/*.patch)
list(SORT UXPLAY_PATCHES)
set(UXPLAY_WORK_DIR ${CMAKE_CURRENT_BINARY_DIR}/uxplay_patched)
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS ${UXPLAY_PATCHES})
find_package(Git REQUIRED)
file(REMOVE_RECURSE ${UXPLAY_WORK_DIR})
file(MAKE_DIRECTORY ${UXPLAY_WORK_DIR}/lib)
set(UXPLAY_AT "@")
foreach(source IN LISTS UXPLAY_PATCHED_SOURCES UXPLAY_PATCHED_HEADERS)
    set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS ${UXPLAY_LIB}/${source})
    file(READ ${UXPLAY_LIB}/${source} source_text)
    string(REPLACE "\r\n" "\n" source_text "${source_text}")
    # file(WRITE) writes CRLF on Windows; file(CONFIGURE ... NEWLINE_STYLE LF) writes LF. Every
    # "@" goes through @UXPLAY_AT@, so the configure step changes nothing else in the source.
    string(REPLACE "@" "@UXPLAY_AT@" source_text "${source_text}")
    file(CONFIGURE OUTPUT ${UXPLAY_WORK_DIR}/lib/${source} CONTENT "${source_text}"
         @ONLY NEWLINE_STYLE LF)
endforeach()
execute_process(COMMAND ${GIT_EXECUTABLE} init -q WORKING_DIRECTORY ${UXPLAY_WORK_DIR}
                COMMAND_ERROR_IS_FATAL ANY)
foreach(patch IN LISTS UXPLAY_PATCHES)
    execute_process(
        COMMAND ${GIT_EXECUTABLE} -c core.autocrlf=false apply --whitespace=nowarn ${patch}
        WORKING_DIRECTORY ${UXPLAY_WORK_DIR}
        RESULT_VARIABLE patch_result
        ERROR_VARIABLE patch_error
    )
    if(NOT patch_result EQUAL 0)
        message(FATAL_ERROR "Patch ${patch} does not apply to UxPlay (see patches/README.md):\n${patch_error}")
    endif()
endforeach()
foreach(source IN LISTS UXPLAY_PATCHED_SOURCES)
    list(REMOVE_ITEM UXPLAY_SRC ${UXPLAY_LIB}/${source})
endforeach()

set(UXPLAY_INCLUDES
    ${UXPLAY_LIB}
    ${UXPLAY_LIB}/playfair
    ${UXPLAY_LIB}/fairplay_v2
    ${UXPLAY_LIB}/llhttp
)
set(UXPLAY_DEFINITIONS
    _GNU_SOURCE
    NOHOLD
    # The bundled libplist is 2.6.0; UxPlay's own build detects these with pkg-config.
    PLIST_210
    PLIST_230
    OPENSSL_API_COMPAT=0x10101000L
)
set(UXPLAY_OPTIONS
    -Wno-deprecated-declarations
    -Wno-pointer-sign
    -Wno-unused-function
)

# Object paths: CMake places the object file of a source outside the current source dir under
# its whole absolute path, which breaks the Windows 250-character object path limit in deep
# checkouts. So no third-party source is listed here: the pristine ones are compiled by
# ../../../third_party/CMakeLists.txt (a subdirectory rooted there, objects under
# <build>/tp/CMakeFiles/.../UxPlay/lib/...), the patched copies by a generated subdirectory
# rooted in the work dir (<build>/uxp/CMakeFiles/...).
set(UXPLAY_WORK_LISTS "# Generated by mirror/src/main/cpp/CMakeLists.txt; do not edit.\n")
string(APPEND UXPLAY_WORK_LISTS "add_library(uxplay_patched OBJECT")
foreach(source IN LISTS UXPLAY_PATCHED_SOURCES)
    string(APPEND UXPLAY_WORK_LISTS " lib/${source}")
endforeach()
string(APPEND UXPLAY_WORK_LISTS ")\n"
    "target_include_directories(uxplay_patched PRIVATE \${UXPLAY_INCLUDES})\n"
    "target_compile_definitions(uxplay_patched PRIVATE \${UXPLAY_DEFINITIONS})\n"
    "target_compile_options(uxplay_patched PRIVATE \${UXPLAY_OPTIONS})\n"
    "target_link_libraries(uxplay_patched PRIVATE plist openssl_crypto)\n")
file(WRITE ${UXPLAY_WORK_DIR}/CMakeLists.txt "${UXPLAY_WORK_LISTS}")
add_subdirectory(${THIRD_PARTY_ROOT} tp)
add_subdirectory(${UXPLAY_WORK_DIR} uxp)

add_library(uxplay STATIC
    $<TARGET_OBJECTS:uxplay_upstream>
    $<TARGET_OBJECTS:uxplay_patched>
    dnssd_android.c
)
target_include_directories(uxplay PUBLIC ${UXPLAY_INCLUDES})
target_compile_definitions(uxplay PRIVATE ${UXPLAY_DEFINITIONS})
target_compile_options(uxplay PRIVATE ${UXPLAY_OPTIONS})
target_link_libraries(uxplay PUBLIC plist openssl_crypto log)

# ---------------------------------------------------------------- JNI library
add_library(nimovo_mirror SHARED
    mirror_jni.cpp
    jni_env.cpp
    nal_info.c
)
target_include_directories(nimovo_mirror PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
target_link_libraries(nimovo_mirror PRIVATE uxplay log)
# Drops the parts of the static libraries (libcrypto above all) nothing calls; only JNI_OnLoad
# is exported (natives are bound with RegisterNatives).
target_link_options(nimovo_mirror PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
