#include "rm64/classic/judgement.h"

#include <algorithm>
#include <cmath>
#include <limits>

namespace rm64::classic {

TimingGrade classify_classic_window(ChartTime note_us, ChartTime observed_us, int primary_bonus_ms) noexcept {
    constexpr int half_widths[] = {34, 50, 75, 105, 200};
    const auto center = static_cast<float>(static_cast<double>(note_us) / 1000.0);
    const auto observed = static_cast<float>(static_cast<double>(observed_us) / 1000.0);
    for (int grade = 0; grade < 5; ++grade) {
        const float half_width = static_cast<float>(half_widths[grade] + primary_bonus_ms);
        if (observed > center - half_width && observed <= center + half_width) {
            return {grade, static_cast<int>(std::abs(observed - center))};
        }
    }
    return {observed > center + static_cast<float>(200 + primary_bonus_ms) ? 5 : -1, -1};
}

ChartTime classic_hold_step(const ChartData& chart, ChartTime note_us) noexcept {
    const auto& tempos = chart.tempos();
    // 0x25FB88 scans file order and uses the row before the first strictly later one.
    // Keep that exact order for legacy unsorted tables. Equal ticks use the last row.
    const auto next = chart.tempos_ordered()
        ? std::upper_bound(tempos.begin(), tempos.end(), note_us,
                           [](ChartTime t, const TempoPoint& point) { return t < point.time_us; })
        : std::find_if(tempos.begin(), tempos.end(),
                       [note_us](const TempoPoint& point) { return point.time_us > note_us; });
    // Some charts omit a closing tempo marker. Extend only a chronological
    // table, within the 10 s action horizon accepted by the legacy catalog.
    if (next == tempos.end()) {
        constexpr ChartTime max_gap_us = 10000000;
        if (tempos.empty() || note_us > chart.duration_us() || note_us - tempos.back().time_us > max_gap_us ||
            !chart.tempos_ordered()) return 0;
    }
    // Some authored charts start a Hold just before their first tempo marker.
    // Extend the declared opening tempo back to those notes, without changing their time.
    const auto active = next == tempos.begin() ? next : next - 1;
    const double milliseconds = (60000.0 / active->bpm) * 0.25;
    if (milliseconds < 1 || milliseconds > std::numeric_limits<std::int32_t>::max()) return 0;
    return static_cast<ChartTime>(milliseconds) * 1000;
}

} // namespace rm64::classic
