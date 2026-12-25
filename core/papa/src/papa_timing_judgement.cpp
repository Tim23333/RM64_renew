#include "rm64/papa_timing_judgement.h"

#include <array>

namespace rm64::papa {
namespace {

constexpr std::array<int32_t, 3> base_windows_ms{10, 100, 200};

int32_t grade(int64_t delta_ms, const std::array<int32_t, 3>& windows_ms) {
    const auto distance_ms = delta_ms < 0 ? -delta_ms : delta_ms;
    for (int32_t i = 0; i < 3; ++i) {
        if (distance_ms <= windows_ms[i]) return i;
    }
    return delta_ms > windows_ms.back() ? 3 : -1;
}

} // namespace

bool PapaRoleTimingLifetime::active() const {
    if (duration_ms == 0) return true;
    // Native 0x3E5710–0x3E572C compares a wrapping unsigned wall-clock delta.
    return wall_clock_ms(context) - started_ms < duration_ms;
}

std::int32_t PapaTimingProperty::sample() const {
    return !lifetime || lifetime->active() ? value : 0;
}

rm64_papa_184_judgement_input grade_note_timing(int32_t head_tick_ms,
                                               int32_t matched_clock_ms,
                                               PapaTimingProperty property) {
    // 0x3B7E24/38/54 sample 0x1A6634 in window order before comparison.
    auto primary_windows_ms = base_windows_ms;
    for (auto& window : primary_windows_ms) {
        const float scaled_property = static_cast<float>(property.sample()) * 19.0f;
        const float gain_ms = scaled_property / 100.0f;
        window = static_cast<int32_t>(static_cast<float>(window) + gain_ms);
    }

    const auto delta_ms = static_cast<int64_t>(matched_clock_ms) - head_tick_ms;
    return {grade(delta_ms, primary_windows_ms), grade(delta_ms, base_windows_ms), 255};
}

} // namespace rm64::papa
