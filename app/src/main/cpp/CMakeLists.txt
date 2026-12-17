cmake_minimum_required(VERSION 3.22.1)
project(acrm_jni C)

add_library(acrm_jni SHARED jni_bridge.c)
target_include_directories(acrm_jni PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})

# Prebuilt Rust rule-matching module (angelaclash-core), per-ABI.
# Link by bare filename (-l:) so DT_NEEDED records
# "libangelaclash_rule_match.so"; linking the imported library by
# absolute path baked the build machine path into DT_NEEDED (the
# prebuilt has no SONAME) and the library failed to load on device.
target_link_directories(acrm_jni PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI})
target_link_libraries(acrm_jni -l:libangelaclash_rule_match.so -l:libclash_core.so log)
