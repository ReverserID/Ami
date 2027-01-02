cmake_minimum_required(VERSION 3.22)
project(ami_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_EXTENSIONS OFF)

add_library(ami_native SHARED
    ami_native.cpp
)

target_compile_options(ami_native PRIVATE
    -Wall
    -Werror=format-security
    -fno-rtti
    -fno-exceptions
    -fvisibility=hidden
    -O2
)

target_link_libraries(ami_native
    log
    android
)

set_target_properties(ami_native PROPERTIES
    LINK_FLAGS "-Wl,--exclude-libs,ALL"
)
