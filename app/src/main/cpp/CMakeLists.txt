cmake_minimum_required(VERSION 3.22.1)

project(rsplive LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(oboe REQUIRED CONFIG)

add_library(
    rsplive
    SHARED
    AudioEngine.cpp
    ChannelStrip.cpp
    native-lib.cpp
)

target_compile_options(
    rsplive
    PRIVATE
    -O3
    -ffast-math
    -Wall
    -Wextra
)

target_link_libraries(
    rsplive
    oboe::oboe
    log
    android
)
