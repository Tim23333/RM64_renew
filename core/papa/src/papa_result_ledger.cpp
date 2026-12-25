#include "rm64/papa_result_ledger.h"

#include <algorithm>
#include <limits>

namespace rm64::papa {

PapaResultLedger::PapaResultLedger(PapaResultSetup setup)
    : setup_(setup), life_(setup.life_capacity),
      star_points_(36.0f + static_cast<float>(setup.starting_star_bonus)) {}

void PapaResultLedger::configure_stars(PapaStarSetup setup) {
    // 0x39408C–0x3940B4 selects the bonus only when a chart row exists.
    const auto bonus = setup.selected_chart_level && *setup.selected_chart_level <= setup.bonus_max_level ?
        setup.bonus_points : 0;
    star_points_ = 36.0f + static_cast<float>(bonus);
    setup_.star_loss_per_miss = setup.miss_loss;
}

void PapaResultLedger::apply_star_gain_boost() {
    // 0x1D92CC–0x1D92D8 truncates the current value before multiplying.
    star_gain_per_hit_ = static_cast<float>(static_cast<std::int32_t>(star_gain_per_hit_)) * 1.5f;
}

bool PapaResultLedger::submit(std::int32_t grade, bool counts_for_chart, bool suppress_miss_damage) {
    if (frozen_) return false;
    live_.submit(grade);
    ++entry_count_;
    if (grade >= 0 && grade <= 2) {
        life_ = static_cast<std::int32_t>(std::min<std::int64_t>(
            static_cast<std::int64_t>(life_) + setup_.life_per_hit, setup_.life_capacity));
        if (counts_for_chart) {
            ++chart_hits_;
            if (grade != 2) star_points_ = std::min(star_points_ + star_gain_per_hit_, 144.0f);
        }
    } else if (grade == 3) {
        if (!suppress_miss_damage) {
            life_ = static_cast<std::int32_t>(std::max<std::int64_t>(
                static_cast<std::int64_t>(life_) - setup_.life_per_miss, 0));
        }
        star_points_ = std::max(star_points_ - static_cast<float>(setup_.star_loss_per_miss), 0.0f);
    }
    return true;
}

std::uint8_t PapaResultLedger::stars() const {
    // Converting before dividing mirrors 0x39420C and the signed divide by 36.
    const float capped = std::clamp(star_points_, 0.0f, 144.0f);
    return static_cast<std::uint8_t>(static_cast<std::int32_t>(capped) / 36 + 1);
}

std::int32_t PapaResultLedger::hud_star_points() const {
    // The HUD passes the original accumulator through __fixsfsi (0x4C6418).
    constexpr auto limit = std::numeric_limits<std::int32_t>::max();
    return star_points_ >= static_cast<float>(limit) ? limit : static_cast<std::int32_t>(star_points_);
}

PapaFinalResult PapaResultLedger::finalize(std::int32_t chart_note_count) const {
    const auto star_count = stars();
    const bool all_amazing_or_perfect = live_.amazing + live_.perfect == entry_count_;
    // ARM32 Bionic's __aeabi_uidiv returns zero for a zero denominator.
    const auto combo_quotient = entry_count_ == 0 ? 0u : live_.max_combo / entry_count_;
    auto points = static_cast<std::uint32_t>(live_.score);
    if (combo_quotient == 0) points += 10;
    if (live_.miss == 0) points += 80;
    if (all_amazing_or_perfect) points += 150;
    if (star_count == 3) points += 20;
    else if (star_count == 4) points += 40;
    else if (star_count == 5) points += 80;

    // 0x39488C–0x3948B8 uses soft-float division. The only zero-note
    // session has zero chart hits, so Bionic returns quiet NaN for 0/0.
    const auto hit_ratio = chart_note_count == 0 && chart_hits_ == 0
        ? std::numeric_limits<float>::quiet_NaN()
        : static_cast<float>(chart_hits_) / static_cast<float>(chart_note_count);
    return {
        {star_count, static_cast<std::int32_t>(points), live_.max_combo,
         live_.amazing, live_.perfect, live_.great, live_.miss},
        static_cast<std::uint32_t>(live_.score),
        hit_ratio,
        static_cast<float>(combo_quotient),
        all_amazing_or_perfect,
    };
}

bool PapaResultLedger::freeze(rm64_papa_184_outcome outcome, std::int32_t chart_note_count) {
    if (frozen_) return false;
    PapaFrozenResult result{outcome, 0, std::nullopt};
    // 0x399FB4 (complete) and 0x394F78 (failed) both call 0x3947F4.
    if (outcome == RM64_PAPA_184_COMPLETED || outcome == RM64_PAPA_184_FAILED) {
        result.rollup = finalize(chart_note_count);
    }
    const auto final_score = result.rollup ? result.rollup->summary.finalized_score : 0;
    if (rm64_papa_184_record_score(outcome, live_.score, final_score, &result.record_score) != 1) {
        return false;
    }
    frozen_ = result;
    return true;
}

} // namespace rm64::papa
