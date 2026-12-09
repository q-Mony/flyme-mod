cmake_minimum_required(VERSION 3.22)
project(flyme_font_bridge LANGUAGES CXX ASM)
add_library(flyme_font_bridge SHARED font_bridge.cpp)
target_compile_features(flyme_font_bridge PRIVATE cxx_std_17)
target_compile_options(flyme_font_bridge PRIVATE -Wall -Wextra -fvisibility=hidden)
target_link_libraries(flyme_font_bridge PRIVATE log dl)
target_link_options(flyme_font_bridge PRIVATE -Wl,-z,max-page-size=16384)

set(RUST_TARGET aarch64-linux-android)
set(RUST_MANIFEST ${CMAKE_CURRENT_SOURCE_DIR}/../rust/Cargo.toml)
set(RUST_TARGET_DIR ${CMAKE_CURRENT_BINARY_DIR}/cargo-target)
set(RUST_LIBRARY ${RUST_TARGET_DIR}/${RUST_TARGET}/release/libflyme_geometry.a)
find_program(RUST_LINKER cargo HINTS "$ENV{HOME}/.cargo/bin" REQUIRED)
if(CMAKE_HOST_SYSTEM_NAME STREQUAL "Darwin")
    set(NDK_HOST_TAG darwin-x86_64)
elseif(CMAKE_HOST_SYSTEM_NAME STREQUAL "Linux")
    set(NDK_HOST_TAG linux-x86_64)
else()
    message(FATAL_ERROR "Unsupported Rust Android build host: ${CMAKE_HOST_SYSTEM_NAME}")
endif()
set(RUST_CC ${CMAKE_ANDROID_NDK}/toolchains/llvm/prebuilt/${NDK_HOST_TAG}/bin/aarch64-linux-android26-clang)
set(RUST_AR ${CMAKE_ANDROID_NDK}/toolchains/llvm/prebuilt/${NDK_HOST_TAG}/bin/llvm-ar)

add_custom_command(
    OUTPUT ${RUST_LIBRARY}
    COMMAND ${CMAKE_COMMAND} -E env
        CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=${RUST_CC}
        CC_aarch64_linux_android=${RUST_CC}
        AR_aarch64_linux_android=${RUST_AR}
        ${RUST_LINKER} build --manifest-path ${RUST_MANIFEST}
            --release --target ${RUST_TARGET} --target-dir ${RUST_TARGET_DIR} --locked
    DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/../rust/src/lib.rs
            ${RUST_MANIFEST}
            ${CMAKE_CURRENT_SOURCE_DIR}/../rust/Cargo.lock
    WORKING_DIRECTORY ${CMAKE_CURRENT_SOURCE_DIR}/../rust
    VERBATIM
)
add_custom_target(flyme_geometry_build DEPENDS ${RUST_LIBRARY})
add_library(flyme_geometry SHARED geometry_jni.cpp)
add_dependencies(flyme_geometry flyme_geometry_build)
target_link_libraries(
    flyme_geometry
    PRIVATE
        -Wl,--whole-archive
        ${RUST_LIBRARY}
        -Wl,--no-whole-archive
        log
)
target_link_options(flyme_geometry PRIVATE -Wl,-z,max-page-size=16384)
