#include "rm64/papa_personal_184.h"

#include <algorithm>
#include <limits>

extern "C" int32_t rm64_papa_184_opening_step(
    uint8_t items_visible, uint8_t role_mask_visible, int32_t delta_ms,
    rm64_papa_184_start_update start_update, void* context) {
    if (items_visible || role_mask_visible) return RM64_PAPA_184_HELD;
    if (!start_update) return RM64_PAPA_184_INVALID;
    return start_update(context, delta_ms);
}

extern "C" int32_t rm64_papa_184_enter_clock(int32_t entered_clock_ms, int32_t saved_offset_ms) {
    if (saved_offset_ms < -RM64_PAPA_184_OFFSET_LIMIT_MS || saved_offset_ms > RM64_PAPA_184_OFFSET_LIMIT_MS) {
        return entered_clock_ms;
    }
    const int64_t shifted = static_cast<int64_t>(entered_clock_ms) + saved_offset_ms;
    if (shifted < std::numeric_limits<int32_t>::min() || shifted > std::numeric_limits<int32_t>::max()) {
        return entered_clock_ms;
    }
    return static_cast<int32_t>(shifted);
}

extern "C" int32_t rm64_papa_184_role_adjust(
    uint32_t role_id, rm64_papa_184_role_state* state,
    rm64_papa_184_judgement_input input, rm64_papa_184_base_adjust base_adjust,
    void* context, rm64_papa_184_judgement_output* out) {
    if (!state || !base_adjust || !out) return RM64_PAPA_184_INVALID;
    *out = {};
    if (role_id != RM64_PAPA_184_DREAM_ROLE) {
        out->grade = base_adjust(context, state, input);
        return 1;
    }

    // These are pre-call counters. The base adjustment may use or update them.
    const int32_t protection = state->protection_remaining;
    const int32_t long_fill = state->long_fill_remaining;
    if (long_fill < state->previous_long_fill) {
        // The long-fill correction already paid for this event.
        state->protection_remaining = 0;
        base_adjust(context, state, input);
        state->protection_remaining = protection;
        state->previous_long_fill = long_fill;
        out->grade = 0;
        return 1;
    }

    out->grade = base_adjust(context, state, input);
    state->previous_long_fill = long_fill;
    if (out->grade < 1 || out->grade > 5 || protection <= 0) return 1;
    if (state->protection_remaining == protection) {
        --state->protection_remaining;
        out->event_count = 2;
        out->events[0] = 21;
        out->events[1] = 16;
    }
    out->grade = 0;
    return 1;
}

namespace {

void put_u16(uint8_t* bytes, uint32_t value) {
    bytes[0] = static_cast<uint8_t>(value);
    bytes[1] = static_cast<uint8_t>(value >> 8);
}

void put_u32(uint8_t* bytes, uint32_t value) {
    put_u16(bytes, value);
    put_u16(bytes + 2, value >> 16);
}

}

extern "C" int32_t rm64_papa_184_summary(
    const rm64_papa_184_finalized* finalized, uint8_t* response, size_t capacity) {
    if (!finalized) return 0;
    if (!response || capacity < RM64_PAPA_184_SUMMARY_SIZE) return RM64_PAPA_184_INVALID;

    const uint32_t score = static_cast<uint32_t>(finalized->finalized_score);
    std::fill_n(response, RM64_PAPA_184_SUMMARY_SIZE, uint8_t{0});
    response[2] = finalized->stars;
    put_u32(response + 3, score);
    put_u32(response + 7, score);
    put_u16(response + 11, finalized->max_combo);
    put_u16(response + 32, finalized->amazing);
    put_u16(response + 34, finalized->perfect);
    put_u16(response + 36, finalized->great);
    put_u16(response + 38, finalized->miss);
    return 1;
}

extern "C" int32_t rm64_papa_184_record_score(
    enum rm64_papa_184_outcome outcome, int32_t live_score, int32_t finalized_score,
    int32_t* out_score) {
    if (!out_score) {
        return RM64_PAPA_184_INVALID;
    }
    int32_t score;
    switch (outcome) {
    case RM64_PAPA_184_COMPLETED:
        score = finalized_score;
        break;
    case RM64_PAPA_184_FAILED:
    case RM64_PAPA_184_QUIT:
        score = live_score;
        break;
    default:
        return RM64_PAPA_184_INVALID;
    }
    if (score < 0) {
        return RM64_PAPA_184_INVALID;
    }
    *out_score = score;
    return 1;
}
