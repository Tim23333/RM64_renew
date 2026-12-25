cmake_minimum_required(VERSION 3.22)
project(rm64_android_bridge LANGUAGES C CXX)

if(NOT ANDROID)
    message(FATAL_ERROR "rm64classic_bridge requires the Android NDK toolchain")
endif()

# No archive, external game tree, or prebuilt classic library is a build input.
add_subdirectory("${CMAKE_CURRENT_LIST_DIR}/../../core/classic"
                 "${CMAKE_CURRENT_BINARY_DIR}/rm64-classic")
get_target_property(classic_type rm64_classic TYPE)
if(NOT classic_type STREQUAL "STATIC_LIBRARY")
    message(FATAL_ERROR "core/classic must expose STATIC target rm64_classic")
endif()
set_target_properties(rm64_classic PROPERTIES POSITION_INDEPENDENT_CODE ON)

add_library(rm64classic_bridge SHARED android/rm64classic_probe.cpp android/rm64classic_round.cpp)
target_compile_features(rm64classic_bridge PRIVATE cxx_std_17)
target_link_libraries(rm64classic_bridge PRIVATE rm64_classic)

set(BUILD_TESTING OFF)
add_subdirectory("${CMAKE_CURRENT_LIST_DIR}/../../core/papa"
                 "${CMAKE_CURRENT_BINARY_DIR}/rm64-papa")
set_target_properties(rm64_papa_personal_184 PROPERTIES POSITION_INDEPENDENT_CODE ON)
add_library(rm64papa_bridge SHARED android/rm64papa_bridge.cpp)
target_link_libraries(rm64papa_bridge PRIVATE rm64_papa_personal_184 log)
