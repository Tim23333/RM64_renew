#include "rm64/classic/play_session.h"

#include <algorithm>
#include <limits>
#include <stdexcept>

namespace rm64::classic {
namespace {

constexpr TimingGrade miss{5, -1};
constexpr ChartTime max_stage_us = static_cast<ChartTime>(std::numeric_limits<std::int32_t>::max()) * 1000;

// Integrate tempo changes between the finger lifting and the authored end.
bool within_quarter_beat(const ChartData& chart, ChartTime now, ChartTime tail) {
    const auto& tempos = chart.tempos();
    if (tempos.empty() || !chart.tempos_ordered() || now > tail) return false;
    auto next = std::upper_bound(tempos.begin(), tempos.end(), now,
        [](ChartTime stamp, const TempoPoint& tempo) { return stamp < tempo.time_us; });
    double bpm = (next == tempos.begin() ? next : next - 1)->bpm;
    double elapsed = 0;
    for (; next != tempos.end() && next->time_us < tail; ++next) {
        elapsed += (next->time_us - now) * bpm;
        now = next->time_us;
        bpm = next->bpm;
    }
    return elapsed + (tail - now) * bpm < 15'000'000; // microseconds per minute / 4
}

} // namespace

bool PlaySession::valid_stamp(ChartTime value) noexcept {
    return value >= -max_stage_us && value <= max_stage_us;
}

PlaySession::PlaySession(ChartData chart, ChartTime hold_offset_us, RoundRules rules, ChartTime practice_start_us)
    : chart_(std::move(chart)), hold_offset_us_(hold_offset_us),
      role_(rules.role), chart_scoring_(prepare_scoring(chart_, practice_start_us)),
      super_time_(rules.super_time, chart_scoring_.quota),
      scoring_(role_.profile()), items_(rules.items),
      primary_bonus_ms_(role_.profile().primary_bonus_ms()),
      states_(chart_.notes().size(), NoteState::waiting), completed_holds_(chart_.notes().size()),
      tap_hits_(chart_.notes().size()), hidden_fold_prefix_(chart_.notes().size()),
      gray_notes_(chart_.notes().size()) {
    if (!valid_stamp(hold_offset_us)) throw std::invalid_argument("Classic Hold offset outside Stage clock range");
    chart_.visit_gestures([&](ChartTime start, const ChartNote& item) {
        if (start < practice_start_us) {
            states_[item.id] = NoteState::finished;
            return;
        }
        if (!item.previous) candidates_[item.lane].push_back(item.id);
    });
}

std::optional<ActiveContact> PlaySession::contact(ContactId id) const {
    const auto found = std::find_if(touches_.begin(), touches_.end(),
        [id](const auto& touch) { return touch.id == id; });
    if (found == touches_.end()) return std::nullopt;
    return ActiveContact{found->matched, found->working, found->segment, found->lane};
}

std::uint32_t PlaySession::highlight_lane_mask() const noexcept {
    std::uint32_t mask = 0;
    for (const auto& touch : touches_) {
        int lane = touch.lane;
        if (touch.working && note(*touch.working).chain != ChainPosition::single) {
            lane = note(touch.queued_holds.empty() ? *touch.working : touch.queued_holds.back()).lane;
        }
        if (lane >= 0) mask |= 1u << lane;
    }
    return mask;
}

std::uint32_t PlaySession::fold_key_lane_mask() const noexcept {
    std::uint32_t mask = 0;
    for (const auto& touch : touches_) {
        if (!touch.working) continue;
        const auto& member = note(touch.queued_holds.empty() ? *touch.working : touch.queued_holds.back());
        if (member.previous && hidden_fold_prefix_[*member.previous] && !completed_holds_[member.id])
            mask |= 1u << member.lane;
    }
    return mask;
}

std::array<std::optional<HoldEffect>, 6> PlaySession::hold_effects() const noexcept {
    std::array<std::optional<HoldEffect>, 6> result{};
    for (const auto& touch : touches_) {
        if (!touch.working) continue;
        const auto& working = note(*touch.working);
        if (working.kind != NoteKind::hold || completed_holds_[working.id]) continue;
        auto& actor = result[working.lane];
        if (!actor || actor->started_us <= touch.working_started_us + judge_offset_us_) {
            actor = HoldEffect{working.id, touch.working_started_us + judge_offset_us_};
        }
    }
    return result;
}

std::vector<JudgementEvent> PlaySession::take_events() {
    return std::exchange(events_, {});
}

bool PlaySession::submit_input(const ContactEdge& edge) {
    if (!valid_stamp(edge.stamp_us) || !valid_stamp(edge.stamp_us - judge_offset_us_) ||
        (last_edge_us_ && edge.stamp_us < *last_edge_us_) ||
        edge.lane < -1 || edge.lane >= chart_.selection().keys) {
        return false;
    }
    last_edge_us_ = edge.stamp_us;
    return submit_judge_input({edge.id, edge.action, edge.lane, edge.stamp_us - judge_offset_us_});
}

bool PlaySession::submit_judge_input(const ContactEdge& edge) {
    if (edge.action == ContactAction::cancel_all) {
        // Android delivers a physical cancellation to the original stage as UP for each finger.
        pending_tails_.clear();
        for (auto& touch : touches_) release(touch, edge.stamp_us);
        touches_.clear();
        return true;
    }
    const auto found = std::find_if(touches_.begin(), touches_.end(),
        [&edge](const auto& touch) { return touch.id == edge.id; });
    if (edge.action == ContactAction::down) {
        if (found == touches_.end()) touches_.push_back({edge.id, edge.lane, edge.stamp_us, true, {}, {}, {}});
    } else if (found != touches_.end()) {
        // A DOWN stamped at the last committed tick cannot schedule another
        // update there. Settle its same-time siblings in order before MOVE/UP,
        // even when the next edge is a few milliseconds later.
        if (found->match_pending) {
            for (auto pending = touches_.begin();; ++pending) {
                if (pending->match_pending && pending->stamp_us == found->stamp_us)
                    match(*pending, pending->stamp_us);
                if (pending == found) break;
            }
        }
        if (edge.action == ContactAction::move) {
            move(*found, edge);
        } else {
            if (!defer_tail(*found, edge.stamp_us)) release(*found, edge.stamp_us);
            touches_.erase(found);
        }
    }
    return true;
}

void PlaySession::clear_contacts() noexcept {
    pending_tails_.clear();
    for (auto& touch : touches_) end_hold(touch);
    touches_.clear();
}

void PlaySession::suspend_holds() noexcept {
    pending_tails_.clear();
    touches_.erase(std::remove_if(touches_.begin(), touches_.end(),
        [](const auto& touch) { return !touch.working; }), touches_.end());
}

void PlaySession::resume_holds(const std::vector<ContactEdge>& contacts, ChartTime chart_us) {
    std::uint32_t used = 0;
    for (auto it = touches_.begin(); it != touches_.end();) {
        // A queued fold has already accepted its destination; require that lane.
        const auto working = it->queued_holds.empty() ? *it->working : it->queued_holds.back();
        const int lane = note(working).lane;
        std::size_t index = 0;
        while (index < contacts.size() && (contacts[index].lane != lane || (used & (1u << index)))) ++index;
        if (index < contacts.size()) {
            used |= 1u << index;
            it->id = contacts[index].id;
            it->lane = lane;
            ++it;
        } else {
            release(*it, chart_us - judge_offset_us_);
            it = touches_.erase(it);
        }
    }
}

bool PlaySession::advance(ChartTime stage_us) {
    if (!valid_stamp(stage_us) || !valid_stamp(stage_us - judge_offset_us_) ||
        (stage_us_ && stage_us < *stage_us_)) return false;
    if (stage_us_) super_time_.advance(stage_us - *stage_us_);
    stage_us_ = stage_us;
    stage_us -= judge_offset_us_;
    // Stage's UpdateNotes (0x1B6B10) runs before the late pass (0x1B6B94).
    update_repairs(stage_us);
    pending_tails_.erase(std::remove_if(pending_tails_.begin(), pending_tails_.end(), [&](NoteId id) {
        return judge_hold_unit(note(id), hold_units(id) - 1, stage_us, nullptr);
    }), pending_tails_.end());
    for (auto& touch : touches_) {
        if (touch.match_pending && touch.stamp_us <= stage_us) match(touch, stage_us);
        update_hold(touch, stage_us);
    }
    // Original Update swaps the missed textures before running the no-input timeout scan.
    for (const auto id : gray_on_next_frame_) gray_hold_chain(id);
    gray_on_next_frame_.clear();
    expire(stage_us);
    super_time_.try_automatic();
    return true;
}

TimingGrade PlaySession::primary_grade(ChartTime center, ChartTime observed) const noexcept {
    return classify_classic_window(center, observed, primary_bonus_ms_);
}

void PlaySession::report(NoteId id, JudgementPhase phase, TimingGrade grade, int lane, std::uint16_t flag,
                         ChartTime stage, const Touch* touch, bool report_source,
                         std::optional<int> secondary, std::optional<std::uint32_t> segment) {
    const auto contact_id = touch ? std::optional<ContactId>(touch->id) : std::nullopt;
    const auto reported_time = report_source ?
        std::optional<ChartTime>((touch ? touch->stamp_us : stage) + judge_offset_us_) : std::nullopt;
    const auto ordinal = report_source ? std::optional<NoteId>(id) : std::nullopt;
    const RawJudgement raw{id, phase, grade, secondary.value_or(grade.raw), lane, flag,
                           stage + judge_offset_us_, contact_id,
                           reported_time, ordinal, segment.value_or(touch ? touch->segment : 0)};
    auto adjusted = role_.adjust(grade.raw, raw.secondary, super_time_.active(), items_);
    super_time_.apply_protection(grade.raw, adjusted);
    if (phase == JudgementPhase::tap && adjusted.grade < 5) tap_hits_[id] = true;
    super_time_.observe(grade.raw, adjusted.super_time);
    scoring_.commit(adjusted.grade, super_time_.active());
    const auto& score = scoring_.state();
    // 1.8.4-personal 0x1B12BC checks final Miss HP after protection/damage.
    if (items_.life_refill && adjusted.grade == 5 &&
        static_cast<float>(score.life) < static_cast<float>(score.max_life) * 0.2f) {
        items_.life_refill = false;
        life_refill_at_ = raw.stage_us;
        scoring_.refill_life();
    }
    events_.push_back({raw, adjusted});
    // Publish the terminal Hold's disappearance with the result that closes its last subdivision.
    if ((phase == JudgementPhase::hold_segment || phase == JudgementPhase::hold_repair) &&
        !note(id).next && (static_cast<ChartTime>(raw.segment) + 1) * chart_scoring_.hold_steps[id] > note(id).hold_duration_us()) {
        completed_holds_[id] = true;
    }
}

void PlaySession::match(Touch& touch, ChartTime stage) {
    touch.match_pending = false;
    if (touch.lane < 0 || (touch.matched && note(*touch.matched).lane == touch.lane)) return;
    const auto& candidates = candidates_[touch.lane];
    auto& cursor = candidate_cursors_[touch.lane];
    while (cursor < candidates.size() && states_[candidates[cursor]] != NoteState::waiting) ++cursor;
    // Input can arrive after a note's window but before the next timeout tick.
    // Settle it once before trying the same press on the next note in this lane.
    for (auto index = cursor; index < candidates.size(); ++index) {
        const auto id = candidates[index];
        const auto& candidate = note(id);
        if (states_[id] != NoteState::waiting) continue;
        const auto grade = primary_grade(candidate.time_us, touch.stamp_us);
        if (grade.raw < 0) continue;
        if (grade.raw == 5) {
            expire_note(candidate, stage);
            continue;
        }
        touch.matched = id;
        touch.segment = 0;
        states_[id] = NoteState::held;
        if (candidate.kind == NoteKind::tap) {
            report(id, JudgementPhase::tap, grade, candidate.lane, candidate.flag, stage, &touch, true,
                   classify_classic_window(candidate.time_us, touch.stamp_us).raw);
            states_[id] = NoteState::finished;
        } else {
            touch.working = id;
            touch.working_started_us = stage;
        }
        return;
    }
}

bool PlaySession::judge_hold_unit(const ChartNote& item, std::uint32_t segment, ChartTime stage, const Touch* touch) {
    // The original adds offset and segment time in f32 before truncating the due time.
    const float start_ms = static_cast<float>(item.time_us / 1000);
    const float offset_ms = static_cast<float>(static_cast<double>(hold_offset_us_) / 1000.0);
    const auto elapsed = segment * chart_scoring_.hold_steps[item.id];
    const float due_ms = (start_ms + offset_ms) + static_cast<float>(elapsed / 1000);
    if (stage < static_cast<ChartTime>(due_ms) * 1000) return false;
    const auto offset = static_cast<ChartTime>(offset_ms) * 1000;
    report(item.id, JudgementPhase::hold_segment, primary_grade(0, offset),
           item.lane, 2, stage, touch, false, classify_classic_window(0, offset).raw, segment);
    return true;
}

bool PlaySession::defer_tail(Touch& touch, ChartTime stamp) {
    if (!touch.working || touch.segment == 0) return false;
    const auto& item = note(*touch.working);
    if (item.kind != NoteKind::hold || item.chain != ChainPosition::single ||
        touch.segment + 1 != hold_units(item.id)) return false;
    const auto now = stamp - hold_offset_us_;
    const auto tail = item.time_us + item.hold_duration_us();
    if (primary_grade(now, tail).raw == 5 || !within_quarter_beat(chart_, now, tail)) return false;
    // Only the last scheduled subdivision survives. The real pointer is free immediately.
    pending_tails_.push_back(item.id);
    end_hold(touch);
    return true;
}

void PlaySession::update_hold(Touch& touch, ChartTime stage) {
    if (!touch.working) return;
    const auto& working = note(*touch.working);
    if (working.kind == NoteKind::slide) {
        if (primary_grade(working.time_us, stage).raw == 5) {
            const bool repaired = working.next && repair_hold(working.id, touch.segment, stage, &touch);
            if (!repaired) {
                report(working.id, JudgementPhase::timeout, miss, working.lane, working.flag, stage, &touch);
            }
            end_hold(touch, !repaired);
        }
        return;
    }

    const ChartTime elapsed = touch.segment * chart_scoring_.hold_steps[working.id];
    if (elapsed <= working.hold_duration_us()) {
        if (judge_hold_unit(working, touch.segment, stage, &touch)) ++touch.segment;
        return;
    }

    if (!touch.queued_holds.empty()) {
        if (working.id != *touch.matched) states_[working.id] = NoteState::finished;
        touch.working = touch.queued_holds.front();
        touch.queued_holds.pop_front();
        touch.segment = 0;
        touch.working_started_us = stage;
    } else if (!working.next) {
        end_hold(touch);
    } else {
        const auto& following = note(*working.next);
        if (following.kind == NoteKind::slide && primary_grade(following.time_us, stage).raw == 5) {
            const bool repaired = repair_missed_turn(following, stage, touch);
            if (!repaired) {
                report(working.id, JudgementPhase::chain_break, miss, working.lane,
                       note(*touch.matched).flag, stage, &touch);
            }
            end_hold(touch, !repaired);
        }
    }
}

void PlaySession::move(Touch& touch, const ContactEdge& edge) {
    // A missing lane is a transient excursion, not a release. Stationary samples
    // from a sibling pointer's MOVE cannot retry a prior empty press.
    if (edge.lane < 0 || touch.lane == edge.lane) return;
    touch.lane = edge.lane;
    if (defer_tail(touch, edge.stamp_us)) touch.matched.reset();
    if (!touch.matched || note(*touch.matched).kind == NoteKind::tap) {
        touch.stamp_us = edge.stamp_us;
        touch.match_pending = true;
        return;
    }
    if (!touch.working) return;
    const auto& working = note(*touch.working);
    if (working.chain != ChainPosition::single) {
        move_chain(touch, edge);
    } else if (working.kind == NoteKind::slide && edge.lane == working.slide_target()) {
        ++touch.segment;
        report(working.id, JudgementPhase::slide, primary_grade(working.time_us, edge.stamp_us),
               edge.lane, 1, edge.stamp_us, &touch, false,
               classify_classic_window(working.time_us, edge.stamp_us).raw);
        end_hold(touch);
        states_[working.id] = NoteState::slid;
    } else if (working.kind == NoteKind::hold && edge.lane != working.lane &&
               (touch.segment + 1) * chart_scoring_.hold_steps[working.id] < working.hold_duration_us()) {
        const auto repaired = repair_hold(working.id, touch.segment, edge.stamp_us, &touch);
        if (!repaired) {
            report(working.id, JudgementPhase::hold_shift, miss, working.lane, 2, edge.stamp_us, &touch);
        }
        end_hold(touch, !repaired);
    }
}

void PlaySession::move_chain(Touch& touch, const ContactEdge& edge) {
    const auto& root = note(*touch.matched);
    const auto& latest = note(touch.queued_holds.empty() ? *touch.working : touch.queued_holds.back());
    const ChartNote* turn = latest.kind == NoteKind::slide ? &latest :
                           latest.next ? &note(*latest.next) : nullptr;
    int min_lane = root.lane;
    int max_lane = root.lane;
    // The original range walk (0x1AE870) includes carrier lanes and the final Slide endpoint.
    for (const ChartNote* node = &root; node; node = node->next ? &note(*node->next) : nullptr) {
        const int lane = !node->next && node->kind == NoteKind::slide ? node->slide_target() : node->lane;
        min_lane = std::min({min_lane, node->lane, lane});
        max_lane = std::max({max_lane, node->lane, lane});
    }
    if (edge.lane < min_lane || edge.lane > max_lane) {
        if (completed_holds_[latest.id] && !latest.next) {
            end_hold(touch);
            return;
        }
        const bool repaired = repair_hold(latest.id, touch.segment, edge.stamp_us, &touch);
        if (!repaired && (touch.segment < hold_units(latest.id) || latest.next)) {
            report(latest.id, JudgementPhase::chain_break, miss, latest.lane, 0x20, edge.stamp_us, &touch);
        }
        end_hold(touch, !repaired);
        return;
    }
    if (!turn || turn->kind != NoteKind::slide || edge.lane != turn->slide_target()) return;
    const auto grade = primary_grade(turn->time_us, edge.stamp_us);
    if (grade.raw < 0 || grade.raw == 5) {
        // 0x1B2F9C scores the current Hold; 0x1B2FB4 attaches its remaining units to the turn.
        const bool repaired = repair_hold(*touch.working, touch.segment, edge.stamp_us, &touch, turn->id);
        if (!repaired) report(turn->id, JudgementPhase::chain_break, miss, turn->lane, 0x20, edge.stamp_us, &touch);
        end_hold(touch, !repaired);
        return;
    }
    // 0x1AE608 hides the accepted turn and its prefix while its Hold results can still drain.
    for (auto id = std::optional<NoteId>(turn->id); id && !hidden_fold_prefix_[*id]; id = note(*id).previous) {
        hidden_fold_prefix_[*id] = true;
    }
    if (turn->next) {
        states_[turn->id] = NoteState::held;
        states_[*turn->next] = NoteState::held;
        if (latest.kind == NoteKind::slide) {
            touch.working = *turn->next;
            touch.segment = 0;
            touch.working_started_us = edge.stamp_us;
        } else {
            touch.queued_holds.push_back(*turn->next);
        }
        return;
    }
    report(turn->id, JudgementPhase::slide, grade, turn->lane, 1, edge.stamp_us, &touch, false,
           classify_classic_window(turn->time_us, edge.stamp_us).raw);
    end_hold(touch);
    states_[turn->id] = NoteState::slid;
}

void PlaySession::release(Touch& touch, ChartTime stamp) {
    if (!touch.working) return;
    const auto& root = note(*touch.matched);
    const auto& working = note(*touch.working);
    if (completed_holds_[working.id]) {
        end_hold(touch);
        return;
    }
    const auto progress = (touch.segment + 1) * chart_scoring_.hold_steps[root.id];
    bool interrupted = working.next.has_value() || working.kind == NoteKind::slide;
    if (root.chain == ChainPosition::single &&
        (root.kind == NoteKind::slide || progress < root.hold_duration_us())) {
        interrupted = root.kind != NoteKind::hold || !repair_hold(root.id, touch.segment, stamp, &touch);
        if (interrupted) {
            report(root.id, JudgementPhase::early_release, miss, root.lane, root.flag, stamp, &touch);
        }
    } else if (working.chain == ChainPosition::tail && progress < working.hold_duration_us()) {
        interrupted = !repair_hold(working.id, touch.segment, stamp, &touch);
        if (interrupted) {
            report(working.id, JudgementPhase::early_release, miss, working.lane, working.flag, stamp, &touch);
        }
    } else if (working.next && (working.kind == NoteKind::slide || note(*working.next).kind == NoteKind::slide)) {
        // UP uses the scored member, even if MOVE already queued another Hold.
        interrupted = !repair_hold(working.id, touch.segment, stamp, &touch);
        if (interrupted) {
            report(working.id, JudgementPhase::chain_break, miss, working.lane, 0x20, stamp, &touch);
        }
    } else if (working.next) {
        report(root.id, JudgementPhase::early_release, miss, root.lane, root.flag, stamp, &touch);
    }
    end_hold(touch, interrupted);
}

void PlaySession::end_hold(Touch& touch, bool interrupted) {
    if (!touch.working) return;
    if (interrupted) gray_hold_chain(*touch.matched);
    for (std::optional<NoteId> id = touch.matched; id; id = note(*id).next) {
        if (states_[*id] == NoteState::held) states_[*id] = NoteState::finished;
    }
    touch.working.reset();
    touch.queued_holds.clear();
}

void PlaySession::gray_hold_chain(NoteId root) noexcept {
    for (auto id = std::optional<NoteId>(root); id; id = note(*id).next) {
        if (!hidden_fold_prefix_[*id] && !completed_holds_[*id]) gray_notes_[*id] = true;
    }
}

void PlaySession::expire(ChartTime stage) {
    const auto& ordered = chart_.time_order();
    std::vector<NoteId> expired;
    while (expiry_cursor_ < ordered.size()) {
        const auto& candidate = note(ordered[expiry_cursor_]);
        if (primary_grade(candidate.time_us, stage).raw != 5) break;
        ++expiry_cursor_;
        if (states_[candidate.id] == NoteState::waiting && !candidate.previous) expired.push_back(candidate.id);
    }
    std::sort(expired.begin(), expired.end());
    for (const auto id : expired) expire_note(note(id), stage);
}

void PlaySession::expire_note(const ChartNote& item, ChartTime stage) {
    states_[item.id] = NoteState::finished;
    if ((item.kind == NoteKind::hold || item.chain == ChainPosition::head) &&
        repair_hold(item.id, 0, stage, nullptr)) return;
    if (item.kind != NoteKind::tap) gray_on_next_frame_.push_back(item.id);
    const bool carries_clock = item.chain == ChainPosition::single && item.kind != NoteKind::hold;
    report(item.id, JudgementPhase::timeout, miss, item.lane, item.flag, stage, nullptr, carries_clock);
}

std::uint32_t PlaySession::hold_units(NoteId id) const noexcept {
    const auto& item = note(id);
    return item.kind == NoteKind::hold ? static_cast<std::uint32_t>(item.hold_duration_us() / chart_scoring_.hold_steps[id]) + 1 : 0;
}

bool PlaySession::repair_hold(NoteId id, std::uint32_t segment, ChartTime stage, const Touch* touch,
                              std::optional<NoteId> continuation) {
    const auto count = hold_units(id);
    const bool immediate = segment < count;
    if (!role_.spend_hold_repair(immediate)) return false;
    const auto& item = note(id);
    const auto target = continuation.value_or(id);
    if (immediate) {
        report(id, JudgementPhase::hold_repair, {3, -1}, item.lane, item.flag, stage, touch, false, 4, segment);
        ++segment;
    }
    if (segment < count) repairs_.push_back({target, segment, count - segment, stage / 1000});
    else if (note(target).chain != ChainPosition::single) hidden_fold_prefix_[target] = true;
    return true;
}

bool PlaySession::repair_missed_turn(const ChartNote& turn, ChartTime stage, const Touch& touch) {
    if (turn.next) {
        const auto& following = note(*turn.next);
        if (following.kind == NoteKind::hold) return repair_hold(following.id, 0, stage, &touch);
        return role_.spend_hold_repair(false);
    }
    if (!role_.spend_hold_repair()) return false;
    report(turn.id, JudgementPhase::hold_repair, {3, -1}, turn.lane, turn.flag, stage, &touch, false, 5, 0);
    hidden_fold_prefix_[turn.id] = true;
    return true;
}

void PlaySession::update_repairs(ChartTime stage) {
    const auto now = stage / 1000;
    for (auto& repair : repairs_) {
        const auto& item = note(repair.note);
        const auto tail = static_cast<float>(item.time_us / 1000) +
                          static_cast<float>(static_cast<double>(hold_offset_us_) / 1000.0) + item.param;
        const auto interval = static_cast<ChartTime>((tail - static_cast<float>(repair.last_ms)) / repair.remaining);
        if (now - repair.last_ms <= interval) continue;
        report(item.id, JudgementPhase::hold_repair, {3, -1}, item.lane, item.flag, stage, nullptr, false, 4,
               repair.segment++);
        repair.last_ms = now;
        if (--repair.remaining == 0 && item.chain != ChainPosition::single) hidden_fold_prefix_[item.id] = true;
    }
    repairs_.erase(std::remove_if(repairs_.begin(), repairs_.end(),
        [](const auto& repair) { return repair.remaining == 0; }), repairs_.end());
}

} // namespace rm64::classic
