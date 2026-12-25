#ifndef RM64_CLASSIC_SUPER_TIME_H
#define RM64_CLASSIC_SUPER_TIME_H

#include "rm64/classic/chart_data.h"

namespace rm64::classic {

struct AdjustedJudgement;

enum class SuperTimeMode { disabled, automatic, manual };

struct SuperTimeState {
    std::uint32_t charge = 0;
    std::uint32_t target = 0;
    ChartTime remaining_us = 0;
    std::uint32_t starts = 0;
    std::uint32_t protections = 0;
};

class SuperTime final {
public:
    explicit SuperTime(SuperTimeMode mode, std::uint32_t quota, int threshold = 30,
                       ChartTime duration_us = 10000000) noexcept;
    [[nodiscard]] const SuperTimeState& state() const noexcept { return state_; }
    [[nodiscard]] bool active() const noexcept { return state_.remaining_us > 0; }
    [[nodiscard]] bool ready() const noexcept;
    [[nodiscard]] bool protects_hit(int raw) const noexcept;
    void apply_protection(int raw, AdjustedJudgement& adjusted) const noexcept;
    void advance(ChartTime delta_us) noexcept;
    void observe(int raw, bool protected_grade) noexcept;
    [[nodiscard]] bool request_manual() noexcept;
    void try_automatic() noexcept;

private:
    [[nodiscard]] bool start() noexcept;

    SuperTimeMode mode_;
    ChartTime duration_us_;
    int threshold_;
    SuperTimeState state_;
};

} // namespace rm64::classic

#endif
