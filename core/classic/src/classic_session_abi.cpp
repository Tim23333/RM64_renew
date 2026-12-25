#include "rm64/classic_session_abi.h"

#include "rm64/classic/imd_reader.h"
#include "rm64/classic/timeline_session.h"

#include <algorithm>
#include <limits>
#include <stdexcept>

using namespace rm64::classic;

struct rm64_classic_session {
    std::uint64_t round_id;
    TimelineSession core;
    std::vector<ChartTime> render_end_prefix;

    rm64_classic_session(ChartData chart, const rm64_classic_round_config& config, bool life_refill)
        : round_id(config.round_id),
          core(std::move(chart), config.hold_offset_us,
               {static_cast<RoleId>(config.role_id), static_cast<SuperTimeMode>(config.super_time_mode),
                {0, 0, life_refill}}, config.practice != 0) {
        const auto& data = core.stage().play().chart();
        render_end_prefix.reserve(data.notes().size());
        ChartTime end = 0;
        for (const auto id : data.time_order()) {
            const auto& note = data.notes()[id];
            end = std::max(end, note.time_us + note.hold_duration_us());
            render_end_prefix.push_back(end);
        }
    }

    rm64_classic_context context() const noexcept { return {round_id, core.generation()}; }
    bool matches(rm64_classic_context other) const noexcept {
        return other.round_id == round_id && other.timeline_generation == core.generation();
    }
};

namespace {

rm64_classic_note snapshot_note(const PlaySession& play, const ChartNote& note) noexcept {
    return {note.time_us, note.hold_duration_us(), note.id, note.flag, static_cast<uint32_t>(note.kind),
        static_cast<uint32_t>(note.chain), note.lane, note.slide_target(),
        static_cast<uint32_t>(play.note_state(note.id)), note.previous.value_or(UINT32_MAX), note.next.value_or(UINT32_MAX)};
}

rm64_classic_status status(SessionStatus result) noexcept {
    switch (result) {
    case SessionStatus::ok: return RM64_CLASSIC_OK;
    case SessionStatus::invalid_argument: return RM64_CLASSIC_INVALID_ARGUMENT;
    case SessionStatus::invalid_state: return RM64_CLASSIC_INVALID_STATE;
    case SessionStatus::clock_order: return RM64_CLASSIC_CLOCK_ORDER;
    case SessionStatus::not_ready: return RM64_CLASSIC_NOT_READY;
    }
    return RM64_CLASSIC_INTERNAL_ERROR;
}

template <typename F>
rm64_classic_status command(rm64_classic_session* session, rm64_classic_context context, F action) noexcept {
    if (!session) return RM64_CLASSIC_INVALID_ARGUMENT;
    if (!session->matches(context)) return RM64_CLASSIC_STALE_CONTEXT;
    try {
        return status(action(session->core));
    } catch (...) {
        (void)session->core.fail(RM64_CLASSIC_FAILURE_INTERNAL);
        return RM64_CLASSIC_INTERNAL_ERROR;
    }
}

rm64_classic_stats stats(const ScoreState& score, std::uint32_t quota) noexcept {
    rm64_classic_stats out{};
    out.score = score.score;
    out.life = score.life;
    out.maximum_score = classic_max_score(quota);
    std::copy(score.grades.begin(), score.grades.end(), out.grades);
    out.combo = score.combo;
    out.max_combo = score.max_combo;
    out.quota = quota;
    out.max_life = score.max_life;
    return out;
}

rm64_classic_result_stats result_stats(const ResultStats& result, std::uint32_t quota) noexcept {
    return {stats(result.score, quota), result.accuracy, result.quality_ratio, result.quality, result.rating};
}

rm64_classic_event event(const JudgementEvent& item, rm64_classic_context context,
                         std::uint64_t sequence) noexcept {
    const auto& raw = item.raw;
    std::uint32_t flags = 0;
    if (raw.contact) flags |= RM64_CLASSIC_EVENT_HAS_CONTACT;
    if (item.adjusted.role_changed) flags |= RM64_CLASSIC_EVENT_ROLE;
    if (item.adjusted.repaired) flags |= RM64_CLASSIC_EVENT_REPAIR_STARTED;
    if (item.adjusted.super_time) flags |= RM64_CLASSIC_EVENT_SUPER_TIME;
    if (raw.reported_stamp_us) flags |= RM64_CLASSIC_EVENT_HAS_SOURCE;
    return {context, sequence, raw.stage_us, raw.reported_stamp_us.value_or(0), raw.note,
            raw.carrier_flag, raw.reported_ordinal.value_or(UINT32_MAX), static_cast<std::uint32_t>(raw.phase),
            raw.primary.raw, raw.secondary, item.adjusted.grade, raw.primary.distance_ms,
            raw.lane, raw.contact.value_or(0), raw.segment, flags};
}

} // namespace

extern "C" uint32_t rm64_classic_abi_version(void) {
    return 3u;
}

extern "C" rm64_classic_status rm64_classic_prepare(const rm64_classic_round_config* config,
    const uint8_t* imd, uint64_t imd_size, rm64_classic_session** output, rm64_classic_prepare_error* error) {
    return rm64_classic_prepare_with_item(config, imd, imd_size, 0, output, error);
}

extern "C" rm64_classic_status rm64_classic_prepare_with_item(const rm64_classic_round_config* config,
    const uint8_t* imd, uint64_t imd_size, uint32_t item_id, rm64_classic_session** output,
    rm64_classic_prepare_error* error) {
    const auto result = [error](rm64_classic_status code, uint32_t reader = 0, uint64_t offset = 0) {
        if (error) *error = {offset, reader, code};
        return code;
    };
    if (!output) return result(RM64_CLASSIC_INVALID_ARGUMENT);
    *output = nullptr;
    if (!config || !imd || imd_size > static_cast<std::uint64_t>(std::numeric_limits<std::ptrdiff_t>::max()) ||
        config->round_id == 0 || (item_id != 0 && item_id != 2) ||
        config->keys < 4 || config->keys > 6 || config->difficulty > RM64_CLASSIC_SPECIAL ||
        config->mirror > 1 || config->practice > 1 ||
        config->super_time_mode > RM64_CLASSIC_ST_MANUAL || !PlaySession::valid_stamp(config->hold_offset_us) ||
        !classic_role_supported(config->role_id)) {
        return result(RM64_CLASSIC_INVALID_ARGUMENT);
    }
    try {
        const std::vector<std::uint8_t> bytes(imd, imd + static_cast<std::ptrdiff_t>(imd_size));
        auto parsed = readImd(bytes, {static_cast<int>(config->keys), static_cast<Difficulty>(config->difficulty)});
        if (const auto* failure = std::get_if<ImdError>(&parsed)) {
            return result(RM64_CLASSIC_INVALID_IMD, static_cast<std::uint32_t>(failure->code) + 1, failure->byte_offset);
        }
        auto chart = std::get<ChartData>(std::move(parsed));
        if (config->mirror) chart = chart.mirrored();
        *output = new rm64_classic_session(std::move(chart), *config, item_id == 2);
        return result(RM64_CLASSIC_OK);
    } catch (const std::invalid_argument&) {
        return result(RM64_CLASSIC_UNSUPPORTED_CHART);
    } catch (...) {
        return result(RM64_CLASSIC_INTERNAL_ERROR);
    }
}

extern "C" rm64_classic_status rm64_classic_get_life_refill(const rm64_classic_session* session,
    int64_t* chart_us) {
    if (!session || !chart_us) return RM64_CLASSIC_INVALID_ARGUMENT;
    const auto at = session->core.stage().play().life_refill_at();
    if (!at) return RM64_CLASSIC_NOT_READY;
    *chart_us = *at;
    return RM64_CLASSIC_OK;
}

extern "C" rm64_classic_status rm64_classic_configure_items(rm64_classic_session* session,
    rm64_classic_context context, const uint32_t* item_ids, uint32_t item_count) {
    return command(session, context, [=](TimelineSession& core) {
        if (item_count > 4 || (!item_ids && item_count)) return SessionStatus::invalid_argument;
        LocalItemUses items{};
        uint32_t selected = 0;
        for (uint32_t i = 0; i < item_count; ++i) {
            const auto id = item_ids[i];
            switch (id) {
            case 1: items.miss_to_great += 3; break;
            case 2: items.life_refill = true; break;
            case 6: items.great_to_perfect = 5; break;
            case 10: items.miss_to_great += 9; break;
            default: return SessionStatus::invalid_argument;
            }
            const auto bit = 1u << id;
            if (selected & bit) return SessionStatus::invalid_argument;
            selected |= bit;
        }
        return core.configure_items(items);
    });
}

extern "C" void rm64_classic_close(rm64_classic_session* session) {
    delete session;
}

extern "C" rm64_classic_status rm64_classic_start(rm64_classic_session* session, rm64_classic_context context,
    int64_t host_us) {
    return command(session, context, [host_us](TimelineSession& core) { return core.start(host_us); });
}

extern "C" rm64_classic_status rm64_classic_start_with_preroll(rm64_classic_session* session,
    rm64_classic_context context, int64_t host_us, int64_t delay_us) {
    return command(session, context, [host_us, delay_us](TimelineSession& core) {
        return core.start_with_preroll(host_us, delay_us);
    });
}

extern "C" rm64_classic_status rm64_classic_submit_inputs(rm64_classic_session* session, rm64_classic_context context,
    const rm64_classic_input* inputs, uint32_t count) {
    return command(session, context, [inputs, count](TimelineSession& core) {
        if (!inputs && count) return SessionStatus::invalid_argument;
        if (core.stage().phase() != SessionPhase::playing) return SessionStatus::invalid_state;
        std::vector<ContactEdge> edges;
        edges.reserve(count);
        for (std::uint32_t i = 0; i < count; ++i) {
            const auto& input = inputs[i];
            if (input.action > RM64_CLASSIC_CANCEL_ALL) return SessionStatus::invalid_argument;
            edges.push_back({input.contact_id, static_cast<ContactAction>(input.action), input.lane, input.host_us});
        }
        return core.submit_inputs(edges);
    });
}

extern "C" rm64_classic_status rm64_classic_advance(rm64_classic_session* session, rm64_classic_context context,
    int64_t host_us) {
    return command(session, context, [host_us](TimelineSession& core) { return core.advance(host_us); });
}

extern "C" rm64_classic_status rm64_classic_pause(rm64_classic_session* session, rm64_classic_context context,
    int64_t host_us) {
    return command(session, context, [host_us](TimelineSession& core) { return core.pause(host_us); });
}

extern "C" rm64_classic_status rm64_classic_resume(rm64_classic_session* session, rm64_classic_context context,
    int64_t host_us) {
    return command(session, context, [host_us](TimelineSession& core) { return core.resume(host_us); });
}

extern "C" rm64_classic_status rm64_classic_pause_with_holds(rm64_classic_session* session,
    rm64_classic_context context, int64_t host_us) {
    return command(session, context, [host_us](TimelineSession& core) { return core.pause(host_us, true); });
}

extern "C" rm64_classic_status rm64_classic_resume_with_holds(rm64_classic_session* session,
    rm64_classic_context context, int64_t host_us, const rm64_classic_input* contacts, uint32_t count) {
    if (count > 32 || (count && !contacts)) return RM64_CLASSIC_INVALID_ARGUMENT;
    return command(session, context, [=](TimelineSession& core) {
        std::vector<ContactEdge> rebound;
        rebound.reserve(count);
        for (uint32_t i = 0; i < count; ++i) {
            const auto& contact = contacts[i];
            if (contact.action != RM64_CLASSIC_DOWN || contact.lane < 0 ||
                contact.lane >= core.stage().play().chart().selection().keys) return SessionStatus::invalid_argument;
            for (uint32_t j = 0; j < i; ++j) {
                if (contacts[j].contact_id == contact.contact_id) return SessionStatus::invalid_argument;
            }
            rebound.push_back({contact.contact_id, ContactAction::down, contact.lane, 0});
        }
        return core.resume(host_us, rebound);
    });
}

extern "C" rm64_classic_status rm64_classic_set_judge_offset(rm64_classic_session* session,
    rm64_classic_context context, int64_t host_us, int32_t offset_ms) {
    return command(session, context, [=](TimelineSession& core) { return core.set_judge_offset(host_us, offset_ms); });
}

extern "C" rm64_classic_status rm64_classic_get_judge_clock(const rm64_classic_session* session,
    int64_t* judge_us, int32_t* offset_ms) {
    if (!session || !judge_us || !offset_ms) return RM64_CLASSIC_INVALID_ARGUMENT;
    *judge_us = session->core.judge_us();
    *offset_ms = session->core.judge_offset_ms();
    return RM64_CLASSIC_OK;
}

extern "C" rm64_classic_status rm64_classic_set_rate(rm64_classic_session* session, rm64_classic_context context,
    int64_t host_us, uint32_t rate) {
    return command(session, context, [=](TimelineSession& core) { return core.set_rate(host_us, static_cast<PlaybackRate>(rate)); });
}

extern "C" rm64_classic_status rm64_classic_seek(rm64_classic_session* session, rm64_classic_context context,
    int64_t host_us, int64_t target_chart_us) {
    return command(session, context, [=](TimelineSession& core) { return core.seek(host_us, target_chart_us); });
}

extern "C" rm64_classic_status rm64_classic_begin_reverse(rm64_classic_session* session, rm64_classic_context context,
    int64_t host_us, uint32_t rate) {
    return command(session, context, [=](TimelineSession& core) { return core.begin_reverse(host_us, static_cast<PlaybackRate>(rate)); });
}

extern "C" rm64_classic_status rm64_classic_end_reverse(rm64_classic_session* session, rm64_classic_context context,
    int64_t host_us) {
    return command(session, context, [host_us](TimelineSession& core) { return core.end_reverse(host_us); });
}

extern "C" rm64_classic_status rm64_classic_request_super_time(rm64_classic_session* session, rm64_classic_context context) {
    return command(session, context, [](TimelineSession& core) { return core.request_super_time(); });
}

extern "C" rm64_classic_status rm64_classic_acknowledge_full_combo(rm64_classic_session* session,
    rm64_classic_context context) {
    return command(session, context, [](TimelineSession& core) { return core.acknowledge_full_combo(); });
}

extern "C" rm64_classic_status rm64_classic_quit(rm64_classic_session* session, rm64_classic_context context) {
    return command(session, context, [](TimelineSession& core) { return core.quit(); });
}

extern "C" rm64_classic_status rm64_classic_fail(rm64_classic_session* session, rm64_classic_context context, uint32_t reason) {
    return command(session, context, [reason](TimelineSession& core) {
        if (reason < RM64_CLASSIC_FAILURE_INTERNAL || reason > RM64_CLASSIC_FAILURE_HOST) return SessionStatus::invalid_argument;
        return core.fail(reason);
    });
}

extern "C" rm64_classic_status rm64_classic_get_snapshot(const rm64_classic_session* session, rm64_classic_snapshot* output) {
    if (!session || !output) return RM64_CLASSIC_INVALID_ARGUMENT;
    const auto& timeline = session->core;
    const auto& core = timeline.stage();
    const auto& play = core.play();
    const auto& st = play.super_time();
    const auto& role = play.role_state();
    const auto& result = core.result();
    const auto phase = timeline.reversing() ? static_cast<std::uint32_t>(RM64_CLASSIC_REVERSING) :
        static_cast<std::uint32_t>(core.phase());
    *output = {session->context(), result ? result->chart_us : timeline.chart_us(), play.chart().duration_us(),
        core.final_note_end(), core.events().size(), st.remaining_us, stats(play.score(), play.quota()),
        phase, static_cast<std::uint32_t>(core.ending()),
        static_cast<std::uint32_t>(play.chart().notes().size()), result ? result->failure_reason : 0,
        static_cast<std::uint32_t>(session->core.rules().role), static_cast<std::uint32_t>(play.role_profile().level),
        static_cast<std::uint32_t>(role.miss_to_great), static_cast<std::uint32_t>(role.grade_protection),
        static_cast<std::uint32_t>(role.hold_repairs), static_cast<std::uint32_t>(session->core.rules().super_time),
        st.charge, st.target, play.super_time_ready(), st.starts, st.protections,
        static_cast<std::uint32_t>(play.chart().selection().keys),
        static_cast<std::uint32_t>(play.chart().selection().difficulty),
        timeline.host_us(), timeline.segment_start_us(), timeline.event_floor(),
        static_cast<std::uint32_t>(timeline.rate()), timeline.practice()};
    return RM64_CLASSIC_OK;
}

extern "C" rm64_classic_status rm64_classic_read_events(const rm64_classic_session* session,
    rm64_classic_context context, uint64_t after_sequence,
    rm64_classic_event* output, uint32_t capacity, rm64_classic_event_page* page) {
    if (!session || !page || (!output && capacity)) return RM64_CLASSIC_INVALID_ARGUMENT;
    if (!session->matches(context)) return RM64_CLASSIC_STALE_CONTEXT;
    const auto& events = session->core.stage().events();
    if (after_sequence > events.size()) return RM64_CLASSIC_INVALID_ARGUMENT;
    after_sequence = std::max(after_sequence, session->core.event_floor());
    const auto count = static_cast<std::uint32_t>(std::min<std::uint64_t>(capacity, events.size() - after_sequence));
    for (std::uint32_t i = 0; i < count; ++i) {
        const auto position = after_sequence + i;
        output[i] = event(events[position], context, position + 1);
    }
    *page = {after_sequence + count, events.size(), count};
    return RM64_CLASSIC_OK;
}

extern "C" rm64_classic_status rm64_classic_get_event_skill_mask(const rm64_classic_session* session,
    rm64_classic_context context, uint64_t sequence, uint32_t* consumed) {
    if (!session || !consumed || sequence == 0) return RM64_CLASSIC_INVALID_ARGUMENT;
    if (!session->matches(context)) return RM64_CLASSIC_STALE_CONTEXT;
    const auto& events = session->core.stage().events();
    if (sequence <= session->core.event_floor() || sequence > events.size()) return RM64_CLASSIC_INVALID_ARGUMENT;
    *consumed = events[sequence - 1].adjusted.consumed_skills;
    return RM64_CLASSIC_OK;
}

extern "C" rm64_classic_status rm64_classic_get_role_quotas(const rm64_classic_session* session,
    rm64_classic_role_quotas* output) {
    if (!session || !output) return RM64_CLASSIC_INVALID_ARGUMENT;
    const auto& role = session->core.stage().play().role_state();
    *output = {static_cast<uint32_t>(role.miss_to_great), static_cast<uint32_t>(role.great_to_perfect),
        static_cast<uint32_t>(role.hold_repairs), static_cast<uint32_t>(role.preventive_miss_to_great),
        static_cast<uint32_t>(role.grade_protection)};
    return RM64_CLASSIC_OK;
}

extern "C" rm64_classic_status rm64_classic_read_notes(const rm64_classic_session* session, uint32_t first_note,
    rm64_classic_note* output, uint32_t capacity, uint32_t* written) {
    if (!session || !written || (!output && capacity)) return RM64_CLASSIC_INVALID_ARGUMENT;
    const auto& play = session->core.stage().play();
    const auto& notes = play.chart().notes();
    if (first_note > notes.size()) return RM64_CLASSIC_INVALID_ARGUMENT;
    const auto count = static_cast<std::uint32_t>(std::min<std::size_t>(capacity, notes.size() - first_note));
    for (std::uint32_t i = 0; i < count; ++i) {
        output[i] = snapshot_note(play, notes[first_note + i]);
    }
    *written = count;
    return RM64_CLASSIC_OK;
}

extern "C" rm64_classic_status rm64_classic_read_visible_notes(const rm64_classic_session* session,
    int64_t from_us, int64_t to_us, uint32_t* time_cursor, rm64_classic_note* output,
    uint32_t capacity, uint32_t* written) {
    if (!session || !time_cursor || !output || !capacity || !written || from_us > to_us)
        return RM64_CLASSIC_INVALID_ARGUMENT;
    const auto& play = session->core.stage().play();
    const auto& chart = play.chart();
    const auto& order = chart.time_order();
    if (*time_cursor > order.size()) return RM64_CLASSIC_INVALID_ARGUMENT;
    const auto& ends = session->render_end_prefix;
    auto index = *time_cursor ? *time_cursor :
        static_cast<uint32_t>(std::lower_bound(ends.begin(), ends.end(), from_us) - ends.begin());
    *written = 0;
    while (index < order.size() && *written < capacity) {
        const auto& note = chart.notes()[order[index]];
        if (note.time_us > to_us) break;
        ++index;
        if (note.time_us + note.hold_duration_us() >= from_us) output[(*written)++] = snapshot_note(play, note);
    }
    *time_cursor = index;
    return RM64_CLASSIC_OK;
}

extern "C" rm64_classic_status rm64_classic_get_natural_hold_tail_complete(const rm64_classic_session* session,
    uint32_t note_id, uint32_t* complete) {
    if (!session || !complete) return RM64_CLASSIC_INVALID_ARGUMENT;
    const auto& play = session->core.stage().play();
    if (note_id >= play.chart().notes().size()) return RM64_CLASSIC_INVALID_ARGUMENT;
    *complete = play.hold_judgement_complete(note_id);
    return RM64_CLASSIC_OK;
}

extern "C" rm64_classic_status rm64_classic_get_tap_hit_hidden(const rm64_classic_session* session,
    uint32_t note_id, uint32_t* hidden) {
    if (!session || !hidden) return RM64_CLASSIC_INVALID_ARGUMENT;
    const auto& play = session->core.stage().play();
    if (note_id >= play.chart().notes().size()) return RM64_CLASSIC_INVALID_ARGUMENT;
    *hidden = play.tap_hit_hidden(note_id);
    return RM64_CLASSIC_OK;
}

extern "C" rm64_classic_status rm64_classic_get_fold_prefix_hidden(const rm64_classic_session* session,
    uint32_t note_id, uint32_t* hidden) {
    if (!session || !hidden) return RM64_CLASSIC_INVALID_ARGUMENT;
    const auto& play = session->core.stage().play();
    if (note_id >= play.chart().notes().size()) return RM64_CLASSIC_INVALID_ARGUMENT;
    *hidden = play.fold_prefix_hidden(note_id);
    return RM64_CLASSIC_OK;
}

extern "C" rm64_classic_status rm64_classic_get_note_gray(const rm64_classic_session* session,
    uint32_t note_id, uint32_t* gray) {
    if (!session || !gray) return RM64_CLASSIC_INVALID_ARGUMENT;
    const auto& play = session->core.stage().play();
    if (note_id >= play.chart().notes().size()) return RM64_CLASSIC_INVALID_ARGUMENT;
    *gray = play.note_gray(note_id);
    return RM64_CLASSIC_OK;
}

extern "C" rm64_classic_status rm64_classic_get_fold_key_lane_mask(const rm64_classic_session* session,
    uint32_t* mask) {
    if (!session || !mask) return RM64_CLASSIC_INVALID_ARGUMENT;
    *mask = session->core.stage().play().fold_key_lane_mask();
    return RM64_CLASSIC_OK;
}

extern "C" rm64_classic_status rm64_classic_get_highlight_lane_mask(const rm64_classic_session* session,
    uint32_t* mask) {
    if (!session || !mask) return RM64_CLASSIC_INVALID_ARGUMENT;
    const auto& stage = session->core.stage();
    *mask = stage.phase() == rm64::classic::SessionPhase::playing ? stage.play().highlight_lane_mask() : 0;
    return RM64_CLASSIC_OK;
}

extern "C" rm64_classic_status rm64_classic_get_hold_effects(const rm64_classic_session* session,
    rm64_classic_hold_effects* output) {
    if (!session || !output) return RM64_CLASSIC_INVALID_ARGUMENT;
    const auto actors = session->core.stage().play().hold_effects();
    *output = {};
    for (std::uint32_t lane = 0; lane < actors.size(); ++lane) {
        if (const auto& actor = actors[lane]) {
            output->effects[output->count++] = {actor->started_us, actor->note, lane};
        }
    }
    return RM64_CLASSIC_OK;
}

extern "C" rm64_classic_status rm64_classic_get_result(const rm64_classic_session* session, rm64_classic_result* output) {
    if (!session || !output) return RM64_CLASSIC_INVALID_ARGUMENT;
    const auto& result = session->core.stage().result();
    if (!result) return RM64_CLASSIC_NOT_READY;
    const auto& play = session->core.stage().play();
    const auto quota = play.quota();
    *output = {session->context(), result->chart_us, result->adjustment.score_delta, result_stats(result->base, quota),
        result_stats(result->final, quota), static_cast<std::uint32_t>(result->outcome), result->failure_reason,
        result->outcome == Outcome::complete && !session->core.practice(), result->adjustment.rule,
        static_cast<std::uint32_t>(play.chart().selection().keys),
        static_cast<std::uint32_t>(play.chart().selection().difficulty),
        static_cast<std::uint32_t>(session->core.rules().role), static_cast<std::uint32_t>(play.role_profile().level)};
    return RM64_CLASSIC_OK;
}

extern "C" rm64_classic_status rm64_classic_get_result_role_contributions(const rm64_classic_session* session,
    uint32_t* perfect_added, uint32_t* miss_reduced) {
    if (!session || !perfect_added || !miss_reduced) return RM64_CLASSIC_INVALID_ARGUMENT;
    const auto& result = session->core.stage().result();
    if (!result) return RM64_CLASSIC_NOT_READY;
    *perfect_added = result->role_perfect_added;
    *miss_reduced = result->role_miss_reduced;
    return RM64_CLASSIC_OK;
}
