#include "rm64/papa_session_abi.h"

#include "rm64/papa_session.h"
#include "rm64/papa_timeline.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <limits>
#include <memory>
#include <stdexcept>
#include <utility>

using namespace rm64::papa;

struct rm64_papa_session {
    rm64_papa_session(std::uint64_t id, MdeChart data, PapaSessionSetup setup)
        : round_id(id), note_count(static_cast<std::uint32_t>(data.notes.size())),
          chart(std::move(data)), round(std::move(chart.notes), setup),
          timeline_pose(timeline_cursor.advance(chart, 0)) {}

    std::uint64_t round_id;
    std::uint32_t note_count;
    MdeChart chart;
    PapaSession round;
    PapaTimelineCursor timeline_cursor;
    PapaTimelinePose timeline_pose;
    std::int32_t timeline_clock_ms = 0;
    std::uint64_t latest_sequence = 0;
    std::vector<rm64_papa_event> events;
    std::vector<PapaScoredJudgement> scored;
    std::vector<PapaOrderedNoteCue> note_cues;
    rm64_papa_feedback_batch feedback{};
    std::array<rm64_papa_hit_fx, RM64_PAPA_FEEDBACK_MAX> hit_fx{};
    bool faulted = false;
};

namespace {

constexpr std::uint32_t known_gates = RM64_PAPA_GATE_MODAL | RM64_PAPA_GATE_NO_MISS_NOTICE |
                                     RM64_PAPA_GATE_ITEMS | RM64_PAPA_GATE_ROLE_MASK |
                                     RM64_PAPA_GATE_COUNTDOWN;

constexpr std::array music_codes{RM64_PAPA_MUSIC_PLAY, RM64_PAPA_MUSIC_PAUSE,
                                 RM64_PAPA_MUSIC_RESUME, RM64_PAPA_MUSIC_STOP,
                                 RM64_PAPA_MUSIC_PLAY_ALL_COMBO, RM64_PAPA_MUSIC_PLAY_TITLE_BGM};
constexpr std::array touch_codes{RM64_PAPA_DOWN, RM64_PAPA_MOVE, RM64_PAPA_UP};
constexpr std::array phase_codes{RM64_PAPA_PHASE_ENTERING, RM64_PAPA_PHASE_GATED,
                                 RM64_PAPA_PHASE_PLAYING, RM64_PAPA_PHASE_PAUSED, RM64_PAPA_PHASE_FINISHED};
constexpr std::array judgement_codes{
    RM64_PAPA_NOTE_HEAD, RM64_PAPA_NOTE_SEGMENT, RM64_PAPA_NOTE_EARLY_UP, RM64_PAPA_NOTE_OUTSIDE,
    RM64_PAPA_NOTE_TIMEOUT, RM64_PAPA_NOTE_FILL, RM64_PAPA_NOTE_SLIDE,
};
constexpr std::array pose_types{
    RM64_PAPA_POSE_TAP, RM64_PAPA_POSE_HOLD, RM64_PAPA_POSE_SLIDE, RM64_PAPA_POSE_LONG_SLIDE,
};
constexpr std::array actor_states{RM64_PAPA_ACTOR_OPEN, RM64_PAPA_ACTOR_HELD, RM64_PAPA_ACTOR_CLOSED};
static_assert(std::tuple_size_v<decltype(PapaNoteLinkMesh::offsets)> == RM64_PAPA_NOTE_LINK_VERTEX_COUNT);

rm64_papa_point point(MdePoint source) {
    return {source.x, source.y};
}

rm64_papa_path_cursor cursor(PapaPathCursor source) {
    return {point(source.position), static_cast<std::uint32_t>(source.sample_index)};
}

PapaSessionSetup session_setup(const rm64_papa_setup& setup, const MdeChart& chart) {
    const auto& r = setup.role;
    const auto& l = setup.life;
    PapaSessionSetup result{
        {r.id, r.timing_property_1, r.miss_protection_8, r.great_upgrade_9, r.long_fill_10,
         r.tail_fill_13, r.revive_cooldown_seconds_16, r.grade_protection_17,
         r.dream_protection_19, r.dream_long_fill_20},
        {l.life_capacity, l.life_per_hit, l.life_per_miss, l.starting_star_bonus, l.star_loss_per_miss},
        setup.selected_song_seconds, setup.saved_offset_ms,
    };
    if (setup.mode == RM64_PAPA_DEMONSTRATION) {
        result.demonstration_length_seconds = static_cast<float>(chart.length_seconds);
    }
    result.automatic_replay = setup.mode == RM64_PAPA_AUTO_REPLAY;
    return result;
}

rm64_papa_event& append(rm64_papa_session& session, std::uint32_t type) {
    auto& event = session.events.emplace_back();
    event.sequence = ++session.latest_sequence;
    event.type = type;
    return event;
}

void append_music(rm64_papa_session& session, PapaMusicAction action) {
    append(session, RM64_PAPA_EVENT_MUSIC).value.music = music_codes[static_cast<std::size_t>(action)];
}

void append_continue_sound(rm64_papa_session& session) {
    // Both the menu button (0x39297C) and a successful revival reply
    // (0x395658) request this cue before the next countdown frame.
    append(session, RM64_PAPA_EVENT_STAGE_SOUND).value.stage_sound = {
        session.round.stage_clock_ms(), RM64_PAPA_STAGE_SOUND_CONTINUE};
}

void append_result_handoff(rm64_papa_session& session) {
    const auto& result = session.round.result().frozen();
    if (!result || result->outcome == RM64_PAPA_184_QUIT) return;

    const bool completed = result->outcome == RM64_PAPA_184_COMPLETED;
    if (completed) {
        auto& payload = append(session, RM64_PAPA_EVENT_RESULT_SUMMARY).value.result_summary;
        rm64_papa_184_summary(&result->rollup->summary, payload, sizeof(payload));
    }
    append(session, RM64_PAPA_EVENT_RESULT_STAGE).value.result_stage =
        completed ? RM64_PAPA_STAGE_RESULT : RM64_PAPA_STAGE_FAILED;
}

void append_role_notice(rm64_papa_session& session, const PapaRoleNotice& notice) {
    append(session, RM64_PAPA_EVENT_ROLE_NOTICE).value.role_notice =
        {notice.stage_clock_ms, notice.note_id, notice.segment, notice.code};
}

void append_note_events(rm64_papa_session& session) {
    auto next = session.note_cues.begin();
    const auto append_cues = [&](std::size_t judgement_count) {
        while (next != session.note_cues.end() && next->after_judgements == judgement_count) {
            if (const auto* sound = std::get_if<PapaNoteSound>(&next->request)) {
                append(session, RM64_PAPA_EVENT_NOTE_SOUND).value.note_sound = {
                    sound->stage_clock_ms, sound->note_id, sound->sound_id,
                    sound->action == PapaNoteSoundAction::Play ? RM64_PAPA_NOTE_SOUND_PLAY : RM64_PAPA_NOTE_SOUND_STOP,
                };
            } else {
                append_role_notice(session, std::get<PapaRoleNotice>(next->request));
            }
            ++next;
        }
    };
    for (std::size_t i = 0; i < session.scored.size(); ++i) {
        append_cues(i);
        const auto& score = session.scored[i];
        const auto& note = score.note;
        for (std::size_t j = 0; j < score.cues.count; ++j) {
            const auto& cue = score.cues.entries[j];
            if (cue.item_remaining) {
                append(session, RM64_PAPA_EVENT_JUDGEMENT_ITEM).value.judgement_item =
                    {note.stage_clock_ms, note.note_id, note.segment, *cue.item_remaining, cue.id};
            } else {
                append_role_notice(session, {note.stage_clock_ms, note.note_id, note.segment, cue.id});
            }
        }
        if (score.runtime_miss_immunity) {
            append(session, RM64_PAPA_EVENT_RUNTIME_MISS_IMMUNITY).value.runtime_miss_immunity =
                {note.stage_clock_ms, note.note_id, note.segment};
        }
        append(session, RM64_PAPA_EVENT_JUDGEMENT).value.judgement = {
            note.stage_clock_ms, note.note_id, note.segment,
            static_cast<std::uint32_t>(judgement_codes[static_cast<std::size_t>(note.kind)]),
            note.contact_id.has_value(), note.contact_id.value_or(0),
            note.grades.raw_grade, note.grades.candidate_grade, score.adjusted_grade,
            score.live_score, score.life,
        };
    }
    append_cues(session.scored.size());
    session.note_cues.clear();
    session.scored.clear();
}

int32_t validate_input_batch(const rm64_papa_session& session, const rm64_papa_input* inputs, uint32_t count) {
    if (count != 0 && !inputs) return RM64_PAPA_INVALID;
    if (session.faulted) return RM64_PAPA_INTERNAL;
    if (session.round.phase() == PapaSessionPhase::Entering ||
        session.round.phase() == PapaSessionPhase::Finished ||
        (session.round.automatic_replay() && count != 0)) return RM64_PAPA_BAD_STATE;
    for (std::uint32_t i = 0; i < count; ++i) {
        if (inputs[i].action < RM64_PAPA_DOWN || inputs[i].action > RM64_PAPA_UP) return RM64_PAPA_INVALID;
    }
    return RM64_PAPA_OK;
}

std::uint32_t dispatch_input_batch(rm64_papa_session& session, const rm64_papa_input* inputs, uint32_t count) {
    std::uint32_t ignored = 0;
    for (std::uint32_t i = 0; i < count; ++i) {
        const auto& input = inputs[i];
        const auto action = static_cast<ContactAction>(input.action - RM64_PAPA_DOWN);
        if (!session.round.input(action, input.id, {input.x, input.y}, session.scored, &session.note_cues)) ++ignored;
    }
    append_note_events(session); // Player UP can submit before the frame update.
    return ignored;
}

rm64_papa_snapshot_data snapshot(const rm64_papa_session& session) {
    const auto& ledger = session.round.result();
    const auto& live = ledger.live();
    return {
        session.round_id, session.latest_sequence,
        static_cast<std::uint32_t>(phase_codes[static_cast<std::size_t>(session.round.phase())]),
        session.round.stage_clock_ms(), live.score, ledger.life(), live.combo, live.max_combo,
        ledger.stars(), live.amazing, live.perfect, live.great, live.miss,
    };
}

enum class PathMesh { Ribbon, HoldMarkers, SlideOverlay };

int32_t read_path_vertices(const rm64_papa_session* session, int32_t note_id, uint32_t first,
                           rm64_papa_ribbon_vertex* out, uint32_t capacity, uint32_t* written, PathMesh mesh,
                           rm64_papa_point* origin = nullptr) {
    if (!session || !written || (capacity != 0 && !out)) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto* path = session->round.notes().active_path(note_id);
    if (!path) return RM64_PAPA_INVALID;
    const auto* data = &path->ribbon();
    if (mesh == PathMesh::HoldMarkers) data = &path->hold_markers();
    if (mesh == PathMesh::SlideOverlay) data = &path->slide_overlay();
    const auto& vertices = *data;
    if (first > vertices.size()) return RM64_PAPA_INVALID;
    const auto count = std::min<std::size_t>(capacity, vertices.size() - first);
    for (std::size_t i = 0; i < count; ++i) {
        const auto vertex = vertices[first + i];
        out[i] = {vertex.x, vertex.y, vertex.u, vertex.v};
    }
    *written = static_cast<std::uint32_t>(count);
    if (origin) *origin = point(path->hold_marker_origin());
    return RM64_PAPA_OK;
}

} // namespace

uint32_t rm64_papa_get_abi_version(void) {
    return RM64_PAPA_ABI_VERSION;
}

int32_t rm64_papa_setup_role_life(rm64_papa_setup* setup, int32_t property_2,
                                 int32_t property_4, int32_t property_5) {
    if (!setup) return RM64_PAPA_INVALID;

    // The original ARM multiply keeps the low word before signed division.
    const auto signed_word = [](std::uint32_t word) {
        std::int32_t value;
        std::memcpy(&value, &word, sizeof(value));
        return value;
    };
    setup->life.life_capacity = signed_word(10000u + 100u * static_cast<std::uint32_t>(property_2));
    setup->life.life_per_miss = 950 - signed_word(950u * static_cast<std::uint32_t>(property_4)) / 100;
    setup->life.life_per_hit = 38 + signed_word(38u * static_cast<std::uint32_t>(property_5)) / 100;
    return RM64_PAPA_OK;
}

int32_t rm64_papa_create(const rm64_papa_setup* setup, const void* mde, size_t length,
                        rm64_papa_session** out) {
    if (!out) return RM64_PAPA_INVALID;
    *out = nullptr;
    if (!setup || !mde || length == 0 || setup->mode > RM64_PAPA_AUTO_REPLAY ||
        setup->life.life_capacity <= 0) return RM64_PAPA_INVALID;
    try {
        auto chart = read_mde(std::string_view(static_cast<const char*>(mde), length));
        const auto config = session_setup(*setup, chart);
        auto session = std::make_unique<rm64_papa_session>(setup->round_id, std::move(chart), config);
        *out = session.release();
        return RM64_PAPA_OK;
    } catch (const std::invalid_argument&) {
        return RM64_PAPA_INVALID;
    } catch (const std::runtime_error&) {
        return RM64_PAPA_INVALID;
    } catch (...) {
        return RM64_PAPA_INTERNAL;
    }
}

void rm64_papa_destroy(rm64_papa_session* session) {
    delete session;
}

int32_t rm64_papa_chart_info_get(const rm64_papa_session* session, rm64_papa_chart_info* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto& chart = session->chart;
    *out = {chart.length_seconds, papa_default_camera_size, chart.canvas_size.x, chart.canvas_size.y,
            session->note_count, static_cast<std::uint32_t>(chart.judgement_count),
            static_cast<std::uint32_t>(chart.camera.size())};
    return RM64_PAPA_OK;
}

int32_t rm64_papa_camera_at(const rm64_papa_session* session, int32_t stage_ms,
                           rm64_papa_camera_pose* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto pose = sample_mde_camera(session->chart, stage_ms);
    if (!pose) return RM64_PAPA_NO_CAMERA;
    *out = {pose->position.x, pose->position.y, pose->size};
    return RM64_PAPA_OK;
}

int32_t rm64_papa_timeline_get(const rm64_papa_session* session, rm64_papa_timeline* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto& pose = session->timeline_pose;
    *out = {session->timeline_clock_ms, {pose.camera.position.x, pose.camera.position.y, pose.camera.size},
            pose.bpm, pose.beat_origin_ms, pose.beat_scale};
    return RM64_PAPA_OK;
}

int32_t rm64_papa_background_transform_get(const rm64_papa_session* session, uint32_t frame_width,
                                           uint32_t frame_height, rm64_papa_background_transform* out) {
    if (!session || !out || frame_width == 0 || frame_height == 0) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto transform = project_papa_background(session->chart, session->timeline_pose.camera,
                                                   frame_width, frame_height);
    *out = transform ? rm64_papa_background_transform{1, transform->x, transform->y,
                    transform->scale_x, transform->scale_y} : rm64_papa_background_transform{};
    return RM64_PAPA_OK;
}

int32_t rm64_papa_hud_get(const rm64_papa_session* session, rm64_papa_hud* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto& hud = session->round.hud();
    *out = hud ? rm64_papa_hud{1, hud->progress.has_value(), hud->stage_clock_ms, hud->score,
                              hud->life, hud->stars, hud->progress.value_or(0.0f)} : rm64_papa_hud{};
    return RM64_PAPA_OK;
}

int32_t rm64_papa_hud_star_points_get(const rm64_papa_session* session, int32_t* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto& hud = session->round.hud();
    if (!hud) return RM64_PAPA_BAD_STATE;
    *out = hud->star_points;
    return RM64_PAPA_OK;
}

int32_t rm64_papa_configure_stars(rm64_papa_session* session, const rm64_papa_star_setup* setup) {
    if (!session || !setup || setup->selected_chart_level < -1 || setup->selected_chart_level > 255) {
        return RM64_PAPA_INVALID;
    }
    if (session->faulted) return RM64_PAPA_INTERNAL;
    PapaStarSetup stars{std::nullopt, setup->bonus_max_level, setup->bonus_points, setup->miss_loss};
    if (setup->selected_chart_level >= 0) {
        stars.selected_chart_level = static_cast<std::uint8_t>(setup->selected_chart_level);
    }
    return session->round.configure_stars(stars) ? RM64_PAPA_OK : RM64_PAPA_BAD_STATE;
}

int32_t rm64_papa_configure_slide_uv_clock(rm64_papa_session* session, const rm64_papa_slide_uv_clock* clock) {
    if (!session || !clock || clock->initialized > 1) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto previous = clock->initialized ? std::optional{clock->previous_pose_ms} : std::nullopt;
    return session->round.configure_slide_uv_clock(previous) ? RM64_PAPA_OK : RM64_PAPA_BAD_STATE;
}

int32_t rm64_papa_slide_uv_clock_get(const rm64_papa_session* session, rm64_papa_slide_uv_clock* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto previous = session->round.notes().slide_uv_clock();
    *out = {previous.has_value(), previous.value_or(0)};
    return RM64_PAPA_OK;
}

int32_t rm64_papa_configure_role_timing_lifetime(rm64_papa_session* session, uint32_t started_ms,
                                               uint32_t duration_ms, rm64_papa_role_wall_clock_ms read_clock,
                                               void* context) {
    if (!session || (duration_ms != 0 && !read_clock)) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    return session->round.configure_role_timing_lifetime({started_ms, duration_ms, read_clock, context}) ?
        RM64_PAPA_OK : RM64_PAPA_BAD_STATE;
}

int32_t rm64_papa_configure_role_score_property(rm64_papa_session* session, int32_t property_18) {
    if (!session) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    return session->round.configure_role_score_property(property_18) ? RM64_PAPA_OK : RM64_PAPA_BAD_STATE;
}

int32_t rm64_papa_configure_revival(rm64_papa_session* session, const rm64_papa_revive_setup* setup) {
    if (!session || !setup || setup->protection_ms < 0) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto& p = setup->prices;
    return session->round.configure_revival({{p[0], p[1], p[2], p[3], p[4]}, setup->protection_ms}) ?
        RM64_PAPA_OK : RM64_PAPA_BAD_STATE;
}

int32_t rm64_papa_configure_judgement_items(rm64_papa_session* session, const rm64_papa_judgement_items* setup) {
    if (!session || !setup || setup->miss_to_great < 0 || setup->great_to_perfect < 0) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    return session->round.configure_judgement_items({setup->miss_to_great, setup->great_to_perfect}) ?
        RM64_PAPA_OK : RM64_PAPA_BAD_STATE;
}

int32_t rm64_papa_apply_item_effects(rm64_papa_session* session, const uint16_t* ids, uint32_t count) {
    if (!session || (count != 0 && !ids) || count > RM64_PAPA_ITEM_EFFECTS_MAX) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    try {
        const auto star_boost = session->round.replace_item_effects(ids, count);
        if (!star_boost.has_value()) return RM64_PAPA_BAD_STATE;
        session->events.clear();
        if (*star_boost) {
            append(*session, RM64_PAPA_EVENT_ITEM_STAR_GAIN).value.item_star_gain_per_hit =
                session->round.result().star_gain_per_hit();
        }
        return RM64_PAPA_OK;
    } catch (...) {
        session->faulted = true;
        return RM64_PAPA_INTERNAL;
    }
}

int32_t rm64_papa_item_state_get(const rm64_papa_session* session, rm64_papa_item_state* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto& items = session->round.judgement_items();
    *out = {{items.miss_to_great, items.great_to_perfect}, session->round.runtime_miss_immunity(),
            session->round.result().star_gain_per_hit()};
    return RM64_PAPA_OK;
}

int32_t rm64_papa_item_hud_get(const rm64_papa_session* session, rm64_papa_item_hud* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    *out = {};
    const auto& items = session->round.judgement_items();
    if (items.miss_to_great > 0) out->rows[out->count++] = {101, items.miss_to_great};
    if (items.great_to_perfect > 0) out->rows[out->count++] = {102, items.great_to_perfect};
    if (session->round.item_luck_visible()) out->rows[out->count++] = {122, -1};
    return RM64_PAPA_OK;
}

int32_t rm64_papa_set_runtime_miss_immunity(rm64_papa_session* session, uint32_t enabled) {
    if (!session || enabled > 1) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    return session->round.set_runtime_miss_immunity(enabled != 0) ? RM64_PAPA_OK : RM64_PAPA_BAD_STATE;
}

int32_t rm64_papa_control(rm64_papa_session* session, uint32_t action) {
    if (!session || action < RM64_PAPA_ENTER || action > RM64_PAPA_ROLE_INTRO_ARRIVED) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    try {
        switch (action) {
            case RM64_PAPA_ENTER: {
                const auto music = session->round.enter();
                if (!music) return RM64_PAPA_BAD_STATE;
                session->events.clear();
                // 0x3978D4–0x3978DC applies 0.95 before the stage starts its track.
                append(*session, RM64_PAPA_EVENT_MUSIC_VOLUME).value.background_volume = 0.95f;
                for (const auto request : *music) append_music(*session, request);
                break;
            }
            case RM64_PAPA_PAUSE:
            case RM64_PAPA_PAUSE_FORCED: {
                const auto music = session->round.pause(action == RM64_PAPA_PAUSE_FORCED);
                if (!music) return RM64_PAPA_BAD_STATE;
                session->events.clear();
                append_music(*session, *music);
                break;
            }
            case RM64_PAPA_CONTINUE:
                if (!session->round.continue_after_pause()) return RM64_PAPA_BAD_STATE;
                session->events.clear();
                append_continue_sound(*session);
                break;
            case RM64_PAPA_APP_FOREGROUND:
                if (session->round.phase() == PapaSessionPhase::Entering ||
                    session->round.phase() == PapaSessionPhase::Finished) return RM64_PAPA_BAD_STATE;
                if (!session->round.continue_on_foreground()) return RM64_PAPA_OK;
                session->events.clear();
                break;
            case RM64_PAPA_ROLE_INTRO_ARRIVED:
                if (!session->round.role_intro_arrived()) return RM64_PAPA_BAD_STATE;
                session->events.clear();
                break;
            case RM64_PAPA_QUIT:
                if (!session->round.quit()) return RM64_PAPA_BAD_STATE;
                session->events.clear();
                break;
            case RM64_PAPA_REVIVE_ACCEPTED:
            case RM64_PAPA_REVIVE_REJECTED:
                if (!session->round.resolve_revival(action == RM64_PAPA_REVIVE_ACCEPTED)) return RM64_PAPA_BAD_STATE;
                session->events.clear();
                if (action == RM64_PAPA_REVIVE_ACCEPTED) {
                    append_continue_sound(*session);
                    // 0x39569C requests PicReviveEffect after the offer closes and the HUD life is filled.
                    append(*session, RM64_PAPA_EVENT_PAID_REVIVE).value.paid_revival =
                        {session->round.stage_clock_ms(), session->round.result().life()};
                }
                append_result_handoff(*session);
                break;
        }
        session->feedback.count = 0;
        return RM64_PAPA_OK;
    } catch (...) {
        session->faulted = true;
        return RM64_PAPA_INTERNAL;
    }
}

int32_t rm64_papa_saved_offset_get(const rm64_papa_session* session, int32_t* offset_ms) {
    if (!session || !offset_ms) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    *offset_ms = session->round.saved_offset_ms();
    return RM64_PAPA_OK;
}

int32_t rm64_papa_adjust_paused_offset(rm64_papa_session* session, int32_t delta_ms,
                                       rm64_papa_offset_save save, void* context) {
    if (!session || !save) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    try {
        switch (session->round.adjust_paused_offset(delta_ms, save, context)) {
            case PapaOffsetEdit::Applied: return RM64_PAPA_OK;
            case PapaOffsetEdit::NotPaused: return RM64_PAPA_BAD_STATE;
            case PapaOffsetEdit::OutOfRange: return RM64_PAPA_INVALID;
            case PapaOffsetEdit::NotSaved: return RM64_PAPA_OFFSET_NOT_SAVED;
        }
    } catch (...) {
        return RM64_PAPA_INTERNAL;
    }
    return RM64_PAPA_INTERNAL;
}

int32_t rm64_papa_dispatch_inputs(rm64_papa_session* session, const rm64_papa_input* inputs,
                                 uint32_t count, uint32_t* ignored) {
    if (!session || !ignored) return RM64_PAPA_INVALID;
    const auto status = validate_input_batch(*session, inputs, count);
    if (status != RM64_PAPA_OK) return status;
    try {
        session->events.clear();
        session->feedback.count = 0;
        *ignored = dispatch_input_batch(*session, inputs, count);
        return RM64_PAPA_OK;
    } catch (...) {
        session->faulted = true;
        return RM64_PAPA_INTERNAL;
    }
}

int32_t rm64_papa_step(rm64_papa_session* session, const rm64_papa_frame_input* frame,
                      const rm64_papa_input* inputs, uint32_t count, rm64_papa_frame_output* out) {
    if (!session || !frame || !out || frame->delta_ms < 0 ||
        (frame->gates & ~known_gates) != 0 || !std::isfinite(frame->camera_x) || !std::isfinite(frame->camera_y) ||
        !std::isfinite(frame->camera_size) || frame->camera_size <= 0.0) return RM64_PAPA_INVALID;
    const auto status = validate_input_batch(*session, inputs, count);
    if (status != RM64_PAPA_OK) return status;
    if (static_cast<std::int64_t>(session->round.stage_clock_ms()) + frame->delta_ms >
        std::numeric_limits<std::int32_t>::max()) return RM64_PAPA_INVALID;
    try {
        session->events.clear();
        const auto ignored = dispatch_input_batch(*session, inputs, count);
        const auto has = [frame](std::uint32_t gate) { return (frame->gates & gate) != 0; };
        const auto updated = session->round.frame(frame->delta_ms,
            {{frame->camera_x, frame->camera_y}, frame->camera_size},
            {has(RM64_PAPA_GATE_MODAL), has(RM64_PAPA_GATE_NO_MISS_NOTICE), has(RM64_PAPA_GATE_ITEMS),
             has(RM64_PAPA_GATE_ROLE_MASK), has(RM64_PAPA_GATE_COUNTDOWN)}, session->scored, &session->note_cues);
        static_assert(papa_feedback_slot_count == RM64_PAPA_FEEDBACK_MAX);
        session->feedback.count = static_cast<std::uint32_t>(updated.feedback_count);
        for (std::size_t i = 0; i < updated.feedback_count; ++i) {
            const auto& row = updated.feedback[i];
            const auto& fx = row.hit_fx;
            session->feedback.rows[i] = {row.note_id, row.x, row.y, row.raw_grade, row.adjusted_grade,
                row.contact_id.has_value(), row.contact_id.value_or(0), row.combo_before, fx.resource_uid != 0};
            session->hit_fx[i] = {fx.resource_uid, fx.scale, fx.rotation_degrees, fx.repeat_after_ms};
        }
        if (updated.gameplay_updated) {
            session->timeline_clock_ms = session->round.stage_clock_ms();
            session->timeline_pose = session->timeline_cursor.advance(session->chart, session->timeline_clock_ms);
            session->round.refresh_note_link_projections(session->timeline_pose.camera);
        }
        if (updated.begin_role_intro_exit) append(*session, RM64_PAPA_EVENT_ROLE_INTRO_EXIT);
        if (updated.role_revival) {
            append(*session, RM64_PAPA_EVENT_ROLE_REVIVE).value.role_revival =
                {updated.role_revival->stage_clock_ms, updated.role_revival->restored_life};
        }
        if (updated.revive_protection) {
            append(*session, RM64_PAPA_EVENT_REVIVE_PROTECTION).value.revive_protection =
                *updated.revive_protection == PapaReviveProtection::Start ?
                    RM64_PAPA_PROTECTION_START : RM64_PAPA_PROTECTION_END;
        }
        for (const auto& event : updated.demonstration_events) {
            if (const auto* simulated = std::get_if<PapaDemonstrationTouch>(&event)) {
                append(*session, RM64_PAPA_EVENT_DEMO_TOUCH).value.demonstration = {
                    simulated->origin_note_id,
                    {static_cast<std::uint32_t>(touch_codes[static_cast<std::size_t>(simulated->action)]),
                     simulated->contact_id, simulated->point.x, simulated->point.y},
                };
            } else {
                constexpr std::array guide_codes{RM64_PAPA_DEMO_BEFORE_TOUCH, RM64_PAPA_DEMO_FOLLOW,
                                                 RM64_PAPA_DEMO_SLIDE, RM64_PAPA_DEMO_RELEASE};
                const auto& guide = std::get<PapaDemonstrationGuide>(event);
                append(*session, RM64_PAPA_EVENT_DEMO_GUIDE).value.demonstration_guide = {
                    guide.stage_clock_ms, guide.note_id, guide.duration_ms,
                    static_cast<std::uint32_t>(guide_codes[static_cast<std::size_t>(guide.kind)]),
                    guide.use_link_actor, guide.direction, guide.x, guide.y,
                };
            }
        }
        append_note_events(*session);
        if (updated.revive_offer) {
            append(*session, RM64_PAPA_EVENT_REVIVE_OFFER).value.revive_offer =
                {updated.revive_offer->attempt, updated.revive_offer->price};
        }
        if (updated.no_miss_notice) {
            append(*session, RM64_PAPA_EVENT_NO_MISS_NOTICE).value.no_miss_notice =
                *updated.no_miss_notice == PapaNoMissNotice::Show ? RM64_PAPA_NO_MISS_SHOW : RM64_PAPA_NO_MISS_HIDE;
        }
        if (updated.music) append_music(*session, *updated.music);
        if (updated.demonstration_exit_stage) {
            append(*session, RM64_PAPA_EVENT_DEMO_EXIT).value.demonstration_exit_stage =
                *updated.demonstration_exit_stage;
        }
        if (updated.music_after_stop) append_music(*session, *updated.music_after_stop);
        append_result_handoff(*session);
        *out = {
            updated.countdown_picture ? *updated.countdown_picture : -1,
            updated.withdraw_countdown, updated.gameplay_updated, ignored,
            updated.demonstration_exit_stage.value_or(0),
        };
        return RM64_PAPA_OK;
    } catch (...) {
        session->faulted = true;
        return RM64_PAPA_INTERNAL;
    }
}

int32_t rm64_papa_step_chart(rm64_papa_session* session, int32_t delta_ms, uint32_t gates,
                             const rm64_papa_input* inputs, uint32_t count, rm64_papa_frame_output* out) {
    if (!session) return RM64_PAPA_INVALID;
    const auto& camera = session->timeline_pose.camera;
    const rm64_papa_frame_input frame{delta_ms, gates, camera.position.x, camera.position.y, camera.size};
    return rm64_papa_step(session, &frame, inputs, count, out);
}

int32_t rm64_papa_snapshot(const rm64_papa_session* session, rm64_papa_snapshot_data* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    *out = snapshot(*session);
    return RM64_PAPA_OK;
}

int32_t rm64_papa_feedback_get(const rm64_papa_session* session, rm64_papa_feedback_batch* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    out->count = session->feedback.count;
    std::copy_n(session->feedback.rows, out->count, out->rows);
    return RM64_PAPA_OK;
}

int32_t rm64_papa_hit_fx_get(const rm64_papa_session* session, uint32_t feedback_index, rm64_papa_hit_fx* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    if (feedback_index >= session->feedback.count) return RM64_PAPA_INVALID;
    *out = session->hit_fx[feedback_index];
    return RM64_PAPA_OK;
}

int32_t rm64_papa_timing_stats_get(const rm64_papa_session* session, rm64_papa_timing_stats* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto& buckets = session->round.hit_timing_buckets();
    std::copy(buckets.begin(), buckets.end(), out->absolute_offset_hits);
    return RM64_PAPA_OK;
}

int32_t rm64_papa_role_revive_state_get(const rm64_papa_session* session, rm64_papa_role_revive_state* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto state = session->round.role_revive_state();
    *out = {state.elapsed_ms, state.last_revive_ms, state.cooldown_display_seconds, state.enabled};
    return RM64_PAPA_OK;
}

int32_t rm64_papa_pose_snapshot(const rm64_papa_session* session, rm64_papa_pose_data* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto& notes = session->round.notes();
    *out = {PapaNoteRound::note_pose_clock(notes.actor_stage_clock(session->round.stage_clock_ms())),
            static_cast<std::uint32_t>(notes.active_note_count())};
    return RM64_PAPA_OK;
}

int32_t rm64_papa_read_notes(const rm64_papa_session* session, uint32_t first,
                            rm64_papa_note_pose* out, uint32_t capacity, uint32_t* written) {
    if (!session || !written || (capacity != 0 && !out)) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto& round = session->round.notes();
    if (first > round.active_note_count()) return RM64_PAPA_INVALID;
    const auto count = std::min<std::size_t>(capacity, round.active_note_count() - first);
    const auto clock = round.actor_stage_clock(session->round.stage_clock_ms());
    for (std::size_t i = 0; i < count; ++i) {
        const auto view = round.active_note_at(first + i, clock);
        const auto& note = view.note;
        out[i] = {
            note.id, note.show_tick_ms, note.tick_ms, note.tail ? note.tail->end_tick_ms : note.tick_ms,
            static_cast<std::uint32_t>(pose_types[static_cast<std::size_t>(note.kind)]),
            static_cast<std::uint32_t>(actor_states[static_cast<std::size_t>(view.state)]),
            view.segment, view.primary_contact.has_value(), view.primary_contact.value_or(0),
            point(view.pose.center), view.pose.draw, view.pose.approach_scale,
            view.path ? static_cast<std::uint32_t>(view.path->points().size()) : 0,
            cursor(view.clip.head), cursor(view.clip.outer),
            note.draw_arrow, note.draw_link, note.arrow_rotation, note.link_note_id, point(note.link_position),
        };
    }
    *written = static_cast<std::uint32_t>(count);
    return RM64_PAPA_OK;
}

int32_t rm64_papa_path_draw_ranges_at(const rm64_papa_session* session, uint32_t active_index,
                                     rm64_papa_path_draw_ranges* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto& round = session->round.notes();
    if (active_index >= round.active_note_count()) return RM64_PAPA_INVALID;
    const auto view = round.active_note_at(active_index, round.actor_stage_clock(session->round.stage_clock_ms()));
    *out = {};
    out->id = view.note.id;
    if (view.path) {
        const auto ranges = view.path->draw_ranges(view.note, view.clip);
        const bool slide = view.note.kind == MdeNoteKind::LongSlide;
        out->has_path = 1;
        out->body = {ranges.body.first, ranges.body.count};
        out->secondary = {ranges.secondary.first, ranges.secondary.count};
        out->secondary_generated_vertices = slide ? view.path->ribbon().size() : view.path->hold_markers().size();
    }
    return RM64_PAPA_OK;
}

int32_t rm64_papa_long_note_frames_at(const rm64_papa_session* session, uint32_t active_index,
                                     rm64_papa_long_note_frames* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto& round = session->round.notes();
    if (active_index >= round.active_note_count()) return RM64_PAPA_INVALID;
    const auto view = round.active_note_at(active_index, round.actor_stage_clock(session->round.stage_clock_ms()));
    *out = {};
    out->id = view.note.id;
    if (!view.note.tail) return RM64_PAPA_OK;

    // Activation gives both open and held notes the same frames. The draw
    // methods switch the frames when the live note state is closed (2).
    const bool closed = view.state == PapaNoteState::Closed;
    if (view.note.kind == MdeNoteKind::Hold) {
        *out = {view.note.id, 1, {66, closed ? 84u : 0u}, {66, closed ? 81u : 13u},
                {66, closed ? 82u : 5u}, {66, closed ? 86u : 1u}};
    } else {
        *out = {view.note.id, 1, {66, closed ? 84u : 2u}, {67, closed ? 2u : 0u},
                {67, closed ? 3u : 1u}, {66, closed ? 86u : 4u}};
    }
    return RM64_PAPA_OK;
}

int32_t rm64_papa_long_note_layout_at(const rm64_papa_session* session, uint32_t active_index,
                                     rm64_papa_long_note_layout* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto& round = session->round.notes();
    if (active_index >= round.active_note_count()) return RM64_PAPA_INVALID;
    const auto view = round.active_note_at(active_index, round.actor_stage_clock(session->round.stage_clock_ms()));
    *out = {};
    out->id = view.note.id;
    if (!view.path) return RM64_PAPA_OK;
    const auto& timeline = session->timeline_pose;
    const auto layout = project_papa_long_note(view.note.position, view.clip.head.position, view.clip.outer.position,
                                             timeline.camera, timeline.beat_scale, view.pose.draw);
    const auto placement = [](PapaSpritePlacement part) {
        return rm64_papa_sprite_placement{part.x, part.y, part.scale};
    };
    *out = {view.note.id, 1, layout.head_alpha, placement(layout.head), placement(layout.body),
            placement(layout.outer_marker)};
    return RM64_PAPA_OK;
}

int32_t rm64_papa_short_note_layout_at(const rm64_papa_session* session, uint32_t active_index,
                                      rm64_papa_short_note_layout* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto& round = session->round.notes();
    if (active_index >= round.active_note_count()) return RM64_PAPA_INVALID;
    const auto view = round.active_note_at(active_index, round.actor_stage_clock(session->round.stage_clock_ms()));
    *out = {};
    out->id = view.note.id;
    if (view.note.tail) return RM64_PAPA_OK;
    const auto& timeline = session->timeline_pose;
    const auto layout = project_papa_short_note(view.note, view.pose, timeline.camera, timeline.beat_scale);
    const auto placement = [](PapaSpritePlacement part) {
        return rm64_papa_sprite_placement{part.x, part.y, part.scale};
    };
    *out = {view.note.id, 1, layout.alpha, layout.arrow_visible,
            {66, layout.head_frame}, {66, layout.approach_frame}, {66, 16},
            placement(layout.head), placement(layout.approach), placement(layout.chart_arrow),
            layout.rotation_degrees, layout.arrow_rotation_degrees};
    return RM64_PAPA_OK;
}

int32_t rm64_papa_read_note_overlays(const rm64_papa_session* session, uint32_t first,
                                    rm64_papa_note_overlays* out, uint32_t capacity, uint32_t* written) {
    if (!session || !written || (capacity != 0 && !out)) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto& round = session->round.notes();
    if (first > round.active_note_count()) return RM64_PAPA_INVALID;
    const auto count = std::min<std::size_t>(capacity, round.active_note_count() - first);
    const auto clock = round.actor_stage_clock(session->round.stage_clock_ms());
    for (std::size_t i = 0; i < count; ++i) {
        const auto view = round.active_note_at(first + i, clock);
        auto& row = out[i];
        row = {};
        row.id = view.note.id;
        row.cue_factor = view.pose.cue_factor;
        if (!view.link_mesh) continue;
        const auto projection = view.frozen_link_projection ? *view.frozen_link_projection
            : project_papa_note_link(*view.link_mesh, session->timeline_pose.camera, view.pose.draw);
        row.has_link = 1;
        row.link_alpha = projection.alpha;
        row.link_anchor_x = projection.x;
        row.link_anchor_y = projection.y;
        row.link_scale = projection.scale;
        for (std::size_t vertex = 0; vertex < view.link_mesh->offsets.size(); ++vertex) {
            row.link_offsets[vertex] = point(view.link_mesh->offsets[vertex]);
        }
    }
    *written = static_cast<std::uint32_t>(count);
    return RM64_PAPA_OK;
}

int32_t rm64_papa_read_contacts(const rm64_papa_session* session, uint32_t first,
                               rm64_papa_contact_state* out, uint32_t capacity, uint32_t* written) {
    if (!session || !written || (capacity != 0 && !out)) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto& round = session->round.notes();
    if (first > round.contact_count()) return RM64_PAPA_INVALID;
    const auto count = std::min<std::size_t>(capacity, round.contact_count() - first);
    for (std::size_t i = 0; i < count; ++i) {
        const auto view = round.contact_at(first + i);
        out[i] = {view.id, view.active, view.matched_note.has_value(), view.matched_note.value_or(0),
                  view.down_clock_ms, view.last_match_clock_ms,
                  view.point.x, view.point.y, view.last_match_point.x, view.last_match_point.y};
    }
    *written = static_cast<std::uint32_t>(count);
    return RM64_PAPA_OK;
}

int32_t rm64_papa_contact_markers_get(const rm64_papa_session* session, rm64_papa_contact_markers* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    *out = {};
    const auto phase = session->round.phase();
    if (phase == PapaSessionPhase::Entering || phase == PapaSessionPhase::Finished) return RM64_PAPA_OK;

    // 0x39EB98 clears the four actors, then indexes surviving touch records
    // by their unsigned ID. Match eligibility is irrelevant to this display.
    const auto& round = session->round.notes();
    for (std::size_t i = 0; i < round.contact_count(); ++i) {
        const auto view = round.contact_at(i);
        if (view.id >= RM64_PAPA_CONTACT_MARKER_COUNT) continue;
        out->visible_mask |= 1u << view.id;
        out->slots[view.id] = {view.point.x, view.point.y};
    }
    return RM64_PAPA_OK;
}

int32_t rm64_papa_read_path(const rm64_papa_session* session, int32_t note_id, uint32_t first,
                           rm64_papa_point* out, uint32_t capacity, uint32_t* written) {
    if (!session || !written || (capacity != 0 && !out)) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto* path = session->round.notes().active_path(note_id);
    if (!path || first > path->points().size()) return RM64_PAPA_INVALID;
    const auto& points = path->points();
    const auto count = std::min<std::size_t>(capacity, points.size() - first);
    for (std::size_t i = 0; i < count; ++i) out[i] = point(points[first + i]);
    *written = static_cast<std::uint32_t>(count);
    return RM64_PAPA_OK;
}

int32_t rm64_papa_read_ribbon(const rm64_papa_session* session, int32_t note_id, uint32_t first,
                             rm64_papa_ribbon_vertex* out, uint32_t capacity, uint32_t* written) {
    return read_path_vertices(session, note_id, first, out, capacity, written, PathMesh::Ribbon);
}

int32_t rm64_papa_read_slide_overlay(const rm64_papa_session* session, int32_t note_id, uint32_t first,
                                    rm64_papa_ribbon_vertex* out, uint32_t capacity, uint32_t* written) {
    return read_path_vertices(session, note_id, first, out, capacity, written, PathMesh::SlideOverlay);
}

int32_t rm64_papa_read_hold_markers(const rm64_papa_session* session, int32_t note_id, uint32_t first,
                                   rm64_papa_ribbon_vertex* out, uint32_t capacity, uint32_t* written,
                                   rm64_papa_point* origin) {
    return read_path_vertices(session, note_id, first, out, capacity, written, PathMesh::HoldMarkers, origin);
}

int32_t rm64_papa_read_events(const rm64_papa_session* session, uint64_t after_sequence,
                             rm64_papa_event* out, uint32_t capacity, uint32_t* written) {
    if (!session || !written || (capacity != 0 && !out) ||
        after_sequence > session->latest_sequence) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto before_batch = session->latest_sequence - session->events.size();
    if (after_sequence < before_batch) return RM64_PAPA_EVENTS_EXPIRED;
    const auto begin = static_cast<std::size_t>(after_sequence - before_batch);
    const auto count = std::min<std::size_t>(capacity, session->events.size() - begin);
    if (count != 0) std::copy_n(session->events.begin() + begin, count, out);
    *written = static_cast<std::uint32_t>(count);
    return RM64_PAPA_OK;
}

int32_t rm64_papa_result_get(const rm64_papa_session* session, rm64_papa_result* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto& result = session->round.result().frozen();
    if (!result) return RM64_PAPA_NO_RESULT;
    *out = {};
    out->terminal = snapshot(*session);
    out->outcome = static_cast<std::uint32_t>(result->outcome);
    out->record_score = result->record_score;
    if (result->rollup) {
        const auto& rollup = *result->rollup;
        out->has_natural_summary = result->outcome == RM64_PAPA_184_COMPLETED;
        out->finalized_score = rollup.summary.finalized_score;
        out->chart_hit_ratio = rollup.chart_hit_ratio;
        out->combo_ratio = rollup.combo_ratio;
        out->all_amazing_or_perfect = rollup.all_amazing_or_perfect;
    }
    return RM64_PAPA_OK;
}

int32_t rm64_papa_role_feedback_get(const rm64_papa_session* session, rm64_papa_role_feedback* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto feedback = session->round.role_feedback();
    *out = {feedback.perfect_added, feedback.miss_reduced};
    return RM64_PAPA_OK;
}

int32_t rm64_papa_role_charges_get(const rm64_papa_session* session, rm64_papa_role_charges* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto charges = session->round.role_charges();
    *out = {charges.property_8, charges.property_13, charges.property_17,
            charges.property_9, charges.property_10};
    return RM64_PAPA_OK;
}

int32_t rm64_papa_role_result_tips_get(const rm64_papa_session* session, rm64_papa_role_result_tips* out) {
    if (!session || !out) return RM64_PAPA_INVALID;
    if (session->faulted) return RM64_PAPA_INTERNAL;
    const auto& result = session->round.result().frozen();
    if (!result || result->outcome != RM64_PAPA_184_COMPLETED) return RM64_PAPA_NO_RESULT;
    *out = {};
    const auto feedback = session->round.role_feedback();
    const auto perfect = static_cast<std::int32_t>(feedback.perfect_added);
    const auto miss = static_cast<std::int32_t>(feedback.miss_reduced);
    if (perfect > 0) out->rows[out->count++] = {9, 2, 868, perfect};
    if (miss > 0) out->rows[out->count++] = {8, 3, 869, miss};
    if (const auto score = session->round.role_score_tip()) out->rows[out->count++] = {18, 2, 847, *score};
    return RM64_PAPA_OK;
}
