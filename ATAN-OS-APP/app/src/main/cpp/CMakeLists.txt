cmake_minimum_required(VERSION 3.22.1)
project(atan_ans C)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_C_EXTENSIONS OFF)

get_filename_component(ATAN_REPO_ROOT
    "${CMAKE_CURRENT_LIST_DIR}/../../../../../" ABSOLUTE)
set(ATAN_ANS_ROOT "${ATAN_REPO_ROOT}/ATAN-OS/aNS")

add_library(atan_ans SHARED
    "${ATAN_ANS_ROOT}/core/engine.c"
    "${ATAN_ANS_ROOT}/core/elf_loader.c"
    "${ATAN_ANS_ROOT}/core/pl011.c"
    "${ATAN_ANS_ROOT}/core/virtio_blk.c"
    "${ATAN_ANS_ROOT}/core/file_block_backend.c"
    "atan_ans_jni.c"
)

target_include_directories(atan_ans PRIVATE "${ATAN_ANS_ROOT}/include")
target_compile_options(atan_ans PRIVATE
    -Wall -Wextra -Werror -Wconversion -Wshadow -pedantic
    -fstack-protector-strong
)
target_link_options(atan_ans PRIVATE -Wl,-z,relro -Wl,-z,now)

find_library(ANDROID_LOG_LIBRARY log REQUIRED)
target_link_libraries(atan_ans PRIVATE ${ANDROID_LOG_LIBRARY})
