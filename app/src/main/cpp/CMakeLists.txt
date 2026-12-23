cmake_minimum_required(VERSION 3.22.1)
project("jrs_core" LANGUAGES CXX)

add_library(jrs_core SHARED
    jrs_native_core.cpp
)

target_compile_features(jrs_core PRIVATE cxx_std_17)

target_compile_options(jrs_core PRIVATE
    -O2
    -fvisibility=hidden
    -fvisibility-inlines-hidden
    -ffunction-sections
    -fdata-sections
    -fstack-protector-strong
    -fno-rtti
    -fno-exceptions
    -Wall
    -Wextra
    $<$<CONFIG:Release>:-g0>
    $<$<CONFIG:Release>:-DNDEBUG>
)

target_link_options(jrs_core PRIVATE
    -Wl,--gc-sections
    -Wl,-z,max-page-size=16384
    -Wl,-z,relro
    -Wl,-z,now
    -Wl,--exclude-libs,ALL
    $<$<CONFIG:Release>:-Wl,--strip-all>
)

find_library(log-lib log)
target_link_libraries(jrs_core PRIVATE ${log-lib})
