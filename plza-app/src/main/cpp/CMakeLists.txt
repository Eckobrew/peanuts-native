cmake_minimum_required(VERSION 3.22)
project(plza_native C)

set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384")
get_filename_component(NX_REPO_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../" ABSOLUTE)
add_compile_options(-ffile-prefix-map=${NX_REPO_ROOT}/=)

add_subdirectory("${NX_REPO_ROOT}/app/host" "${CMAKE_CURRENT_BINARY_DIR}/host")

add_library(plza_jni SHARED plza_jni.c)
target_include_directories(plza_jni PRIVATE
    "${NX_REPO_ROOT}/engine/host/android"
    "${NX_REPO_ROOT}/engine/gfx/vk_android"
)
target_compile_options(plza_jni PRIVATE -O2 -Wall -Wextra -Wno-unused-parameter)
target_link_options(plza_jni PRIVATE -Wl,--no-undefined)
target_link_libraries(plza_jni PRIVATE nxhost android log)
