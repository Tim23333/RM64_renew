#include "rm64/papa_session_abi.h"
#include "rm64/papa_contacts.h"

#include <cstdint>
#include <limits>

namespace {

using rm64::papa::touch_coordinate_halfword;

std::int16_t project_axis(std::int32_t value, std::int32_t dimension, float logical_extent) {
    // JNI loads a signed halfword. 0x12EB94 divides in single precision,
    // then multiplies by the logical extent and stores the truncated halfword.
    const float fraction = static_cast<float>(touch_coordinate_halfword(value)) / static_cast<float>(dimension);
    return touch_coordinate_halfword(static_cast<std::int32_t>(fraction * logical_extent));
}

} // namespace

extern "C" int32_t rm64_papa_touch_slots_init(rm64_papa_touch_slots* mapper) {
    if (!mapper) return RM64_PAPA_INVALID;
    for (auto& slot : mapper->slots) slot = {-1, 0};
    return RM64_PAPA_OK;
}

extern "C" int32_t rm64_papa_touch_slots_clear(rm64_papa_touch_slots* mapper) {
    if (!mapper) return RM64_PAPA_INVALID;
    // 0x12DA80 clears the active bytes, retaining each slot's stored ID.
    for (auto& slot : mapper->slots) slot.active = 0;
    return RM64_PAPA_OK;
}

extern "C" int32_t rm64_papa_touch_slots_route_view(rm64_papa_touch_slots* mapper, uint32_t action,
                                                    int32_t pointer_id, int32_t view_x, int32_t view_y,
                                                    int32_t view_width, int32_t view_height,
                                                    rm64_papa_input* out, uint32_t* emitted) {
    if (view_width <= 0 || view_height <= 0) return RM64_PAPA_INVALID;
    return rm64_papa_touch_slots_route(mapper, action, pointer_id,
                                      project_axis(view_x, view_width, 960.0f),
                                      project_axis(view_y, view_height, 640.0f), out, emitted);
}

extern "C" int32_t rm64_papa_touch_slots_route_motion_event(rm64_papa_touch_slots* mapper, uint32_t android_action,
                                                            const rm64_papa_view_pointer* pointers,
                                                            uint32_t pointer_count, int32_t view_width,
                                                            int32_t view_height, rm64_papa_input* out,
                                                            uint32_t capacity, uint32_t* written) {
    if (!mapper || !written || view_width <= 0 || view_height <= 0) return RM64_PAPA_INVALID;
    *written = 0;
    uint32_t action;
    uint32_t first = 0, count = pointer_count;
    const auto kind = android_action & 0xff;
    // Target DEX 0x239F68 dispatches the Android action before iterating pointer indices.
    switch (kind) {
    case 0: // ACTION_DOWN
    case 5: // ACTION_POINTER_DOWN
        action = RM64_PAPA_DOWN;
        break;
    case 1: // ACTION_UP
    case 6: // ACTION_POINTER_UP
        action = RM64_PAPA_UP;
        break;
    case 2: action = RM64_PAPA_MOVE; break;
    case 3: action = RM64_PAPA_UP; break; // ACTION_CANCEL
    default: return RM64_PAPA_OK;
    }
    if (kind != 2 && kind != 3) {
        first = (android_action >> 8) & 0xff;
        if (first >= pointer_count) return RM64_PAPA_INVALID;
        count = 1;
    }
    if (count == 0) return RM64_PAPA_OK;
    if (!pointers || !out || count > capacity) return RM64_PAPA_INVALID;
    for (uint32_t i = 0; i < count; ++i) {
        if (pointers[first + i].pointer_id < 0) return RM64_PAPA_INVALID;
    }
    for (uint32_t i = 0; i < count; ++i) {
        const auto& pointer = pointers[first + i];
        auto& edge = out[*written];
        uint32_t emitted;
        rm64_papa_touch_slots_route_view(mapper, action, pointer.pointer_id, pointer.view_x, pointer.view_y,
                                        view_width, view_height, &edge, &emitted);
        *written += emitted;
    }
    return RM64_PAPA_OK;
}

extern "C" int32_t rm64_papa_touch_dispatch_gate(int32_t* remaining_frames, uint32_t* may_pop) {
    if (!remaining_frames || !may_pop) return RM64_PAPA_INVALID;
    // 0x12DBF0–0x12DC08 uses the count before decrementing.
    *may_pop = *remaining_frames == 0;
    if (*remaining_frames > 0) --*remaining_frames;
    return RM64_PAPA_OK;
}

extern "C" int32_t rm64_papa_touch_dispatch_filter(rm64_papa_touch_dispatch* dispatch,
                                                    const rm64_papa_input* input, uint32_t* emitted) {
    if (!dispatch || !input || !emitted || input->action < RM64_PAPA_DOWN || input->action > RM64_PAPA_UP) {
        return RM64_PAPA_INVALID;
    }
    // The original TouchScreen consumer compares against a shared point, not the slot.
    *emitted = input->action != RM64_PAPA_MOVE || input->x != dispatch->last_x || input->y != dispatch->last_y;
    if (*emitted && input->action != RM64_PAPA_UP) {
        dispatch->last_x = input->x;
        dispatch->last_y = input->y;
    }
    return RM64_PAPA_OK;
}

extern "C" int32_t rm64_papa_android_frame_delta(uint32_t previous_ms, uint32_t current_ms) {
    // 0x190350 takes a word difference then substitutes 0 when its sign bit is set.
    const auto elapsed = current_ms - previous_ms;
    return elapsed <= static_cast<uint32_t>(std::numeric_limits<int32_t>::max())
        ? static_cast<int32_t>(elapsed) : 0;
}

extern "C" int32_t rm64_papa_touch_slots_route(rm64_papa_touch_slots* mapper, uint32_t action,
                                              int32_t pointer_id, int16_t x, int16_t y,
                                              rm64_papa_input* out, uint32_t* emitted) {
    if (!mapper || !out || !emitted || pointer_id < 0 || action < RM64_PAPA_DOWN || action > RM64_PAPA_UP) {
        return RM64_PAPA_INVALID;
    }
    *emitted = 0;
    // Original TouchScreen 0x12E340 selects the first free slot on DOWN.
    // MOVE and UP find the first matching stored ID, then check its active bit.
    for (std::uint32_t index = 0; index < RM64_PAPA_TOUCH_SLOT_COUNT; ++index) {
        auto& slot = mapper->slots[index];
        if (action == RM64_PAPA_DOWN) {
            if (slot.active) continue;
            slot = {pointer_id, 1};
        } else {
            if (slot.pointer_id != pointer_id) continue;
            if (!slot.active) return RM64_PAPA_OK;
            if (action == RM64_PAPA_UP) slot.active = 0;
        }
        *out = {action, index, x, y};
        *emitted = 1;
        return RM64_PAPA_OK;
    }
    return RM64_PAPA_OK;
}
