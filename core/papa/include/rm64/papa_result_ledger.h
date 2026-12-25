#ifndef RM64_PAPA_RESULT_LEDGER_H
#define RM64_PAPA_RESULT_LEDGER_H

#include "rm64/papa_live_score.h"

#include <optional>

namespace rm64::papa {

struct PapaResultSetup {
    std::int32_t life_capacity;
    std::int32_t life_per_hit;
    std::int32_t life_per_miss;
    std::int32_t starting_star_bonus;
    std::int32_t star_loss_per_miss;
};

struct PapaStarSetup {
    std::optional<std::uint8_t> selected_chart_level;
    std::int32_t bonus_max_level;
    std::int32_t bonus_points;
    std::int32_t miss_loss;
};

struct PapaFinalResult {
    rm64_papa_184_finalized summary;
    std::uint32_t live_score;
    float chart_hit_ratio;
    float combo_ratio;
    bool all_amazing_or_perfect;
};

struct PapaFrozenResult {
    rm64_papa_184_outcome outcome;
    std::int32_t record_score;
    std::optional<PapaFinalResult> rollup;
};

class PapaResultLedger {
public:
    explicit PapaResultLedger(PapaResultSetup setup);

    void configure_stars(PapaStarSetup setup);
    void apply_star_gain_boost();
    float star_gain_per_hit() const { return star_gain_per_hit_; }
    // Consume the adjusted judgement and the original count flag.
    bool submit(std::int32_t grade, bool counts_for_chart, bool suppress_miss_damage);

    const PapaLiveScore& live() const { return live_; }
    std::int32_t life() const { return life_; }
    void restore_life() { if (!frozen_) life_ = setup_.life_capacity; }
    std::uint8_t stars() const;
    std::int32_t hud_star_points() const;

    // The stage supplies the resolved reason after its finish/revival checks.
    // Returns false if already frozen or if finalization lacks its inputs.
    bool freeze(rm64_papa_184_outcome outcome, std::int32_t chart_note_count);
    const std::optional<PapaFrozenResult>& frozen() const { return frozen_; }

private:
    PapaFinalResult finalize(std::int32_t chart_note_count) const;

    PapaResultSetup setup_;
    PapaLiveScore live_;
    std::int32_t life_;
    float star_points_;
    float star_gain_per_hit_ = 1.0f;
    std::uint32_t entry_count_ = 0;
    std::int32_t chart_hits_ = 0;
    std::optional<PapaFrozenResult> frozen_;
};

} // namespace rm64::papa

#endif
