#ifndef RM64_PAPA_TIMING_JUDGEMENT_H
#define RM64_PAPA_TIMING_JUDGEMENT_H

#include "rm64/papa_personal_184.h"

#include <cstdint>

namespace rm64::papa {

struct PapaRoleTimingLifetime {
    bool active() const;

    std::uint32_t started_ms = 0;
    std::uint32_t duration_ms = 0;
    std::uint32_t (*wall_clock_ms)(void*) = nullptr;
    void* context = nullptr;
};

struct PapaTimingProperty {
    PapaTimingProperty(std::int32_t value, const PapaRoleTimingLifetime* lifetime = nullptr)
        : value(value), lifetime(lifetime) {}

    std::int32_t sample() const;

    std::int32_t value;
    const PapaRoleTimingLifetime* lifetime;
};

// Uses the stage clock at binding for both the head and its later segments.
// The three primary window queries sample the current effective property 1.
// -1 is outside the window on the early side. 3 is outside on the late side.
rm64_papa_184_judgement_input grade_note_timing(int32_t head_tick_ms,
                                               int32_t matched_clock_ms,
                                               PapaTimingProperty property);

} // namespace rm64::papa

#endif
