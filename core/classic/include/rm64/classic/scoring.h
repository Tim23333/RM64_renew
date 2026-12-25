#ifndef RM64_CLASSIC_SCORING_H
#define RM64_CLASSIC_SCORING_H

#include "rm64/classic/chart_data.h"
#include "rm64/classic/role.h"

#include <array>
#include <vector>

namespace rm64::classic {

struct ScoreState {
    std::int64_t score = 0;
    std::uint32_t combo = 0;
    std::uint32_t max_combo = 0;
    std::array<std::uint32_t, 6> grades{};
    std::int64_t life = 0;
    int max_life = 0;
    std::uint64_t heal_total = 0;
    std::uint64_t damage_total = 0;
};

// One pass computes both the score limit and the timing used during play.
struct ChartScoring {
    std::uint32_t quota;
    std::vector<ChartTime> hold_steps;
};

[[nodiscard]] ChartScoring prepare_scoring(const ChartData& chart, ChartTime practice_start_us = 0);
// A positive start counts only notes whose chain root is at or after the start.
[[nodiscard]] std::uint32_t classic_chart_quota(const ChartData& chart, ChartTime practice_start_us = 0);
[[nodiscard]] std::int64_t classic_max_score(std::uint32_t quota) noexcept;

class Scoring final {
public:
    explicit Scoring(RoleProfile role) noexcept;
    [[nodiscard]] const ScoreState& state() const noexcept { return state_; }
    void commit(int adjusted, bool super_time_active) noexcept;
    void refill_life() noexcept { state_.life = state_.max_life; }

private:
    ScoreState state_;
    int heal_;
    int damage_;
};

} // namespace rm64::classic

#endif
