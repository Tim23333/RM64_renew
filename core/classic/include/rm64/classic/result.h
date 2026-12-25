#ifndef RM64_CLASSIC_RESULT_H
#define RM64_CLASSIC_RESULT_H

#include "rm64/classic/scoring.h"

namespace rm64::classic {

enum class Outcome { complete = 0, failed = 1, quit = 2 };

struct ResultStats {
    ScoreState score;
    float accuracy;
    float quality_ratio;
    std::uint32_t quality;
    std::uint32_t rating;
};

struct ResultAdjustment {
    std::int64_t score_delta = 0;
    std::uint32_t rule = 0;
};

// Internal rules receive the already computed base result. The public ABI selects authored roles.
using TerminalSkill = ResultAdjustment (*)(const ResultStats&, const RoleState&) noexcept;

struct FrozenResult {
    Outcome outcome;
    std::uint32_t failure_reason;
    ChartTime chart_us;
    ResultStats base;
    ResultStats final;
    ResultAdjustment adjustment;
    std::uint32_t role_perfect_added;
    std::uint32_t role_miss_reduced;
};

[[nodiscard]] std::uint32_t classic_rating(std::int64_t score, std::int64_t maximum) noexcept;
[[nodiscard]] ResultStats summarize_result(const ScoreState& score, std::uint32_t quota, std::size_t rows) noexcept;
[[nodiscard]] ChartTime classic_final_note_end(const ChartData& chart) noexcept;

class ResultLatch final {
public:
    bool freeze(Outcome outcome, std::uint32_t reason, ChartTime chart_us, const ScoreState& score,
                std::uint32_t quota, std::size_t rows, const RoleState& role,
                TerminalSkill skill = nullptr) noexcept;
    [[nodiscard]] const std::optional<FrozenResult>& read() const noexcept { return frozen_; }

private:
    std::optional<FrozenResult> frozen_;
};

} // namespace rm64::classic

#endif
