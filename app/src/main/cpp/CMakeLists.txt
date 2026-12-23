cmake_minimum_required(VERSION 3.22.1)
project("jrs_core" LANGUAGES CXX)

# ---------------------------------------------------------------------------
# Build-time identity pinning configuration (populated from Gradle / CI).
# Safe placeholder default prevents accidental self-lockout during initial
# debug/local testing while still enforcing strict package-name verification.
# To enforce strict release certificate pinning in CI:
#   -PjrsExpectedCertSha256=<64-hex-sha256> -PjrsEnforceSignatureCheck=true
# ---------------------------------------------------------------------------
set(JRS_EXPECTED_PACKAGE_NAME "com.jrs.ffvoice" CACHE STRING "Expected Android package name")
set(JRS_EXPECTED_CERT_SHA256 "UNSET_CONFIGURE_RELEASE_CERT_SHA256" CACHE STRING "Expected release signing cert SHA-256 hex digest (no colons)")
option(JRS_ENFORCE_SIGNATURE_CHECK "Fail closed if signing certificate does not match JRS_EXPECTED_CERT_SHA256" OFF)

add_library(jrs_core SHARED
    jrs_native_core.cpp
)

target_compile_features(jrs_core PRIVATE cxx_std_17)

target_compile_definitions(jrs_core PRIVATE
    JRS_EXPECTED_PACKAGE_NAME="${JRS_EXPECTED_PACKAGE_NAME}"
    JRS_EXPECTED_CERT_SHA256="${JRS_EXPECTED_CERT_SHA256}"
    JRS_ENFORCE_SIGNATURE_CHECK=$<IF:$<BOOL:${JRS_ENFORCE_SIGNATURE_CHECK}>,1,0>
)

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
