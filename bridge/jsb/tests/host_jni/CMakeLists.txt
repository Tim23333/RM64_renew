cmake_minimum_required(VERSION 3.22)
project(rm64_host_jni LANGUAGES C CXX)

find_package(JNI REQUIRED)
set(BUILD_TESTING OFF)
add_subdirectory(../../../../core/classic classic)
add_library(rm64classic_bridge SHARED
    ../../android/rm64classic_probe.cpp
    ../../android/rm64classic_round.cpp)
target_include_directories(rm64classic_bridge PRIVATE ${JNI_INCLUDE_DIRS})
target_link_libraries(rm64classic_bridge PRIVATE rm64_classic)
if(WIN32)
    set_target_properties(rm64classic_bridge PROPERTIES PREFIX "")
endif()
