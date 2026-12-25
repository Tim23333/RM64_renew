#include "rm64/classic_session_abi.h"

#include <stddef.h>

_Static_assert(sizeof(rm64_classic_stats) == 64, "Classic six grade statistics layout");
_Static_assert(sizeof(rm64_classic_result) == 224, "Classic frozen result layout");
_Static_assert(offsetof(rm64_classic_event, sequence) == 16, "Classic event sequence offset");
_Static_assert(offsetof(rm64_classic_input, action) == 16, "Classic input action offset");

/* Compiled as C and linked against C++ to check the public language boundary. */
int rm64_classic_test_c_connector(void) {
    uint32_t (*version)(void) = &rm64_classic_abi_version;
    rm64_classic_status (*offset)(rm64_classic_session*, rm64_classic_context, int64_t, int32_t) =
        &rm64_classic_set_judge_offset;
    rm64_classic_status (*clock)(const rm64_classic_session*, int64_t*, int32_t*) =
        &rm64_classic_get_judge_clock;
    rm64_classic_status (*items)(rm64_classic_session*, rm64_classic_context, const uint32_t*, uint32_t) =
        &rm64_classic_configure_items;
    rm64_classic_result result;
    rm64_classic_close(NULL);
    return version() == 3u && rm64_classic_get_result(NULL, &result) == RM64_CLASSIC_INVALID_ARGUMENT &&
        offset(NULL, (rm64_classic_context){0, 0}, 0, 0) == RM64_CLASSIC_INVALID_ARGUMENT &&
        clock(NULL, NULL, NULL) == RM64_CLASSIC_INVALID_ARGUMENT &&
        items(NULL, (rm64_classic_context){0, 0}, NULL, 0) == RM64_CLASSIC_INVALID_ARGUMENT;
}
