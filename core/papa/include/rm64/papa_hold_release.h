#ifndef RM64_PAPA_HOLD_RELEASE_H
#define RM64_PAPA_HOLD_RELEASE_H

#include "rm64/papa_mde.h"

namespace rm64::papa {

enum class HoldReleaseZone { Early, TailWindow, DetachOnly };

struct HoldSegmentPosition {
    std::int32_t step_ms;
    std::int32_t segment;
};

struct HoldReleasePosition {
    std::int32_t step_ms;
    std::int32_t segment;
    HoldReleaseZone zone;
};

// Segment clock shared by the original release and held-note update paths.
std::optional<HoldSegmentPosition> sample_hold_segment(const MdeNote& note,
                                                      std::int32_t stage_clock_ms);

// Samples the original release comparison for the first matched touch of a
// Hold or LongSlide. Use the stage clock read at UP, in chart milliseconds.
// The zone selects a branch. Role counters and judgement submission live outside it.
// Returns no position for a non-hold or an invalid segment timeline.
std::optional<HoldReleasePosition> sample_hold_release(const MdeNote& note,
                                                       std::int32_t stage_clock_ms);

} // namespace rm64::papa

#endif
