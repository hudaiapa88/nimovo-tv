# SPDX-License-Identifier: GPL-3.0-only
# Copyright (c) 2026 Apadev
#
# Compiles the pristine third-party sources (git submodules, see VERSIONS) for
# mirror/src/main/cpp/CMakeLists.txt, which adds this directory with add_subdirectory(... tp).
# Rooted here, every source is inside this source dir, so CMake gives its object file a short
# relative path (<build>/tp/CMakeFiles/<target>.dir/UxPlay/lib/raop.c.o) instead of nesting the
# absolute checkout path, which breaks the Windows object path limit in deep checkouts.
# Variables (LIBPLIST_ROOT, UXPLAY_LIB, UXPLAY_SRC, UXPLAY_INCLUDES, UXPLAY_DEFINITIONS,
# UXPLAY_OPTIONS) and the imported target openssl_crypto come from the parent directory.
# Nothing here changes a third-party file; the patched UxPlay files are compiled separately.

# ---------------------------------------------------------------- libplist 2.6.0 (LGPL-2.1+)
set(LIBPLIST_SRC
    ${LIBPLIST_ROOT}/src/plist.c
    ${LIBPLIST_ROOT}/src/bplist.c
    ${LIBPLIST_ROOT}/src/xplist.c
    ${LIBPLIST_ROOT}/src/jplist.c
    ${LIBPLIST_ROOT}/src/oplist.c
    ${LIBPLIST_ROOT}/src/base64.c
    ${LIBPLIST_ROOT}/src/bytearray.c
    ${LIBPLIST_ROOT}/src/hashtable.c
    ${LIBPLIST_ROOT}/src/ptrarray.c
    ${LIBPLIST_ROOT}/src/out-default.c
    ${LIBPLIST_ROOT}/src/out-limd.c
    ${LIBPLIST_ROOT}/src/out-plutil.c
    ${LIBPLIST_ROOT}/src/time64.c
    ${LIBPLIST_ROOT}/src/jsmn.c
    ${LIBPLIST_ROOT}/libcnary/node.c
    ${LIBPLIST_ROOT}/libcnary/node_list.c
)
add_library(plist STATIC ${LIBPLIST_SRC})
target_include_directories(plist
    PUBLIC ${LIBPLIST_ROOT}/include
    PRIVATE ${LIBPLIST_ROOT}/src ${LIBPLIST_ROOT}/libcnary/include
)
target_compile_definitions(plist PRIVATE PACKAGE_VERSION="2.6.0" _GNU_SOURCE HAVE_STRNDUP=1)
target_compile_options(plist PRIVATE -Wno-implicit-function-declaration -Wno-int-conversion)

# ---------------------------------------------------------------- UxPlay lib/ (GPL-3.0+ / LGPL-2.1+)
# Every unpatched lib/ source, playfair, fairplay_v2 and llhttp, built exactly as upstream ships them.
add_library(uxplay_upstream OBJECT
    ${UXPLAY_SRC}
    ${PLAYFAIR_SRC}
    ${FAIRPLAY_V2_SRC}
    ${LLHTTP_SRC}
)
target_include_directories(uxplay_upstream PRIVATE ${UXPLAY_INCLUDES})
target_compile_definitions(uxplay_upstream PRIVATE ${UXPLAY_DEFINITIONS})
target_compile_options(uxplay_upstream PRIVATE ${UXPLAY_OPTIONS})
target_link_libraries(uxplay_upstream PRIVATE plist openssl_crypto)
