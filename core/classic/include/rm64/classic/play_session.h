#ifndef RM64_CLASSIC_PLAY_SESSION_H
#define RM64_CLASSIC_PLAY_SESSION_H

#include "rm64/classic/judgement.h"
#include "rm64/classic/scoring.h"
#include "rm64/classic/super_time.h"

#include <array>
#include <deque>

namespace rm64::classic {

using ContactId = std::uint32_t;
enum class ContactAction { down, move, up, cancel_all };
enum class NoteState { held = 0, finished = 1, waiting = 2, slid = 3 };
enum class JudgementPhase { tap, hold_segment, slide, timeout, early_release, hold_shift, chain_break, hold_repair };

struct ContactEdge {
    ContactId id;
    ContactAction action;
    int lane; // zero-based, -1 outside the board
    // DOWN uses the stored input timestamp. MOVE uses the current Stage timestamp.
    ChartTime stamp_us;
};

struct RawJudgement {
    NoteId note;
    JudgementPhase phase;
    TimingGrade primary;
    int secondary;
    int lane;
    std::uint16_t carrier_flag;
    ChartTime stage_us;
    std::optional<ContactId> contact;
    std::optional<ChartTime> reported_stamp_us;
    std::optional<NoteId> reported_ordinal;
    std::uint32_t segment;
};

struct JudgementEvent {
    RawJudgement raw;
    AdjustedJudgement adjusted;
};

struct RoundRules {
    RoleId role = RoleId::none;
    SuperTimeMode super_time = SuperTimeMode::disabled;
    LocalItemUses items{};
};

struct ActiveContact {
    std::optional<NoteId> matched;
    std::optional<NoteId> working;
    std::uint32_t segment;
    int lane;
};

struct HoldEffect {
    NoteId note;
    ChartTime started_us;
};

// Neutral Classic judge. A frame advances each held contact by at most one subdivision.
class PlaySession final {
public:
    // A positive practice start excludes whole chains rooted strictly before it.
    // This selects playable notes; the caller still owns the Stage clock.
    explicit PlaySession(ChartData chart, ChartTime hold_offset_us = 0, RoundRules rules = {},
                         ChartTime practice_start_us = 0);
    [[nodiscard]] bool submit_input(const ContactEdge& edge);
    [[nodiscard]] bool advance(ChartTime stage_us);
    [[nodiscard]] static bool valid_stamp(ChartTime value) noexcept;
    void clear_contacts() noexcept;
    void suspend_holds() noexcept;
    void resume_holds(const std::vector<ContactEdge>& contacts, ChartTime chart_us);
    // Timeline owns the prepared/paused gate. Media ordering and committed state stay intact.
    void set_judge_offset(ChartTime offset_us) noexcept { judge_offset_us_ = offset_us; }
    [[nodiscard]] const ChartData& chart() const noexcept { return chart_; }
    [[nodiscard]] NoteState note_state(NoteId note) const { return states_.at(note); }
    [[nodiscard]] bool hold_judgement_complete(NoteId note) const { return completed_holds_.at(note); }
    [[nodiscard]] bool tap_hit_hidden(NoteId note) const { return tap_hits_.at(note); }
    [[nodiscard]] bool fold_prefix_hidden(NoteId note) const { return hidden_fold_prefix_.at(note); }
    [[nodiscard]] bool note_gray(NoteId note) const { return gray_notes_.at(note); }
    [[nodiscard]] std::uint32_t fold_key_lane_mask() const noexcept;
    [[nodiscard]] std::uint32_t highlight_lane_mask() const noexcept;
    [[nodiscard]] std::array<std::optional<HoldEffect>, 6> hold_effects() const noexcept;
    [[nodiscard]] std::optional<ActiveContact> contact(ContactId id) const;
    [[nodiscard]] std::vector<JudgementEvent> take_events();
    [[nodiscard]] const ScoreState& score() const noexcept { return scoring_.state(); }
    [[nodiscard]] std::optional<ChartTime> life_refill_at() const noexcept { return life_refill_at_; }
    [[nodiscard]] const RoleState& role_state() const noexcept { return role_.state(); }
    [[nodiscard]] RoleProfile role_profile() const noexcept { return role_.profile(); }
    [[nodiscard]] const SuperTimeState& super_time() const noexcept { return super_time_.state(); }
    [[nodiscard]] bool super_time_ready() const noexcept { return super_time_.ready(); }
    [[nodiscard]] bool request_super_time() noexcept { return super_time_.request_manual(); }
    [[nodiscard]] std::uint32_t quota() const noexcept { return chart_scoring_.quota; }

private:
    friend class Session;
    void configure_items(LocalItemUses items) noexcept { items_ = items; }

    struct Touch {
        ContactId id;
        int lane;
        ChartTime stamp_us;
        bool match_pending;
        std::optional<NoteId> matched;
        std::optional<NoteId> working;
        std::deque<NoteId> queued_holds;
        std::uint32_t segment = 0;
        ChartTime working_started_us = 0;
    };

    struct Repair {
        NoteId note;
        std::uint32_t segment;
        std::uint32_t remaining;
        ChartTime last_ms;
    };

    void match(Touch& touch, ChartTime stage);
    [[nodiscard]] bool submit_judge_input(const ContactEdge& edge);
    void update_hold(Touch& touch, ChartTime stage);
    bool judge_hold_unit(const ChartNote& item, std::uint32_t segment, ChartTime stage, const Touch* touch);
    bool defer_tail(Touch& touch, ChartTime stamp);
    void move(Touch& touch, const ContactEdge& edge);
    void move_chain(Touch& touch, const ContactEdge& edge);
    void release(Touch& touch, ChartTime stamp);
    void end_hold(Touch& touch, bool interrupted = false);
    void gray_hold_chain(NoteId root) noexcept;
    void expire(ChartTime stage);
    void expire_note(const ChartNote& item, ChartTime stage);
    [[nodiscard]] std::uint32_t hold_units(NoteId id) const noexcept;
    [[nodiscard]] bool repair_hold(NoteId id, std::uint32_t segment, ChartTime stage, const Touch* touch,
                                   std::optional<NoteId> continuation = {});
    [[nodiscard]] bool repair_missed_turn(const ChartNote& turn, ChartTime stage, const Touch& touch);
    void update_repairs(ChartTime stage);
    [[nodiscard]] TimingGrade primary_grade(ChartTime center, ChartTime observed) const noexcept;
    void report(NoteId id, JudgementPhase phase, TimingGrade grade, int lane, std::uint16_t flag,
                ChartTime stage, const Touch* touch, bool report_source = false,
                std::optional<int> secondary = {}, std::optional<std::uint32_t> segment = {});
    [[nodiscard]] const ChartNote& note(NoteId id) const { return chart_.notes()[id]; }

    ChartData chart_;
    ChartTime hold_offset_us_;
    ChartTime judge_offset_us_ = 0;
    RoleRules role_;
    ChartScoring chart_scoring_;
    SuperTime super_time_;
    Scoring scoring_;
    LocalItemUses items_;
    std::optional<ChartTime> life_refill_at_;
    int primary_bonus_ms_;
    std::vector<NoteState> states_;
    std::vector<bool> completed_holds_;
    std::vector<bool> tap_hits_;
    std::vector<bool> hidden_fold_prefix_;
    std::vector<bool> gray_notes_;
    std::vector<NoteId> gray_on_next_frame_;
    std::array<std::vector<NoteId>, 6> candidates_;
    std::array<std::size_t, 6> candidate_cursors_{};
    std::vector<Touch> touches_;
    std::vector<NoteId> pending_tails_;
    std::vector<Repair> repairs_;
    std::vector<JudgementEvent> events_;
    std::optional<ChartTime> stage_us_;
    std::optional<ChartTime> last_edge_us_;
    std::size_t expiry_cursor_ = 0;
};

} // namespace rm64::classic

#endif
