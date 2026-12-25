#include "rm64/papa_hold_release.h"

#include <limits>

namespace rm64::papa {

std::optional<HoldSegmentPosition> sample_hold_segment(const MdeNote& note,
                                                      std::int32_t stage_clock_ms) {
    if ((note.kind != MdeNoteKind::Hold && note.kind != MdeNoteKind::LongSlide) ||
        !note.tail || note.tail->judgement_count < 2) {
        return std::nullopt;
    }

    const auto count = note.tail->judgement_count;
    const auto span = static_cast<std::int64_t>(note.tail->end_tick_ms) - note.tick_ms;
    if (span < count - 1 || span > std::numeric_limits<std::int32_t>::max()) return std::nullopt;
    const auto step = static_cast<std::int32_t>(span) / (count - 1);

    // 1.8.4 personal 0x3BAFA0 (Hold) and 0x3BCF78 (LongSlide).
    const auto elapsed = static_cast<std::int64_t>(stage_clock_ms) - note.tick_ms;
    const float ratio = static_cast<float>(elapsed) / static_cast<float>(step);
    const float shifted = ratio + 1.0f;
    if (static_cast<double>(shifted) < std::numeric_limits<std::int32_t>::min() ||
        static_cast<double>(shifted) > std::numeric_limits<std::int32_t>::max()) {
        return std::nullopt;
    }

    return HoldSegmentPosition{step, static_cast<std::int32_t>(shifted)};
}

std::optional<HoldReleasePosition> sample_hold_release(const MdeNote& note,
                                                       std::int32_t stage_clock_ms) {
    const auto position = sample_hold_segment(note, stage_clock_ms);
    if (!position) return std::nullopt;

    const auto [step, segment] = *position;
    const auto count = note.tail->judgement_count;
    // The detach branch is still reached before the end of the authored span.
    if (segment < count - 3) return HoldReleasePosition{step, segment, HoldReleaseZone::Early};
    if (segment < count - 1) return HoldReleasePosition{step, segment, HoldReleaseZone::TailWindow};
    return HoldReleasePosition{step, segment, HoldReleaseZone::DetachOnly};
}

} // namespace rm64::papa
