cmake_minimum_required(VERSION 3.22.1)
project(tinyasr_engine C)

# The Rust static library built by scripts/build-engine.sh:
#   third_party/tinyasr (dkaraush/tinyasr @ pinned commit, Apache-2.0)
#     -> cargo build --release --features c-api --target aarch64-linux-android
#     -> app/src/main/cpp/lib/arm64-v8a/libtinyasr.a  (this file's expected location)
set(TINYASR_A "${CMAKE_CURRENT_SOURCE_DIR}/lib/${ANDROID_ABI}/libtinyasr.a")

if(NOT EXISTS "${TINYASR_A}")
    message(FATAL_ERROR
        "libtinyasr.a not found at ${TINYASR_A}\n"
        "Build the TinyASR engine first:  ./scripts/build-engine.sh\n"
        "(GitHub Actions runs this step automatically before Gradle.)")
endif()

add_library(tinyasr_static STATIC IMPORTED)
set_target_properties(tinyasr_static PROPERTIES IMPORTED_LOCATION "${TINYASR_A}")

add_library(tinyasr_engine SHARED tinyasr_jni.c)
target_include_directories(tinyasr_engine PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/include")
target_compile_options(tinyasr_engine PRIVATE -Wall -Wextra -O2)
target_link_libraries(tinyasr_engine tinyasr_static log m)
