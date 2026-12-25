#ifndef RM64_CLASSIC_JUDGEMENT_H
#define RM64_CLASSIC_JUDGEMENT_H

#include "rm64/classic/chart_data.h"

namespace rm64::classic {

struct TimingGrade {
    int raw; // -1 before the window, 0–4 inside, 5 after it
    int distance_ms;
};

[[nodiscard]] TimingGrade classify_classic_window(ChartTime note_us, ChartTime observed_us,
                                                  int primary_bonus_ms = 0) noexcept;
[[nodiscard]] ChartTime classic_hold_step(const ChartData& chart, ChartTime note_us) noexcept;

} // namespace rm64::classic

#endif
