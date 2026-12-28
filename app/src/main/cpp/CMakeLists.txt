cmake_minimum_required(VERSION 3.22.1)
project("jrs_core" LANGUAGES CXX)

option(JRS_STRICT_ANTITAMPER "Enable strict anti-debug and anti-hook checks" OFF)

add_library(jrs_core SHARED
    jrs_native_core.cpp
)

target_compile_features(jrs_core PRIVATE cxx_std_17)

target_compile_options(jrs_core PRIVATE
    -O2
    -fvisibility=hidden
    -fvisibility-inlines-hidden
    -fstack-protector-strong
    -D_FORTIFY_SOURCE=2
    -Wall
    -Wextra
)

if(JRS_STRICT_ANTITAMPER)
    target_compile_definitions(jrs_core PRIVATE JRS_STRICT_ANTITAMPER=1)
else()
    target_compile_definitions(jrs_core PRIVATE JRS_STRICT_ANTITAMPER=0)
endif()

if(DEFINED JRS_CUSTOM_URL_HEX AND DEFINED JRS_CUSTOM_URL_KEY)
    target_compile_definitions(jrs_core PRIVATE
        JRS_CUSTOM_URL_HEX="${JRS_CUSTOM_URL_HEX}"
        JRS_CUSTOM_URL_KEY=${JRS_CUSTOM_URL_KEY}
    )
endif()

target_link_options(jrs_core PRIVATE
    -Wl,-z,max-page-size=16384
    -Wl,-z,relro,-z,now
    -Wl,--exclude-libs,ALL
    $<$<CONFIG:Release>:-Wl,--strip-all>
)

find_library(log-lib log)
target_link_libraries(jrs_core PRIVATE ${log-lib})
