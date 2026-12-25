#include "rm64/papa_live_score.h"

#include <algorithm>

namespace rm64::papa {

rm64_papa_184_judgement_output apply_miss_protection(
    rm64_papa_184_judgement_input judgement, std::int32_t& remaining) {
    // config +0x18 is consumed before the PaPa result bank records the grade.
    if (judgement.raw_grade != 3) return {judgement.raw_grade, 0, {}};
    if (remaining > 0) {
        --remaining;
        return {2, 2, {17, 16}};
    }
    return {3, 1, {16, 0}};
}

void PapaLiveScore::submit(std::int32_t grade) {
    switch (grade) {
    case 0:
        score += 12;
        ++amazing;
        break;
    case 1:
        score += 10;
        ++perfect;
        break;
    case 2:
        score += 5;
        ++great;
        break;
    case 3:
        ++miss;
        combo = 0;
        return;
    default:
        return;
    }
    ++combo;
    max_combo = std::max(max_combo, combo);
}

} // namespace rm64::papa
