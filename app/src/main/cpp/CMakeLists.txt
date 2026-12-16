cmake_minimum_required(VERSION 3.22.1)
project(acrm_jni C)

add_library(acrm_jni SHARED jni_bridge.c)
target_include_directories(acrm_jni PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})

# Prebuilt Rust rule-matching module (angelaclash-core), per-ABI.
add_library(angelaclash_rule_match SHARED IMPORTED)
set_target_properties(angelaclash_rule_match PROPERTIES
    IMPORTED_LOCATION ${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libangelaclash_rule_match.so)

target_link_libraries(acrm_jni angelaclash_rule_match log)
