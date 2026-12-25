#include "rm64/classic/result.h"

#include <algorithm>
#include <cstring>
#include <limits>

namespace rm64::classic {

std::uint32_t classic_rating(std::int64_t score, std::int64_t maximum) noexcept {
    constexpr auto last_finite_positive = 0x7f7fffff;
    if (score < 0 || maximum <= 0 || score > last_finite_positive || maximum > last_finite_positive) return 0;
    // Original Stage 6 loads score and maximum as raw words into 0x2D524C.
    const auto carrier = [](std::int64_t number) {
        static_assert(sizeof(float) == sizeof(std::uint32_t) && std::numeric_limits<float>::is_iec559);
        const auto bits = static_cast<std::uint32_t>(number);
        float value;
        std::memcpy(&value, &bits, sizeof(value));
        return value;
    };
    const float percentage = (carrier(score) / carrier(maximum)) * 100.f;
    constexpr float thresholds[] = {60.f, 80.f, 90.f, 95.f, 97.5f, 99.5f};
    return 1 + static_cast<std::uint32_t>(std::count_if(std::begin(thresholds), std::end(thresholds),
        [percentage](float threshold) { return percentage > threshold; }));
}

ResultStats summarize_result(const ScoreState& score, std::uint32_t quota, std::size_t rows) noexcept {
    const auto& grades = score.grades;
    const auto perfect = std::uint64_t{grades[0]} + grades[1] + grades[2] + grades[3];
    const float accuracy = quota ? static_cast<float>(perfect + grades[4]) / static_cast<float>(quota) : 0.f;
    const float weight = static_cast<float>(perfect) - 5.f * static_cast<float>(grades[5]);
    const float ratio = rows ? weight / static_cast<float>(rows) : 0.f;
    std::uint32_t quality = 6;
    if (quota && rows) {
        if (!grades[5] && ratio >= 1.f && quota == rows) quality = 0;
        else if (ratio >= 1.f) quality = 1;
        else if (ratio >= 0.97f) quality = 2;
        else if (ratio >= 0.90f) quality = 3;
        else if (ratio >= 0.87f) quality = 4;
        else if (ratio >= 0.85f) quality = 5;
    }
    return {score, accuracy, ratio, quality, classic_rating(score.score, classic_max_score(quota))};
}

ChartTime classic_final_note_end(const ChartData& chart) noexcept {
    // 0x260628 seeds only a leading Hold before its zero/one-record early return.
    if (chart.notes().size() == 1 && chart.notes().front().kind != NoteKind::hold) return 0;
    ChartTime end = 0;
    for (const auto& note : chart.notes()) {
        const auto tail = note.kind == NoteKind::hold ? note.hold_duration_us() + 200000 : 275000;
        end = std::max(end, note.time_us + tail);
    }
    return end;
}

bool ResultLatch::freeze(Outcome outcome, std::uint32_t reason, ChartTime chart_us, const ScoreState& score,
                         std::uint32_t quota, std::size_t rows, const RoleState& role, TerminalSkill skill) noexcept {
    if (frozen_) return false;
    const auto base = summarize_result(score, quota, rows);
    const auto adjustment = outcome == Outcome::complete && skill ? skill(base, role) : ResultAdjustment{};
    auto final = base;
    final.score.score += adjustment.score_delta;
    final.rating = classic_rating(final.score.score, classic_max_score(quota));
    frozen_.emplace(FrozenResult{outcome, reason, chart_us, base, final, adjustment,
        static_cast<std::uint32_t>(role.great_changes), static_cast<std::uint32_t>(role.miss_changes)});
    return true;
}

} // namespace rm64::classic
