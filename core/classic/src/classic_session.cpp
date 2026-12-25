#include "rm64/classic_session.hpp"

#include <algorithm>
#include <cassert>
#include <stdexcept>

namespace rm64::classic {

Session::Session(ChartData chart, ChartTime hold_offset_us, RoundRules rules, TerminalSkill finish_skill,
                 ChartTime practice_start_us)
    : play_(std::move(chart), hold_offset_us, rules, practice_start_us),
      final_note_end_(classic_final_note_end(play_.chart())), finish_skill_(finish_skill),
      chart_us_(practice_start_us), last_input_us_(practice_start_us) {
    if ((play_.quota() == 0 && practice_start_us == 0) ||
        !PlaySession::valid_stamp(std::max(play_.chart().duration_us(), final_note_end_))) {
        throw std::invalid_argument("Classic chart is outside the playable Stage domain");
    }
}

SessionStatus Session::configure_items(LocalItemUses items) noexcept {
    if (phase_ != SessionPhase::prepared) return SessionStatus::invalid_state;
    play_.configure_items(items);
    return SessionStatus::ok;
}

SessionStatus Session::start() noexcept {
    return start(chart_us_);
}

SessionStatus Session::start(ChartTime opening_us) noexcept {
    if (phase_ != SessionPhase::prepared) return SessionStatus::invalid_state;
    if (!PlaySession::valid_stamp(opening_us) || !PlaySession::valid_stamp(opening_us - judge_offset_us_)) {
        return SessionStatus::invalid_argument;
    }
    chart_us_ = last_input_us_ = opening_us;
    phase_ = SessionPhase::playing;
    return SessionStatus::ok;
}

SessionStatus Session::submit_input(const ContactEdge& edge) {
    if (phase_ != SessionPhase::playing) return SessionStatus::invalid_state;
    if (edge.stamp_us < std::max(chart_us_, last_input_us_)) return SessionStatus::clock_order;
    if (!play_.submit_input(edge)) return SessionStatus::invalid_argument;
    last_input_us_ = edge.stamp_us;
    collect_events();
    return SessionStatus::ok;
}

SessionStatus Session::advance(ChartTime chart_us) {
    if (phase_ != SessionPhase::playing) return SessionStatus::invalid_state;
    if (!PlaySession::valid_stamp(chart_us)) return SessionStatus::invalid_argument;
    if (chart_us < std::max(chart_us_, last_input_us_)) return SessionStatus::clock_order;
    chart_us_ = chart_us;
    const bool advanced = play_.advance(chart_us);
    assert(advanced);
    (void)advanced;
    collect_events();
    consider_finish();
    return SessionStatus::ok;
}

SessionStatus Session::pause(bool preserve_holds) noexcept {
    if (phase_ != SessionPhase::playing) return SessionStatus::invalid_state;
    if (preserve_holds) play_.suspend_holds();
    else play_.clear_contacts();
    phase_ = SessionPhase::paused;
    return SessionStatus::ok;
}

SessionStatus Session::resume(const std::vector<ContactEdge>& contacts) {
    if (phase_ != SessionPhase::paused) return SessionStatus::invalid_state;
    play_.resume_holds(contacts, chart_us_);
    collect_events();
    phase_ = SessionPhase::playing;
    return SessionStatus::ok;
}

SessionStatus Session::request_super_time() noexcept {
    if (phase_ != SessionPhase::playing) return SessionStatus::invalid_state;
    return play_.request_super_time() ? SessionStatus::ok : SessionStatus::not_ready;
}

SessionStatus Session::acknowledge_full_combo() noexcept {
    if (phase_ != SessionPhase::playing || ending_ != EndingPhase::pending) return SessionStatus::invalid_state;
    ending_ = EndingPhase::acknowledged;
    consider_finish();
    return SessionStatus::ok;
}

SessionStatus Session::quit() noexcept {
    if (result()) return SessionStatus::invalid_state;
    finish(Outcome::quit);
    return SessionStatus::ok;
}

SessionStatus Session::fail(std::uint32_t reason) noexcept {
    if (result()) return SessionStatus::invalid_state;
    if (reason == 0) return SessionStatus::invalid_argument;
    finish(Outcome::failed, reason);
    return SessionStatus::ok;
}

void Session::collect_events() {
    const auto batch = play_.take_events();
    events_.insert(events_.end(), batch.begin(), batch.end());
}

void Session::consider_finish() noexcept {
    const auto judge_us = chart_us_ - judge_offset_us_;
    const bool missed = play_.score().grades[5] != 0;
    if (!missed && ending_ == EndingPhase::none && judge_us >= final_note_end_) {
        ending_ = EndingPhase::pending;
    }
    if (judge_us >= play_.chart().duration_us() && (missed || ending_ == EndingPhase::acknowledged)) {
        finish(Outcome::complete);
    }
}

void Session::finish(Outcome outcome, std::uint32_t reason) noexcept {
    play_.clear_contacts();
    const auto last_observed = std::max(chart_us_, last_input_us_);
    const bool froze = result_.freeze(outcome, reason, last_observed, play_.score(), play_.quota(), events_.size(),
                                      play_.role_state(), finish_skill_);
    assert(froze);
    (void)froze;
    switch (outcome) {
    case Outcome::complete: phase_ = SessionPhase::completed; break;
    case Outcome::failed: phase_ = SessionPhase::failed; break;
    case Outcome::quit: phase_ = SessionPhase::quit; break;
    }
}

} // namespace rm64::classic
