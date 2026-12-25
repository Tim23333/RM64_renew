#ifndef RM64_PAPA_SESSION_H
#define RM64_PAPA_SESSION_H

#include "rm64/papa_note_round.h"
#include "rm64/papa_result_ledger.h"

#include <array>

namespace rm64::papa {

// Effective equipment and role properties for ordinary PaPa play.
struct PapaSessionRole {
    std::uint32_t id;
    std::int32_t timing_property_1;
    std::int32_t miss_protection_8;
    std::int32_t great_upgrade_9;
    std::int32_t long_fill_10;
    std::int32_t tail_fill_13;
    std::int32_t revive_cooldown_seconds_16;
    std::int32_t grade_protection_17;
    std::int32_t dream_protection_19;
    std::int32_t dream_long_fill_20;
};

struct PapaSessionSetup {
    PapaSessionRole role;
    PapaResultSetup result;
    std::int32_t selected_song_seconds; // Selected row +0x68, not MDE length.
    std::int32_t saved_offset_ms;
    // Present only for the original tutorial branch (Game+0x7B).
    std::optional<float> demonstration_length_seconds = std::nullopt;
    bool automatic_replay = false;
};

struct PapaStageGates {
    bool modal_visible = false;
    bool no_miss_notice_animating = false;
    bool items_visible = false;
    bool role_mask_visible = false;
    bool countdown_overlay_visible = false;
};

enum class PapaMusicAction { Play, Pause, Resume, Stop, PlayAllCombo, PlayTitleBgm };
enum class PapaSessionPhase { Entering, Gated, Playing, Paused, Finished };
enum class PapaOffsetEdit { Applied, NotPaused, OutOfRange, NotSaved };
enum class PapaNoMissNotice { Show, Hide };
enum class PapaReviveProtection { Start, End };

struct PapaReviveSetup {
    std::array<std::int32_t, 5> prices;
    std::int32_t protection_ms;
};

struct PapaReviveOffer {
    std::uint32_t attempt;
    std::int32_t price;
};

struct PapaRoleRevival {
    std::int32_t stage_clock_ms, restored_life;
};

struct PapaRoleReviveState {
    std::int64_t elapsed_ms, last_revive_ms;
    std::int32_t cooldown_display_seconds;
    bool enabled;
};

struct PapaJudgementItems {
    std::int32_t miss_to_great = 0;
    std::int32_t great_to_perfect = 0;
};

inline constexpr std::size_t papa_feedback_slot_count = 4;

struct PapaJudgementFeedback {
    std::int32_t note_id, raw_grade, adjusted_grade;
    std::optional<std::uint32_t> contact_id;
    std::uint32_t combo_before;
    std::int32_t x, y; // Integer logical projection of the original actor anchor.
    PapaHitFx hit_fx;
};

struct PapaHudState {
    std::int32_t stage_clock_ms, score, life;
    std::uint32_t stars;
    std::int32_t star_points;
    std::optional<float> progress;
};

struct PapaStageFrame {
    // Native countdown picture index. 2, 1 and 0 display 3, 2 and 1.
    std::optional<std::uint8_t> countdown_picture;
    bool withdraw_countdown = false;
    bool begin_role_intro_exit = false;
    std::optional<PapaMusicAction> music;
    std::optional<PapaMusicAction> music_after_stop;
    std::optional<PapaNoMissNotice> no_miss_notice;
    std::optional<PapaReviveOffer> revive_offer;
    std::optional<PapaRoleRevival> role_revival;
    std::optional<PapaReviveProtection> revive_protection;
    bool gameplay_updated = false;
    std::vector<PapaDemonstrationEvent> demonstration_events;
    std::optional<std::uint8_t> demonstration_exit_stage;
    std::array<PapaJudgementFeedback, papa_feedback_slot_count> feedback{};
    std::size_t feedback_count = 0;

    explicit operator bool() const { return gameplay_updated; }
};

struct PapaRoleFeedback {
    std::uint32_t perfect_added = 0;
    std::uint32_t miss_reduced = 0;
};

struct PapaRoleCharges {
    std::int32_t property_8, property_13, property_17, property_9, property_10;
};

struct PapaJudgementCue {
    std::uint32_t id;
    std::optional<std::int32_t> item_remaining;
};

struct PapaJudgementCues {
    // Two base role actions followed by the personal role wrapper can each
    // emit a pair. With item use, at least one of these actions is skipped.
    std::array<PapaJudgementCue, 6> entries{};
    std::size_t count = 0;

    void add(std::uint32_t id, std::optional<std::int32_t> remaining = std::nullopt) {
        entries[count++] = {id, remaining};
    }
};

struct PapaScoredJudgement {
    NoteJudgement note;
    std::int32_t adjusted_grade;
    std::int32_t live_score;
    std::int32_t life;
    bool runtime_miss_immunity;
    PapaRoleFeedback role_feedback;
    PapaJudgementCues cues;
};

struct PapaOrderedNoteCue {
    std::size_t after_judgements;
    std::variant<PapaNoteSound, PapaRoleNotice> request;
};

// Offline PaPa, including the original tutorial demonstration branch.
class PapaSession {
public:
    PapaSession(std::vector<MdeNote> notes, PapaSessionSetup setup);

    // Returned once at ordinary Stage Enter. The host dispatches both actions
    // in order for the same media instance.
    std::optional<std::array<PapaMusicAction, 2>> enter();
    // Forced pause follows the original application-inactive route.
    std::optional<PapaMusicAction> pause(bool forced = false);
    bool continue_after_pause();
    bool continue_on_foreground();
    bool role_intro_arrived();
    PapaOffsetEdit adjust_paused_offset(std::int32_t delta_ms, std::int32_t (*save)(void*, std::int32_t), void* context);
    bool configure_stars(PapaStarSetup setup);
    bool configure_slide_uv_clock(std::optional<std::int32_t> previous);
    bool configure_role_timing_lifetime(PapaRoleTimingLifetime lifetime);
    bool configure_role_score_property(std::int32_t property_18);
    bool configure_revival(PapaReviveSetup setup);
    bool configure_judgement_items(PapaJudgementItems items);
    std::optional<bool> replace_item_effects(const std::uint16_t* effects, std::size_t count);
    const PapaJudgementItems& judgement_items() const { return judgement_items_; }
    bool runtime_miss_immunity() const { return runtime_miss_immunity_; }
    bool item_luck_visible() const { return item_luck_visible_; }
    const std::array<std::uint16_t, 10>& hit_timing_buckets() const { return hit_timing_buckets_; }
    bool resolve_revival(bool accepted);
    bool set_runtime_miss_immunity(bool enabled);
    bool input(ContactAction action, std::uint32_t id, PapaTouchPoint point,
               std::vector<PapaScoredJudgement>& out,
               std::vector<PapaOrderedNoteCue>* cues = nullptr);
    PapaStageFrame frame(std::int32_t delta_ms, const MdeCameraPose& camera, PapaStageGates gates,
                         std::vector<PapaScoredJudgement>& out,
                         std::vector<PapaOrderedNoteCue>* cues = nullptr);
    bool quit();

    std::int32_t stage_clock_ms() const { return clock_ms_; }
    std::int32_t saved_offset_ms() const { return saved_offset_ms_; }
    const PapaResultLedger& result() const { return result_; }
    PapaRoleFeedback role_feedback() const { return role_feedback_; }
    PapaRoleCharges role_charges() const;
    const std::optional<PapaHudState>& hud() const { return hud_; }
    std::optional<std::int32_t> role_score_tip() const;
    const PapaNoteRound& notes() const { return notes_; }
    void refresh_note_link_projections(const MdeCameraPose& camera) {
        notes_.refresh_link_projections(camera, clock_ms_);
    }
    PapaSessionPhase phase() const;
    bool automatic_replay() const { return notes_.automatic_replay(); }
    std::int32_t revival_protection_ms() const { return revival_protection_ms_; }
    PapaRoleReviveState role_revive_state() const;

private:
    static void score_judgement(void* context, const NoteJudgement& event, HoldCharges& charges);
    static void record_note_sound(void* context, const PapaNoteSound& request);
    static void record_role_notice(void* context, const PapaRoleNotice& request);
    void submit(const NoteJudgement& event, HoldCharges& charges,
                std::vector<PapaScoredJudgement>& out);
    void refresh_hud(bool has_progress);
    PapaTimingProperty timing_property() const;
    bool revive();
    bool role_revival_enabled() const;
    void tick_revival_protection(std::int32_t delta_ms, PapaStageFrame& frame);
    bool ended() const { return result_.frozen() || demonstration_finished_; }

    struct ScoringCall {
        PapaSession& session;
        std::vector<PapaScoredJudgement>& out;
        std::vector<PapaOrderedNoteCue>* cues;
    };

    struct FeedbackSlot {
        std::optional<NoteJudgement> note;
        std::int32_t adjusted_grade = 0;
        std::uint32_t combo_before = 0;
        bool consumed = false;
    };
    std::array<FeedbackSlot, papa_feedback_slot_count> feedback_slots_{};
    std::optional<PapaHudState> hud_;

    enum class Playback { Entering, Gated, Playing, Paused };

    PapaSessionRole role_;
    PapaRoleTimingLifetime role_timing_lifetime_;
    PapaRoleFeedback role_feedback_;
    std::int32_t role_score_property_18_ = 0;
    PapaResultLedger result_;
    std::int32_t chart_note_count_;
    std::int64_t no_miss_cue_limit_ms_;
    PapaNoteRound notes_;
    std::int32_t clock_ms_;
    std::int32_t saved_offset_ms_;
    std::int64_t finish_limit_ms_;
    std::int64_t role_elapsed_ms_ = 0;
    std::optional<std::int32_t> role_intro_remaining_ms_;
    std::optional<std::int64_t> last_revived_ms_;
    PapaReviveSetup revival_{};
    std::uint32_t revival_attempt_ = 0;
    std::int32_t revival_protection_ms_ = 0;
    bool revival_pending_ = false;
    bool runtime_miss_immunity_ = false;
    bool item_luck_visible_ = false;
    PapaJudgementItems judgement_items_;
    std::array<std::uint16_t, 10> hit_timing_buckets_{};
    std::int32_t previous_dream_fill_;
    bool demonstration_;
    bool demonstration_finished_ = false;
    bool no_miss_notice_started_ = false;
    Playback playback_ = Playback::Entering;
    std::int32_t music_resume_frames_ = 3;
    float countdown_remaining_ms_ = 0.0f;
};

} // namespace rm64::papa

#endif
