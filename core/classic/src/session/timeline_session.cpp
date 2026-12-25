#include "rm64/classic/timeline_session.h"

#include <algorithm>
#include <array>
#include <cassert>
#include <cmath>
#include <limits>

namespace rm64::classic {

int preset_travel_us(int preset) noexcept {
    constexpr std::array<int, 4> durations{2200000, 1450000, 900000, 700000};
    if (preset < 1 || preset > static_cast<int>(durations.size())) return 0;
    return durations[preset - 1];
}

int custom_travel_us(float speed) noexcept {
    if (!(speed >= 0.5f && speed <= 10.0f)) return 0;
    // The original settings round to single-precision milliseconds first.
    const auto ms = static_cast<float>(2500.0 / speed);
    return static_cast<int>(std::lround(static_cast<double>(ms) * 1000.0));
}

namespace {

// K02's 1x reference cadence. The host may call advance at any cadence.
constexpr ChartTime rule_interval_us = 8333;
constexpr ChartTime max_preroll_us = 30'000'000;

ChartTime next_rule_grid(ChartTime last_us) noexcept {
    if (last_us < 0) return (last_us + 1) / rule_interval_us * rule_interval_us;
    return (last_us / rule_interval_us + 1) * rule_interval_us;
}
constexpr ChartTime no_boundary = std::numeric_limits<ChartTime>::max();
constexpr ChartTime maximum_position_x2 = static_cast<ChartTime>(std::numeric_limits<std::int32_t>::max()) * 2000;

bool supported(PlaybackRate rate) noexcept {
    return rate == PlaybackRate::half || rate == PlaybackRate::normal || rate == PlaybackRate::double_speed;
}

} // namespace

TimelineSession::TimelineSession(ChartData chart, ChartTime hold_offset_us, RoundRules rules, bool practice)
    : stage_(std::make_unique<Session>(std::move(chart), hold_offset_us, rules)),
      hold_offset_us_(hold_offset_us), rules_(rules), practice_(practice) {}

SessionStatus TimelineSession::configure_items(LocalItemUses items) noexcept {
    const auto status = stage_->configure_items(items);
    if (status == SessionStatus::ok) rules_.items = items;
    return status;
}

SessionStatus TimelineSession::start(std::int64_t host_us) noexcept {
    return start_with_preroll(host_us, 0);
}

SessionStatus TimelineSession::start_with_preroll(std::int64_t host_us, ChartTime delay_us) noexcept {
    if (host_us < 0 || delay_us < 0 || delay_us > max_preroll_us) return SessionStatus::invalid_argument;
    if (stage_->phase() != SessionPhase::prepared || (practice_ && delay_us != 0)) return SessionStatus::invalid_state;
    if (host_us < host_us_) return SessionStatus::clock_order;
    const auto status = stage_->start(-delay_us);
    if (status == SessionStatus::ok) {
        last_rule_us_ = -delay_us - 1;
        commit(host_us, -delay_us * 2);
    }
    return status;
}

SessionStatus TimelineSession::project(std::int64_t host_us, ChartTime& position_x2) const noexcept {
    if (host_us < host_us_) return SessionStatus::clock_order;
    const auto elapsed = host_us - host_us_;
    const auto speed = static_cast<ChartTime>(rate());
    if (reversing()) {
        position_x2 = elapsed > position_x2_ / speed ? 0 : position_x2_ - elapsed * speed;
    } else if (stage_->phase() == SessionPhase::playing) {
        if (elapsed > (maximum_position_x2 - position_x2_) / speed) return SessionStatus::invalid_argument;
        position_x2 = position_x2_ + elapsed * speed;
    } else {
        position_x2 = position_x2_;
    }
    if (!PlaySession::valid_stamp(position_x2 / 2 - judge_offset_us_)) return SessionStatus::invalid_argument;
    return SessionStatus::ok;
}

void TimelineSession::commit(std::int64_t host_us, ChartTime position_x2) noexcept {
    host_us_ = host_us;
    position_x2_ = position_x2;
    if (!reversing()) played_through_us_ = chart_us();
}

SessionStatus TimelineSession::apply(const RuleCommand& command) {
    switch (command.action) {
    case RuleAction::update: {
        const auto status = stage_->advance(command.stamp_us);
        last_rule_us_ = command.stamp_us;
        if (pending_input_us_ == command.stamp_us) pending_input_us_.reset();
        return status;
    }
    case RuleAction::input: {
        const auto status = stage_->submit_input(
            {command.contact, command.contact_action, command.lane, command.stamp_us});
        if (command.stamp_us > last_rule_us_) pending_input_us_ = command.stamp_us;
        return status;
    }
    case RuleAction::clear_contacts:
        stage_->clear_contacts();
        return SessionStatus::ok;
    case RuleAction::super_time:
        return stage_->request_super_time();
    case RuleAction::acknowledge_full_combo:
        return stage_->acknowledge_full_combo();
    }
    return SessionStatus::invalid_argument;
}

SessionStatus TimelineSession::record(const RuleCommand& command) {
    const auto status = apply(command);
    if (practice_ && status == SessionStatus::ok) history_.push_back(command);
    return status;
}

void TimelineSession::drain(ChartTime target_us, bool inclusive) {
    const auto duration = stage_->play().chart().duration_us() + judge_offset_us_;
    const auto final_note_end = stage_->final_note_end() + judge_offset_us_;
    while (!stage_->result()) {
        const auto grid = next_rule_grid(last_rule_us_);
        const auto next = std::min({grid, duration > last_rule_us_ ? duration : no_boundary,
            final_note_end > last_rule_us_ ? final_note_end : no_boundary, pending_input_us_.value_or(no_boundary)});
        if (next > target_us || (next == target_us && !inclusive)) break;
        const auto status = record({next, RuleAction::update});
        assert(status == SessionStatus::ok);
        (void)status;
    }
}

SessionStatus TimelineSession::submit_inputs(const std::vector<ContactEdge>& edges) {
    if (stage_->phase() != SessionPhase::playing) return SessionStatus::invalid_state;
    auto previous = host_us_;
    for (const auto& edge : edges) {
        if (edge.lane < -1 || edge.lane >= stage_->play().chart().selection().keys ||
            edge.action < ContactAction::down || edge.action > ContactAction::cancel_all) {
            return SessionStatus::invalid_argument;
        }
        if (edge.stamp_us < previous) return SessionStatus::clock_order;
        ChartTime projected;
        const auto status = project(edge.stamp_us, projected);
        if (status != SessionStatus::ok) return status;
        previous = edge.stamp_us;
    }
    for (const auto& edge : edges) {
        ChartTime projected;
        const auto projected_status = project(edge.stamp_us, projected);
        assert(projected_status == SessionStatus::ok);
        (void)projected_status;
        drain(projected / 2, false);
        commit(edge.stamp_us, projected);
        if (stage_->result()) return SessionStatus::invalid_state;
        const auto status = record({chart_us(), RuleAction::input, edge.action, edge.id, edge.lane});
        assert(status == SessionStatus::ok);
        (void)status;
    }
    return SessionStatus::ok;
}

SessionStatus TimelineSession::advance(std::int64_t host_us) {
    if (!reversing() && stage_->phase() != SessionPhase::playing) return SessionStatus::invalid_state;
    ChartTime projected;
    const auto status = project(host_us, projected);
    if (status != SessionStatus::ok) return status;
    if (!reversing()) drain(projected / 2, true);
    commit(host_us, projected);
    return SessionStatus::ok;
}

SessionStatus TimelineSession::settle_and_pause(std::int64_t host_us, bool preserve_holds) {
    if (reversing()) return SessionStatus::invalid_state;
    if (stage_->phase() == SessionPhase::paused) {
        if (host_us < host_us_) return SessionStatus::clock_order;
        commit(host_us, position_x2_);
        return SessionStatus::ok;
    }
    const auto status = advance(host_us);
    if (status != SessionStatus::ok) return status;
    if (!stage_->result() && last_rule_us_ < chart_us()) {
        (void)record({chart_us(), RuleAction::update});
    }
    const auto paused = stage_->pause(preserve_holds && !practice_);
    if (practice_ && paused == SessionStatus::ok) history_.push_back({chart_us(), RuleAction::clear_contacts});
    return paused;
}

SessionStatus TimelineSession::pause(std::int64_t host_us, bool preserve_holds) {
    if (stage_->phase() != SessionPhase::playing) return SessionStatus::invalid_state;
    return settle_and_pause(host_us, preserve_holds);
}

SessionStatus TimelineSession::resume(std::int64_t host_us, const std::vector<ContactEdge>& contacts) {
    if (reversing() || stage_->phase() != SessionPhase::paused) return SessionStatus::invalid_state;
    if (host_us < host_us_) return SessionStatus::clock_order;
    commit(host_us, position_x2_);
    return stage_->resume(contacts);
}

SessionStatus TimelineSession::set_judge_offset(std::int64_t host_us, std::int32_t offset_ms) noexcept {
    if (offset_ms < -200 || offset_ms > 200) return SessionStatus::invalid_argument;
    if (reversing() || (practice_ && offset_ms != 0) ||
        (stage_->phase() != SessionPhase::prepared && stage_->phase() != SessionPhase::paused)) {
        return SessionStatus::invalid_state;
    }
    if (host_us < host_us_) return SessionStatus::clock_order;
    // Do not advance, seek, rebuild, drain or change generation here.
    // Existing note/repair cursors, score, role budgets and ST duration are retained.
    const auto offset_us = static_cast<ChartTime>(offset_ms) * 1000;
    if (!PlaySession::valid_stamp(chart_us() - offset_us)) return SessionStatus::invalid_argument;
    judge_offset_us_ = offset_us;
    stage_->set_judge_offset(judge_offset_us_);
    commit(host_us, position_x2_);
    return SessionStatus::ok;
}

SessionStatus TimelineSession::set_rate(std::int64_t host_us, PlaybackRate rate) {
    if (!supported(rate)) return SessionStatus::invalid_argument;
    if (!practice_ || reversing()) return SessionStatus::invalid_state;
    if (stage_->phase() == SessionPhase::paused) {
        if (host_us < host_us_) return SessionStatus::clock_order;
        commit(host_us, position_x2_);
    } else {
        const auto status = advance(host_us);
        if (status != SessionStatus::ok) return status;
        if (stage_->result()) return SessionStatus::invalid_state;
    }
    forward_rate_ = rate;
    return SessionStatus::ok;
}

SessionStatus TimelineSession::seek(std::int64_t host_us, ChartTime target_us) {
    if (!practice_ || reversing()) return SessionStatus::invalid_state;
    if (target_us < 0 || target_us > std::max(stage_->final_note_end(), stage_->play().chart().duration_us())) {
        return SessionStatus::invalid_argument;
    }
    const auto status = settle_and_pause(host_us);
    if (status != SessionStatus::ok) return status;
    rebuild(target_us);
    return SessionStatus::ok;
}

SessionStatus TimelineSession::begin_reverse(std::int64_t host_us, PlaybackRate rate) {
    if (!supported(rate)) return SessionStatus::invalid_argument;
    if (!practice_) return SessionStatus::invalid_state;
    const auto status = settle_and_pause(host_us);
    if (status == SessionStatus::ok) reverse_rate_ = rate;
    return status;
}

SessionStatus TimelineSession::end_reverse(std::int64_t host_us) {
    if (!reversing()) return SessionStatus::invalid_state;
    const auto status = advance(host_us);
    if (status != SessionStatus::ok) return status;
    const auto exact_position = position_x2_;
    rebuild(chart_us());
    position_x2_ = exact_position;
    reverse_rate_.reset();
    return SessionStatus::ok;
}

void TimelineSession::rebuild(ChartTime target_us) {
    const bool in_prefix = target_us >= segment_start_us_ && target_us <= played_through_us_;
    if (in_prefix) {
        const auto end = std::upper_bound(history_.begin(), history_.end(), target_us,
            [](ChartTime target, const RuleCommand& command) { return target < command.stamp_us; });
        history_.erase(end, history_.end());
    } else {
        segment_start_us_ = target_us;
        history_.clear();
    }
    stage_ = std::make_unique<Session>(stage_->play().chart(), hold_offset_us_, rules_, nullptr, segment_start_us_);
    const auto started = stage_->start();
    assert(started == SessionStatus::ok);
    (void)started;
    last_rule_us_ = segment_start_us_ - 1;
    pending_input_us_ = segment_start_us_;
    for (const auto& command : history_) {
        const auto status = apply(command);
        assert(status == SessionStatus::ok);
        (void)status;
    }
    const auto paused = stage_->pause();
    assert(paused == SessionStatus::ok);
    (void)paused;
    history_.push_back({target_us, RuleAction::clear_contacts});
    position_x2_ = target_us * 2;
    played_through_us_ = target_us;
    event_floor_ = stage_->events().size();
    ++generation_;
}

SessionStatus TimelineSession::request_super_time() {
    if (stage_->phase() != SessionPhase::playing) return SessionStatus::invalid_state;
    if (rules_.super_time != SuperTimeMode::manual || !stage_->play().super_time_ready()) {
        return SessionStatus::not_ready;
    }
    drain(chart_us(), true);
    if (stage_->result()) return SessionStatus::invalid_state;
    if (last_rule_us_ < chart_us()) (void)record({chart_us(), RuleAction::update});
    return record({chart_us(), RuleAction::super_time});
}

SessionStatus TimelineSession::acknowledge_full_combo() {
    if (stage_->phase() != SessionPhase::playing || stage_->ending() != EndingPhase::pending) {
        return SessionStatus::invalid_state;
    }
    if (last_rule_us_ < chart_us()) (void)record({chart_us(), RuleAction::update});
    if (stage_->result()) return SessionStatus::invalid_state;
    return record({chart_us(), RuleAction::acknowledge_full_combo});
}

SessionStatus TimelineSession::quit() noexcept {
    const auto status = stage_->quit();
    if (status == SessionStatus::ok) reverse_rate_.reset();
    return status;
}

SessionStatus TimelineSession::fail(std::uint32_t reason) noexcept {
    const auto status = stage_->fail(reason);
    if (status == SessionStatus::ok) reverse_rate_.reset();
    return status;
}

} // namespace rm64::classic
