if(INPUT_PATH)
    set(redirect INPUT_FILE "${INPUT_PATH}")
endif()
if(CHART)
    set(chart_argument "${CHART}")
endif()
execute_process(
    COMMAND ${EMULATOR} "${REPLAYER}" ${MODE} ${chart_argument}
    ${redirect}
    RESULT_VARIABLE result
    OUTPUT_VARIABLE trace
    ERROR_VARIABLE diagnostics
)
if(NOT result STREQUAL "0")
    message(FATAL_ERROR "${MODE} exited with ${result}\n${diagnostics}")
endif()

string(REPLACE "\r\n" "\n" trace "${trace}")
string(SHA256 sha256 "${trace}")
if(NOT sha256 STREQUAL EXPECTED_SHA256)
    set(actual "${CMAKE_CURRENT_BINARY_DIR}/${TRACE_NAME}.actual.tsv")
    file(WRITE "${actual}" "${trace}")
    message(FATAL_ERROR
        "${MODE} trace changed\nExpected: ${EXPECTED_SHA256}\nActual:   ${sha256}\nTrace: ${actual}")
endif()
