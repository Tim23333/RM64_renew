#ifndef RM64_CLASSIC_SESSION_HPP
#define RM64_CLASSIC_SESSION_HPP

#include "rm64/classic/play_session.h"
#include "rm64/classic/result.h"

namespace rm64::classic {

enum class SessionPhase { prepared = 1, playing, paused, completed, failed, quit };
enum class EndingPhase { none, pending, acknowledged };
enum class SessionStatus { ok, invalid_argument, invalid_state, clock_order, not_ready };

class Session final {
public:
    Session(ChartData chart, ChartTime hold_offset_us, RoundRules rules, TerminalSkill finish_skill = nullptr,
            ChartTime practice_start_us = 0);
    Session(const Session&) = delete;
    Session& operator=(const Session&) = delete;
    Session(Session&&) = delete;
    Session& operator=(Session&&) = delete;

    [[nodiscard]] SessionStatus configure_items(LocalItemUses items) noexcept;
    [[nodiscard]] SessionStatus start() noexcept;
    [[nodiscard]] SessionStatus start(ChartTime opening_us) noexcept;
    [[nodiscard]] SessionStatus submit_input(const ContactEdge& edge);
    [[nodiscard]] SessionStatus advance(ChartTime chart_us);
    [[nodiscard]] SessionStatus pause(bool preserve_holds = false) noexcept;
    [[nodiscard]] SessionStatus resume(const std::vector<ContactEdge>& contacts = {});
    [[nodiscard]] SessionStatus request_super_time() noexcept;
    [[nodiscard]] SessionStatus acknowledge_full_combo() noexcept;
    [[nodiscard]] SessionStatus quit() noexcept;
    [[nodiscard]] SessionStatus fail(std::uint32_t reason) noexcept;
    void clear_contacts() noexcept { play_.clear_contacts(); }
    void set_judge_offset(ChartTime offset_us) noexcept {
        judge_offset_us_ = offset_us;
        play_.set_judge_offset(offset_us);
    }

    [[nodiscard]] SessionPhase phase() const noexcept { return phase_; }
    [[nodiscard]] EndingPhase ending() const noexcept { return ending_; }
    [[nodiscard]] ChartTime chart_us() const noexcept { return chart_us_; }
    [[nodiscard]] ChartTime final_note_end() const noexcept { return final_note_end_; }
    [[nodiscard]] const PlaySession& play() const noexcept { return play_; }
    [[nodiscard]] const std::vector<JudgementEvent>& events() const noexcept { return events_; }
    [[nodiscard]] const std::optional<FrozenResult>& result() const noexcept { return result_.read(); }

private:
    void collect_events();
    void consider_finish() noexcept;
    void finish(Outcome outcome, std::uint32_t reason = 0) noexcept;

    PlaySession play_;
    ChartTime final_note_end_;
    TerminalSkill finish_skill_;
    SessionPhase phase_ = SessionPhase::prepared;
    EndingPhase ending_ = EndingPhase::none;
    ChartTime chart_us_ = 0;
    ChartTime last_input_us_ = 0;
    ChartTime judge_offset_us_ = 0;
    std::vector<JudgementEvent> events_;
    ResultLatch result_;
};

} // namespace rm64::classic

#endif
