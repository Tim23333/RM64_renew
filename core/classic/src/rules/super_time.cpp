#include "rm64/classic/super_time.h"

#include "rm64/classic/role.h"

#include <algorithm>

namespace rm64::classic {

SuperTime::SuperTime(SuperTimeMode mode, std::uint32_t quota, int threshold, ChartTime duration_us) noexcept
    : mode_(mode), duration_us_(duration_us), threshold_(threshold) {
    if (threshold > 0) state_.target = static_cast<std::uint32_t>(std::uint64_t{quota} * threshold / 100);
}

bool SuperTime::ready() const noexcept {
    return mode_ != SuperTimeMode::disabled && !active() && threshold_ > 24 &&
           state_.target > 0 && state_.charge >= state_.target;
}

bool SuperTime::protects_hit(int raw) const noexcept {
    return active() && raw >= 0 && raw < 5;
}

void SuperTime::apply_protection(int raw, AdjustedJudgement& adjusted) const noexcept {
    // The first gate precedes grade skills; the second follows a successful Miss rescue.
    if (protects_hit(raw) || (active() && raw == 5 && adjusted.grade < 5 && !adjusted.repaired)) {
        adjusted.grade = 0;
        adjusted.super_time = true;
    }
}

void SuperTime::advance(ChartTime delta_us) noexcept {
    if (active()) state_.remaining_us = std::max<ChartTime>(0, state_.remaining_us - delta_us);
}

void SuperTime::observe(int raw, bool protected_grade) noexcept {
    if (active()) {
        if (protected_grade) ++state_.protections;
    } else if (mode_ != SuperTimeMode::disabled && raw >= 0 && raw < 5) {
        ++state_.charge;
    }
}

bool SuperTime::start() noexcept {
    if (!ready()) return false;
    if (duration_us_ > 15000000) {
        duration_us_ = 0;
        state_.remaining_us = 0;
        return false;
    }
    state_.remaining_us = duration_us_;
    state_.charge = 0;
    ++state_.starts;
    return true;
}

bool SuperTime::request_manual() noexcept {
    return mode_ == SuperTimeMode::manual && start();
}

void SuperTime::try_automatic() noexcept {
    if (mode_ == SuperTimeMode::automatic) (void)start();
}

} // namespace rm64::classic
