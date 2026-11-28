cmake_minimum_required(VERSION 3.22.1)
project("3p_core")

add_library(
    3p_core
    SHARED
    3p_core.cpp
    native_bridge.cpp
)

target_compile_features(3p_core PRIVATE cxx_std_17)
target_compile_options(3p_core PRIVATE -O3 -fvisibility=hidden)

find_library(log-lib log)
target_link_libraries(3p_core ${log-lib})
