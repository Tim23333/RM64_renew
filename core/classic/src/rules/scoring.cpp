#include "rm64/classic/scoring.h"

#include "rm64/classic/judgement.h"

#include <algorithm>
#include <limits>
#include <stdexcept>

namespace rm64::classic {
namespace {

float multiplier(std::uint32_t combo) {
    if (combo <= 20) return 1.f;
    if (combo <= 50) return 1.66f;
    if (combo <= 100) return 2.33f;
    return 3.f;
}

} // namespace

ChartScoring prepare_scoring(const ChartData& chart, ChartTime practice_start_us) {
    ChartScoring result{0, std::vector<ChartTime>(chart.notes().size())};
    std::uint64_t quota = 0;
    chart.visit_gestures([&](ChartTime start, const ChartNote& note) {
        if (start < practice_start_us) return;
        // Release uses the matched root's quarter, including a Slide leading into a Hold.
        auto& step = result.hold_steps[note.id];
        if (note.kind == NoteKind::hold || note.chain == ChainPosition::head) {
            step = classic_hold_step(chart, note.time_us);
        }
        if (note.kind == NoteKind::slide && note.next) return;
        if (note.kind == NoteKind::hold) {
            if (step == 0) throw std::invalid_argument("Classic Hold quota requires a valid quarter");
            quota += static_cast<std::uint64_t>(note.hold_duration_us() / step);
        }
        ++quota;
    });
    if (quota > std::numeric_limits<std::uint32_t>::max()) throw std::invalid_argument("Classic quota overflow");
    result.quota = static_cast<std::uint32_t>(quota);
    return result;
}

std::uint32_t classic_chart_quota(const ChartData& chart, ChartTime practice_start_us) {
    return prepare_scoring(chart, practice_start_us).quota;
}

std::int64_t classic_max_score(std::uint32_t quota) noexcept {
    if (quota <= 20) return 200LL * quota;
    // Chart maximum is the original grouped f32 path, independent of live accumulation.
    if (quota <= 50) {
        const float bonus = static_cast<float>(quota - 20) * 1.66f * 200.f;
        return static_cast<std::int64_t>(bonus + 4000.f);
    }
    if (quota <= 100) {
        const float bonus = static_cast<float>(quota - 50) * 2.33f * 200.f;
        return static_cast<std::int64_t>((bonus + 9960.f) + 4000.f);
    }
    const auto bonus = static_cast<float>(600LL * (quota - 100));
    return static_cast<std::int64_t>(((bonus + 23300.f) + 9960.f) + 4000.f);
}

Scoring::Scoring(RoleProfile role) noexcept
    : heal_(19 + 19 * role.heal_property / 100), damage_(950 - 950 * role.damage_property / 100) {
    state_.max_life = 10000 + 100 * role.life_property;
    state_.life = state_.max_life;
}

void Scoring::commit(int adjusted, bool super_time_active) noexcept {
    if (adjusted < 0) return;
    ++state_.grades[adjusted];
    if (adjusted == 5) {
        if (!super_time_active) {
            state_.combo = 0;
            if (state_.life > 0) state_.damage_total += damage_;
            state_.life -= damage_;
        }
        return;
    }
    const auto heal = std::min<std::int64_t>(heal_, state_.max_life - state_.life);
    state_.life += heal;
    state_.heal_total += heal;
    state_.max_combo = std::max(state_.max_combo, ++state_.combo);
    constexpr float base[] = {200, 183, 173, 163, 80};
    const float increment = base[adjusted] * multiplier(state_.combo);
    state_.score = static_cast<std::int64_t>(static_cast<float>(state_.score) + increment);
}

} // namespace rm64::classic
