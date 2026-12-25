cmake_minimum_required(VERSION 3.20)

if(CMAKE_SOURCE_DIR STREQUAL CMAKE_CURRENT_SOURCE_DIR)
    project(rm64_classic LANGUAGES C CXX)
    include(CTest)
endif()

include("${CMAKE_CURRENT_SOURCE_DIR}/build/sources.cmake")

add_library(rm64_classic STATIC ${RM64_CLASSIC_SOURCES} ${RM64_CLASSIC_HEADERS})
target_include_directories(rm64_classic PUBLIC "${CMAKE_CURRENT_SOURCE_DIR}/include")
target_compile_features(rm64_classic PUBLIC cxx_std_17)
set_target_properties(rm64_classic PROPERTIES
    POSITION_INDEPENDENT_CODE ON
    CXX_EXTENSIONS OFF
)

if(BUILD_TESTING AND NOT CMAKE_CROSSCOMPILING)
    add_executable(rm64_classic_host_smoke ${RM64_CLASSIC_HOST_TEST_SOURCES})
    target_link_libraries(rm64_classic_host_smoke PRIVATE rm64_classic)
    set_target_properties(rm64_classic_host_smoke PROPERTIES CXX_EXTENSIONS OFF)
    add_test(NAME rm64_classic.host_smoke COMMAND rm64_classic_host_smoke)
    set_tests_properties(rm64_classic.host_smoke PROPERTIES TIMEOUT 10)

    add_executable(rm64_classic_imd_probe tests/imd_probe.cpp)
    target_link_libraries(rm64_classic_imd_probe PRIVATE rm64_classic)
    add_executable(rm64_classic_imd_test tests/imd_reader_test.cpp)
    target_link_libraries(rm64_classic_imd_test PRIVATE rm64_classic)
    add_test(NAME rm64_classic.imd_reader COMMAND rm64_classic_imd_test)
    add_executable(rm64_classic_judgement_probe tests/judgement_probe.cpp)
    target_link_libraries(rm64_classic_judgement_probe PRIVATE rm64_classic)
    add_executable(rm64_classic_session_test tests/session_abi_test.cpp)
    target_link_libraries(rm64_classic_session_test PRIVATE rm64_classic)
    add_test(NAME rm64_classic.session_abi COMMAND rm64_classic_session_test)
    add_executable(rm64_classic_session_probe tests/session_probe.cpp)
    target_link_libraries(rm64_classic_session_probe PRIVATE rm64_classic)
endif()
