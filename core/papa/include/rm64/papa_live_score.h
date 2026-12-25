#ifndef RM64_PAPA_LIVE_SCORE_H
#define RM64_PAPA_LIVE_SCORE_H

#include "rm64/papa_personal_184.h"

#include <cstdint>

namespace rm64::papa {

// Mode-2 branch with the ordinary property-8 miss protection enabled.
// The caller has established that secondary role effects and judgement upgrades
// are inactive. This is the state used for the ordinary-role comparison.
rm64_papa_184_judgement_output apply_miss_protection(
    rm64_papa_184_judgement_input judgement, std::int32_t& remaining);

struct PapaLiveScore {
    std::int32_t score = 0;
    std::uint32_t combo = 0;
    std::uint32_t max_combo = 0;
    std::uint32_t amazing = 0;
    std::uint32_t perfect = 0;
    std::uint32_t great = 0;
    std::uint32_t miss = 0;

    // Apply one final grade in submission order. -1 has no score effect.
    void submit(std::int32_t grade);
};

} // namespace rm64::papa

#endif
