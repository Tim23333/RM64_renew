#ifndef RM64_CLASSIC_TIMELINE_SESSION_H
#define RM64_CLASSIC_TIMELINE_SESSION_H

#include "rm64/classic_session.hpp"

#include <memory>

namespace rm64::classic {

// Scroll duration affects the visible chart window, independently of playback rate.
// Zero denotes an invalid setting and must not be used as a duration.
[[nodiscard]] int preset_travel_us(int preset) noexcept;
[[nodiscard]] int custom_travel_us(float speed) noexcept;

// Numerator over 2. Direction is represented by the session phase.
enum class PlaybackRate : std::uint32_t { half = 1, normal = 2, double_speed = 4 };

// A serialized host clock drives a deterministic sequence of Classic Stage updates.
// Input edges carry host microseconds at this boundary.
class TimelineSession final {
public:
    TimelineSession(ChartData chart, ChartTime hold_offset_us, RoundRules rules, bool practice);

    [[nodiscard]] SessionStatus configure_items(LocalItemUses items) noexcept;
    [[nodiscard]] SessionStatus start(std::int64_t host_us) noexcept;
    [[nodiscard]] SessionStatus start_with_preroll(std::int64_t host_us, ChartTime delay_us) noexcept;
    [[nodiscard]] SessionStatus submit_inputs(const std::vector<ContactEdge>& edges);
    [[nodiscard]] SessionStatus advance(std::int64_t host_us);
    [[nodiscard]] SessionStatus pause(std::int64_t host_us, bool preserve_holds = false);
    [[nodiscard]] SessionStatus resume(std::int64_t host_us, const std::vector<ContactEdge>& contacts = {});
    [[nodiscard]] SessionStatus set_judge_offset(std::int64_t host_us, std::int32_t offset_ms) noexcept;
    [[nodiscard]] SessionStatus set_rate(std::int64_t host_us, PlaybackRate rate);
    [[nodiscard]] SessionStatus seek(std::int64_t host_us, ChartTime target_us);
    [[nodiscard]] SessionStatus begin_reverse(std::int64_t host_us, PlaybackRate rate);
    [[nodiscard]] SessionStatus end_reverse(std::int64_t host_us);
    [[nodiscard]] SessionStatus request_super_time();
    [[nodiscard]] SessionStatus acknowledge_full_combo();
    [[nodiscard]] SessionStatus quit() noexcept;
    [[nodiscard]] SessionStatus fail(std::uint32_t reason) noexcept;

    [[nodiscard]] const Session& stage() const noexcept { return *stage_; }
    [[nodiscard]] const RoundRules& rules() const noexcept { return rules_; }
    [[nodiscard]] ChartTime chart_us() const noexcept { return position_x2_ / 2; }
    [[nodiscard]] ChartTime judge_us() const noexcept {
        return (stage_->result() ? stage_->result()->chart_us : chart_us()) - judge_offset_us_;
    }
    [[nodiscard]] std::int32_t judge_offset_ms() const noexcept {
        return static_cast<std::int32_t>(judge_offset_us_ / 1000);
    }
    [[nodiscard]] std::int64_t host_us() const noexcept { return host_us_; }
    [[nodiscard]] PlaybackRate rate() const noexcept { return reverse_rate_.value_or(forward_rate_); }
    [[nodiscard]] bool reversing() const noexcept { return reverse_rate_.has_value(); }
    [[nodiscard]] bool practice() const noexcept { return practice_; }
    [[nodiscard]] ChartTime segment_start_us() const noexcept { return segment_start_us_; }
    [[nodiscard]] std::uint64_t generation() const noexcept { return generation_; }
    [[nodiscard]] std::uint64_t event_floor() const noexcept { return event_floor_; }

private:
    enum class RuleAction { update, input, clear_contacts, super_time, acknowledge_full_combo };
    struct RuleCommand {
        ChartTime stamp_us;
        RuleAction action;
        ContactAction contact_action = ContactAction::down;
        ContactId contact = 0;
        int lane = 0;
    };

    [[nodiscard]] SessionStatus project(std::int64_t host_us, ChartTime& position_x2) const noexcept;
    [[nodiscard]] SessionStatus apply(const RuleCommand& command);
    [[nodiscard]] SessionStatus record(const RuleCommand& command);
    void drain(ChartTime target_us, bool inclusive);
    void commit(std::int64_t host_us, ChartTime position_x2) noexcept;
    [[nodiscard]] SessionStatus settle_and_pause(std::int64_t host_us, bool preserve_holds = false);
    void rebuild(ChartTime target_us);

    std::unique_ptr<Session> stage_;
    ChartTime hold_offset_us_;
    ChartTime judge_offset_us_ = 0;
    RoundRules rules_;
    bool practice_;
    std::int64_t host_us_ = 0;
    ChartTime position_x2_ = 0;
    PlaybackRate forward_rate_ = PlaybackRate::normal;
    std::optional<PlaybackRate> reverse_rate_;
    ChartTime played_through_us_ = 0;
    ChartTime segment_start_us_ = 0;
    ChartTime last_rule_us_ = -1;
    std::optional<ChartTime> pending_input_us_;
    std::uint64_t generation_ = 1;
    std::uint64_t event_floor_ = 0;
    std::vector<RuleCommand> history_;
};

} // namespace rm64::classic

#endif
