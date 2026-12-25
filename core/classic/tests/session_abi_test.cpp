#include "rm64/classic_session_abi.h"

#include <array>
#include <cstdint>
#include <initializer_list>
#include <iostream>
#include <limits>
#include <stdexcept>
#include <vector>

namespace {

void expect(bool condition, const char* message) {
    if (!condition) throw std::runtime_error(message);
}

void ok(rm64_classic_status status, const char* message) {
    expect(status == RM64_CLASSIC_OK, message);
}

struct Row {
    std::uint32_t flag;
    std::uint32_t ms;
    std::uint32_t lane;
    std::uint32_t param;
};

void write(std::vector<std::uint8_t>& bytes, std::size_t offset,
           std::uint64_t value, std::size_t count) {
    for (std::size_t i = 0; i < count; ++i)
        bytes[offset + i] = static_cast<std::uint8_t>(value >> (8 * i));
}

template <typename Rows>
std::vector<std::uint8_t> imd_rows(const Rows& rows, std::uint32_t duration_ms) {
    std::vector<std::uint8_t> bytes(38 + 11 * rows.size());
    write(bytes, 0, duration_ms, 4);
    write(bytes, 4, 2, 4);
    write(bytes, 12, UINT64_C(0x405e000000000000), 8); // 120 BPM, quarter = 125 ms.
    // The original quarter lookup needs a strictly later tempo row for Holds.
    write(bytes, 20, duration_ms + 1000, 4);
    write(bytes, 24, UINT64_C(0x405e000000000000), 8);
    write(bytes, 32, 0x0303, 2);
    write(bytes, 34, rows.size(), 4);
    std::size_t offset = 38;
    for (const auto& row : rows) {
        write(bytes, offset, row.flag, 2);
        write(bytes, offset + 2, row.ms, 4);
        write(bytes, offset + 6, row.lane, 1);
        write(bytes, offset + 7, row.param, 4);
        offset += 11;
    }
    return bytes;
}

std::vector<std::uint8_t> imd(std::initializer_list<Row> rows, std::uint32_t duration_ms = 3000) {
    return imd_rows(rows, duration_ms);
}

rm64_classic_round_config config(std::uint32_t keys = 4) {
    // The serialized test caller supplies a fresh identity for each prepare.
    static std::uint64_t round_id = 100;
    return {++round_id, 0, keys, RM64_CLASSIC_EASY, 0, RM64_CLASSIC_ST_OFF, 0, 0};
}

class Session {
public:
    explicit Session(const std::vector<std::uint8_t>& bytes, std::uint32_t keys = 4, std::uint32_t role = 0,
                     std::uint32_t super_time = RM64_CLASSIC_ST_OFF, bool practice = false,
                     std::uint32_t item_id = 0) {
        auto selected = config(keys);
        selected.role_id = role;
        selected.super_time_mode = super_time;
        selected.practice = practice;
        rm64_classic_prepare_error error{};
        if (item_id == 0) {
            ok(rm64_classic_prepare(&selected, bytes.data(), bytes.size(), &handle, &error), "prepare");
        } else {
            ok(rm64_classic_prepare_with_item(&selected, bytes.data(), bytes.size(), item_id, &handle, &error),
               "prepare with item");
        }
        expect(handle != nullptr, "prepare must return a handle");
        const auto value = snapshot();
        expect(value.context.round_id == selected.round_id && value.context.timeline_generation == 1,
               "prepare identity/generation");
        expect(value.phase == RM64_CLASSIC_PREPARED && value.chart_us == 0,
               "prepare phase/zero clock");
    }
    ~Session() { rm64_classic_close(handle); }
    Session(const Session&) = delete;
    Session& operator=(const Session&) = delete;

    rm64_classic_snapshot snapshot() const {
        rm64_classic_snapshot value{};
        ok(rm64_classic_get_snapshot(handle, &value), "snapshot");
        return value;
    }
    rm64_classic_context context() const { return snapshot().context; }
    void start(std::int64_t host_us = 0) {
        ok(rm64_classic_start(handle, context(), host_us), "start");
        expect(snapshot().phase == RM64_CLASSIC_PLAYING && snapshot().chart_us == 0,
               "start must play at zero");
    }
    void advance(std::int64_t at) {
        ok(rm64_classic_advance(handle, context(), at), "advance");
    }
    void inputs(std::initializer_list<rm64_classic_input> edges) {
        ok(rm64_classic_submit_inputs(handle, context(), edges.begin(),
                                    static_cast<std::uint32_t>(edges.size())), "submit inputs");
    }
    rm64_classic_result result() const {
        rm64_classic_result value{};
        ok(rm64_classic_get_result(handle, &value), "terminal result");
        return value;
    }
    void not_ready() const {
        rm64_classic_result value{};
        expect(rm64_classic_get_result(handle, &value) == RM64_CLASSIC_NOT_READY,
               "result must be NOT_READY before terminal");
    }

    rm64_classic_session* handle = nullptr;
};

bool same_stats(const rm64_classic_stats& a, const rm64_classic_stats& b) {
    for (std::size_t i = 0; i < 6; ++i) if (a.grades[i] != b.grades[i]) return false;
    return a.score == b.score && a.life == b.life && a.maximum_score == b.maximum_score &&
           a.combo == b.combo && a.max_combo == b.max_combo && a.quota == b.quota &&
           a.max_life == b.max_life;
}

// Compare public fields, never ABI padding bytes.
bool same_snapshot(const rm64_classic_snapshot& a, const rm64_classic_snapshot& b) {
    return a.context.round_id == b.context.round_id &&
           a.context.timeline_generation == b.context.timeline_generation &&
           a.chart_us == b.chart_us && a.duration_us == b.duration_us &&
           a.final_note_end_us == b.final_note_end_us && a.latest_event == b.latest_event &&
           a.super_time_remaining_us == b.super_time_remaining_us && same_stats(a.stats, b.stats) &&
           a.phase == b.phase && a.ending == b.ending && a.note_count == b.note_count &&
           a.failure_reason == b.failure_reason && a.role_id == b.role_id && a.role_level == b.role_level &&
           a.miss_to_great == b.miss_to_great && a.grade_protection == b.grade_protection &&
           a.hold_repairs == b.hold_repairs && a.super_time_mode == b.super_time_mode &&
           a.super_time_charge == b.super_time_charge && a.super_time_target == b.super_time_target &&
           a.super_time_ready == b.super_time_ready && a.super_time_starts == b.super_time_starts &&
           a.super_time_protections == b.super_time_protections && a.keys == b.keys && a.difficulty == b.difficulty &&
           a.host_us == b.host_us && a.segment_start_us == b.segment_start_us && a.event_floor == b.event_floor &&
           a.rate == b.rate && a.practice == b.practice;
}

bool same_result_stats(const rm64_classic_result_stats& a, const rm64_classic_result_stats& b) {
    return same_stats(a.stats, b.stats) && a.accuracy == b.accuracy &&
           a.quality_ratio == b.quality_ratio && a.quality == b.quality && a.rating == b.rating;
}

bool same_result(const rm64_classic_result& a, const rm64_classic_result& b) {
    return a.context.round_id == b.context.round_id &&
           a.context.timeline_generation == b.context.timeline_generation && a.chart_us == b.chart_us &&
           a.score_adjustment == b.score_adjustment && same_result_stats(a.base, b.base) &&
           same_result_stats(a.final, b.final) && a.outcome == b.outcome &&
           a.failure_reason == b.failure_reason && a.eligible_for_local_record == b.eligible_for_local_record &&
           a.adjustment_rule == b.adjustment_rule && a.keys == b.keys && a.difficulty == b.difficulty &&
           a.role_id == b.role_id && a.role_level == b.role_level;
}

void frozen(Session& session) {
    const auto result = session.result();
    const auto before = session.snapshot();
    const auto context = before.context;
    const rm64_classic_input edge{before.chart_us, 77, 0, RM64_CLASSIC_DOWN};
    // First accepted terminal wins: later commands cannot replace or amend it.
    expect(rm64_classic_start(session.handle, context, 0) == RM64_CLASSIC_INVALID_STATE, "terminal start");
    expect(rm64_classic_submit_inputs(session.handle, context, &edge, 1) == RM64_CLASSIC_INVALID_STATE,
           "terminal input");
    expect(rm64_classic_advance(session.handle, context, before.chart_us + 1000) == RM64_CLASSIC_INVALID_STATE,
           "terminal advance");
    expect(rm64_classic_pause(session.handle, context, before.host_us) == RM64_CLASSIC_INVALID_STATE, "terminal pause");
    expect(rm64_classic_resume(session.handle, context, before.host_us) == RM64_CLASSIC_INVALID_STATE, "terminal resume");
    expect(rm64_classic_request_super_time(session.handle, context) == RM64_CLASSIC_INVALID_STATE,
           "terminal SuperTime");
    expect(rm64_classic_acknowledge_full_combo(session.handle, context) == RM64_CLASSIC_INVALID_STATE,
           "terminal acknowledgement");
    expect(rm64_classic_quit(session.handle, context) == RM64_CLASSIC_INVALID_STATE, "terminal quit");
    expect(rm64_classic_fail(session.handle, context, RM64_CLASSIC_FAILURE_MEDIA) == RM64_CLASSIC_INVALID_STATE,
           "terminal failure");
    expect(same_snapshot(before, session.snapshot()), "terminal commands mutated snapshot");
    expect(same_result(result, session.result()) && same_result(result, session.result()),
           "terminal result must be immutable on repeated reads");
}

void preparation_and_notes() {
    expect(rm64_classic_abi_version() == 3, "ABI version must be 3");
    for (const auto keys : {4u, 5u, 6u}) {
        // Source order deliberately differs from chronological order.
        Session session(imd({{0, 1500, keys - 1, 0}, {0, 1000, 0, 0}}), keys);
        session.not_ready();
        const auto before = session.snapshot();
        expect(before.note_count == 2 && before.duration_us == 3000000 &&
               before.final_note_end_us == 1775000 && before.stats.quota == 2,
               "prepared chart metadata");
        const rm64_classic_input premature{1000000, 1, 0, RM64_CLASSIC_DOWN};
        expect(rm64_classic_advance(session.handle, session.context(), 1000000) == RM64_CLASSIC_INVALID_STATE,
               "prepared frame rejected");
        expect(rm64_classic_submit_inputs(session.handle, session.context(), &premature, 1) ==
                   RM64_CLASSIC_INVALID_STATE, "prepared input rejected");
        expect(rm64_classic_resume(session.handle, session.context(), 0) == RM64_CLASSIC_INVALID_STATE,
               "prepared resume rejected");
        expect(same_snapshot(before, session.snapshot()), "prepared invalid command mutated round");
        std::array<rm64_classic_note, 2> notes{};
        std::uint32_t written = 99;
        ok(rm64_classic_read_notes(session.handle, 0, notes.data(), 1, &written), "notes first page");
        expect(written == 1 && notes[0].note_id == 0 && notes[0].chart_us == 1500000 &&
               notes[0].lane == static_cast<int>(keys - 1) && notes[0].kind == RM64_CLASSIC_TAP &&
               notes[0].chain == RM64_CLASSIC_SINGLE && notes[0].state == RM64_CLASSIC_WAITING &&
               notes[0].previous == UINT32_MAX && notes[0].next == UINT32_MAX,
               "note index is source index, with absent-link sentinels");
        ok(rm64_classic_read_notes(session.handle, 1, notes.data(), 2, &written), "notes second page");
        expect(written == 1 && notes[0].note_id == 1 && notes[0].chart_us == 1000000,
               "notes first index and short page");
        ok(rm64_classic_read_notes(session.handle, 2, notes.data(), 2, &written), "notes EOF");
        expect(written == 0, "notes EOF count");
        ok(rm64_classic_read_notes(session.handle, 0, nullptr, 0, &written), "notes zero capacity");
        expect(written == 0 && same_snapshot(before, session.snapshot()), "notes reads mutated state");
        session.start();
        session.not_ready();
        const auto playing = session.snapshot();
        expect(rm64_classic_start(session.handle, session.context(), 0) == RM64_CLASSIC_INVALID_STATE,
               "second start must not reset a round");
        expect(same_snapshot(playing, session.snapshot()), "second start mutated round");
    }

    auto selected = config();
    rm64_classic_session* output = nullptr;
    rm64_classic_prepare_error error{};
    const std::array<std::uint8_t, 3> truncated{{0, 0, 0}};
    expect(rm64_classic_prepare(&selected, truncated.data(), truncated.size(), &output, &error) ==
               RM64_CLASSIC_INVALID_IMD, "truncated IMD status");
    expect(output == nullptr && error.status == RM64_CLASSIC_INVALID_IMD && error.imd_error != 0 &&
               error.byte_offset == truncated.size(), "truncated IMD error details/no handle");
    const auto bytes = imd({{0, 1000, 0, 0}});
    selected.keys = 7;
    expect(rm64_classic_prepare(&selected, bytes.data(), bytes.size(), &output, &error) ==
               RM64_CLASSIC_INVALID_ARGUMENT && output == nullptr, "invalid key selection");
}

void natural_miss_completion() {
    Session session(imd({{0, 1000, 0, 0}, {0, 1100, 1, 0}}));
    session.start();
    session.advance(1500000);
    const auto missed = session.snapshot();
    expect(missed.stats.grades[5] == 2 && missed.phase == RM64_CLASSIC_PLAYING &&
               missed.ending == RM64_CLASSIC_ENDING_NONE, "Miss must not trigger full-combo ending");
    session.not_ready();
    session.advance(2999999);
    session.not_ready();
    session.advance(3000000);
    expect(session.snapshot().phase == RM64_CLASSIC_COMPLETED, "Miss completes at duration boundary");
    const auto result = session.result();
    expect(result.outcome == RM64_CLASSIC_OUTCOME_COMPLETE && result.chart_us == 3000000 &&
               result.eligible_for_local_record == 1 && result.failure_reason == 0 &&
               result.base.stats.grades[5] == 2 && result.base.accuracy == 0.0f &&
               same_result_stats(result.base, result.final) && result.score_adjustment == 0 &&
               result.adjustment_rule == 0, "natural Miss result/base/final");
    frozen(session);
}

void duration_before_final_note_end() {
    const auto bytes = imd({{0, 1000, 0, 0}, {0, 2100, 1, 0}}, 2150);
    Session missed(bytes);
    missed.start();
    missed.advance(1500000);
    missed.advance(2150000);
    expect(missed.snapshot().final_note_end_us == 2375000 && missed.result().chart_us == 2150000 &&
               missed.result().final.stats.grades[5] == 1,
           "original Miss path completes at duration before final note end");

    Session full_combo(bytes);
    full_combo.start();
    full_combo.inputs({{1000000, 1, 0, RM64_CLASSIC_DOWN}});
    full_combo.advance(1000000);
    full_combo.inputs({{1000000, 1, 0, RM64_CLASSIC_UP}, {2100000, 2, 1, RM64_CLASSIC_DOWN}});
    full_combo.advance(2100000);
    full_combo.advance(2150000);
    expect(full_combo.snapshot().ending == RM64_CLASSIC_ENDING_NONE, "duration must not start FC early");
    full_combo.not_ready();
    full_combo.advance(2375000);
    expect(full_combo.snapshot().ending == RM64_CLASSIC_ENDING_PENDING, "final note end starts FC");
    full_combo.not_ready();
    ok(rm64_classic_acknowledge_full_combo(full_combo.handle, full_combo.context()), "late FC ack");
    expect(full_combo.result().chart_us == 2375000 && full_combo.result().final.stats.grades[0] == 2,
           "FC completes at final note end after acknowledgement when duration already elapsed");
}

void frozen_role_contributions() {
    const auto bytes = imd({{0, 500, 0, 0}, {0, 1500, 1, 0}});
    Session session(bytes, 4, 1003);
    std::uint32_t perfect = 0, miss = 0;
    expect(rm64_classic_get_result_role_contributions(session.handle, &perfect, &miss) == RM64_CLASSIC_NOT_READY,
        "role contributions are published with a frozen result");
    session.start();
    session.advance(2000000);
    ok(rm64_classic_acknowledge_full_combo(session.handle, session.context()), "ack role-protected full combo");
    session.advance(3000000);
    expect(session.result().role_id == 1003, "the contribution belongs to the frozen role");
    ok(rm64_classic_get_result_role_contributions(session.handle, &perfect, &miss), "get frozen role contribution");
    expect(perfect == 2 && miss == 2, "each Miss converted to Perfect contributes to both counters");
}

void full_combo_completion() {
    for (const auto keys : {4u, 5u, 6u}) {
        Session session(imd({{0, 1000, 0, 0}, {0, 2000, keys - 1, 0}}), keys);
        session.start();
        const auto before = session.snapshot();
        expect(rm64_classic_acknowledge_full_combo(session.handle, session.context()) ==
                   RM64_CLASSIC_INVALID_STATE, "early full-combo acknowledgement");
        expect(same_snapshot(before, session.snapshot()), "early acknowledgement mutated state");
        session.inputs({{1000000, 1, 0, RM64_CLASSIC_DOWN}});
        session.advance(1000000);
        session.inputs({{1000000, 1, 0, RM64_CLASSIC_UP}});
        // An early P0 consumes the final note before its actual chart end.
        session.inputs({{1999000, 2, static_cast<int>(keys - 1), RM64_CLASSIC_DOWN}});
        session.advance(1999000);
        expect(session.snapshot().stats.combo == 2, "early final Tap must already be judged");
        session.advance(2274999);
        expect(session.snapshot().ending == RM64_CLASSIC_ENDING_NONE, "ending before final note end");
        session.not_ready();
        session.advance(2275000);
        const auto pending = session.snapshot();
        expect(pending.stats.grades[0] == 2 && pending.stats.grades[5] == 0 && pending.stats.combo == 2 &&
                   pending.ending == RM64_CLASSIC_ENDING_PENDING && pending.phase == RM64_CLASSIC_PLAYING,
                   "full combo starts ending at final note end");
        session.not_ready();
        session.advance(3000000);
        expect(session.snapshot().ending == RM64_CLASSIC_ENDING_PENDING, "duration must not bypass FC ack");
        session.not_ready();
        ok(rm64_classic_acknowledge_full_combo(session.handle, session.context()), "full-combo ack");
        const auto completed = session.snapshot();
        const auto result = session.result();
        expect(completed.phase == RM64_CLASSIC_COMPLETED &&
                   completed.ending == RM64_CLASSIC_ENDING_ACKNOWLEDGED &&
                   result.outcome == RM64_CLASSIC_OUTCOME_COMPLETE && result.eligible_for_local_record == 1 &&
                   result.base.stats.score == 400 && result.base.stats.maximum_score == 400 &&
                   result.base.accuracy == 1.0f && same_result_stats(result.base, result.final),
                   "acknowledged full-combo result");
        frozen(session);
    }
}

void pause_clears_contacts() {
    Session session(imd({{2, 1000, 0, 500}, {0, 1125, 1, 0}}));
    session.start();
    session.inputs({{1000000, 9, 0, RM64_CLASSIC_DOWN}});
    session.advance(1000000);
    const auto playing = session.snapshot();
    expect(playing.stats.grades[0] == 1, "hold head judged before pause");
    ok(rm64_classic_pause(session.handle, session.context(), 1000000), "pause held contact");
    const auto paused = session.snapshot();
    expect(paused.phase == RM64_CLASSIC_PAUSED && paused.chart_us == playing.chart_us &&
               same_stats(paused.stats, playing.stats) && paused.latest_event == playing.latest_event,
               "pause must clear contacts without scoring/release events");
    session.not_ready();
    const rm64_classic_input edge{1125000, 9, 0, RM64_CLASSIC_DOWN};
    expect(rm64_classic_advance(session.handle, session.context(), 2500000) == RM64_CLASSIC_INVALID_STATE,
           "paused frame rejected");
    expect(rm64_classic_submit_inputs(session.handle, session.context(), &edge, 1) ==
               RM64_CLASSIC_INVALID_STATE, "paused input rejected");
    expect(same_snapshot(paused, session.snapshot()), "paused clock/statistics must freeze");
    ok(rm64_classic_resume(session.handle, session.context(), 1000000), "resume");
    expect(session.snapshot().chart_us == playing.chart_us && same_stats(session.snapshot().stats, playing.stats),
           "resume must preserve chart clock/statistics");
    session.advance(1125000);
    expect(same_stats(playing.stats, session.snapshot().stats) &&
               playing.latest_event == session.snapshot().latest_event,
               "cleared contact must not score next Hold subdivision after resume");
    session.inputs({{1125000, 9, 1, RM64_CLASSIC_DOWN}});
    session.advance(1125000);
    expect(session.snapshot().latest_event > playing.latest_event && session.snapshot().stats.grades[0] == 2,
           "fresh DOWN with reused contact ID must be admitted after resume");
}

void visible_note_window_and_consumption() {
    Session chart(imd({{0, 1400, 0, 0}, {2, 200, 0, 1200}, {0, 1200, 1, 0}, {0, 1100, 2, 0}}));
    uint32_t cursor = 0, count = 0;
    rm64_classic_note note{};
    const auto next = [&](uint32_t id) {
        ok(rm64_classic_read_visible_notes(chart.handle, 1150000, 1400000, &cursor, &note, 1, &count), "render window");
        expect(count == 1 && note.note_id == id, "visible notes retain spanning and unsorted source entries");
    };
    next(1);
    next(2);
    next(0);
    ok(rm64_classic_read_visible_notes(chart.handle, 1150000, 1400000, &cursor, &note, 1, &count), "window end");
    expect(count == 0, "visible window reaches end without repeat");

    Session role(imd({{0, 1000, 0, 0}, {0, 1500, 1, 0}}), 4, 1003);
    role.start();
    role.inputs({{1000000, 1, 0, RM64_CLASSIC_DOWN}});
    role.advance(1000000);
    uint32_t mask = ~0u;
    ok(rm64_classic_get_event_skill_mask(role.handle, role.context(), 1, &mask), "read normal hit consumption");
    expect(mask == 0, "normal hit has no skill flash");
    role.advance(1800000);
    ok(rm64_classic_get_event_skill_mask(role.handle, role.context(), 2, &mask), "read double rescue consumption");
    expect(mask == ((1u << 8) | (1u << 9)), "Miss converted twice flashes both actual skill slots");
}

void interleaved_gestures() {
    const auto bytes = imd({{0x62, 1000, 0, 250}, {0x62, 1100, 3, 250}, {0, 1150, 1, 0},
                            {0xa1, 1250, 0, 1}, {0xa1, 1350, 3, UINT32_MAX}});
    Session session(bytes, 4, 0, RM64_CLASSIC_ST_OFF, true);
    session.start();
    std::array<rm64_classic_note, 5> notes{};
    std::uint32_t count = 0;
    ok(rm64_classic_read_notes(session.handle, 0, notes.data(), 5, &count), "interleaved links");
    expect(count == 5 && notes[0].next == 3 && notes[3].previous == 0 && notes[1].next == 4 &&
           notes[4].previous == 1 && notes[2].next == UINT32_MAX && notes[2].previous == UINT32_MAX,
           "each hold owns its own turn");
    ok(rm64_classic_seek(session.handle, session.context(), 0, 1100000), "practice between heads");
    ok(rm64_classic_read_notes(session.handle, 0, notes.data(), 5, &count), "interleaved practice");
    expect(session.snapshot().stats.quota == 5 && notes[0].state == RM64_CLASSIC_FINISHED &&
           notes[3].state == RM64_CLASSIC_FINISHED && notes[1].state == RM64_CLASSIC_WAITING &&
           notes[2].state == RM64_CLASSIC_WAITING && notes[4].state == RM64_CLASSIC_WAITING,
           "practice keeps exactly the second gesture and tap");
}

void hold_at_final_tempo() {
    auto bytes = imd({{2, 1000, 0, 500}, {2, 1100, 1, 250}});
    write(bytes, 20, 1000, 4);
    write(bytes, 24, UINT64_C(0x404e000000000000), 8); // 60 BPM, 250 ms subdivision
    Session session(bytes);
    session.start();
    expect(session.snapshot().stats.quota == 5, "last declared tempo determines both Holds");
    session.inputs({{1000000, 0, 0, RM64_CLASSIC_DOWN}});
    session.advance(1000000);
    session.advance(1260000);
    expect(session.snapshot().stats.grades[0] == 2, "last row supplies playable Hold ticks");
}

void hold_before_first_tempo() {
    auto bytes = imd({{0, 355, 0, 0}, {2, 355, 3, 500}});
    write(bytes, 8, 356, 4);
    Session session(bytes);
    session.start();
    expect(session.snapshot().stats.quota == 6, "opening tempo counts the complete Hold");
    session.inputs({{355000, 9, 3, RM64_CLASSIC_DOWN}});
    session.advance(355000);
    expect(session.snapshot().stats.grades[0] == 1, "Hold is still judged at its authored head");
    session.advance(520000);
    expect(session.snapshot().stats.grades[0] > 1, "opening BPM supplies the Hold subdivision");
}

void pause_regrips_holds() {
    for (const auto keys : {4u, 5u, 6u}) {
        for (const auto role : {0u, 1017u}) {
            Session session(imd({{2, 1000, 0, 800}, {2, 1000, 1, 800}, {0, 2400, 2, 0}}), keys, role);
            session.start();
            session.inputs({{1000000, 1, 0, RM64_CLASSIC_DOWN}, {1000000, 2, 1, RM64_CLASSIC_DOWN}});
            session.advance(1100000);
            const auto before = session.snapshot();
            ok(rm64_classic_pause_with_holds(session.handle, before.context, 1100000), "pause preserves Hold");
            rm64_classic_hold_effects effects{};
            ok(rm64_classic_get_hold_effects(session.handle, &effects), "paused Hold effects");
            expect(effects.count == 2 && same_stats(before.stats, session.snapshot().stats),
                   "pause preserves both active holds at the same score");
            const rm64_classic_input regrips[]{
                {4100000, 11, 0, RM64_CLASSIC_DOWN}, {4100000, 12, 2, RM64_CLASSIC_DOWN}};
            ok(rm64_classic_resume_with_holds(session.handle, before.context, 4100000, regrips, 2), "resume held lane");
            const auto resumed = session.snapshot();
            expect(resumed.chart_us == before.chart_us && resumed.latest_event == before.latest_event + 1,
                   "resume breaks only the unclaimed Hold exactly once at frozen time");
            expect(role == 1017 ? resumed.hold_repairs + 1 == before.hold_repairs :
                   resumed.stats.grades[5] == before.stats.grades[5] + 1, "ordinary release or role repair");
            ok(rm64_classic_get_hold_effects(session.handle, &effects), "resumed Hold effects");
            expect(effects.count == 1 && effects.effects[0].lane == 0, "retains exact lane with the new contact");
            session.advance(4350000);
            expect(session.snapshot().latest_event > resumed.latest_event, "rebound Hold continues to judge");
            session.inputs({{4350001, 11, 0, RM64_CLASSIC_UP}});
            session.advance(4350001);
            ok(rm64_classic_get_hold_effects(session.handle, &effects), "released rebound Hold");
            expect(effects.count == 0, "new pointer ID releases the original chain");
        }
    }
}

void tap_hit_visibility_and_same_stamp_input() {
    auto hidden = [](const Session& session, std::uint32_t id) {
        std::uint32_t flag = 0;
        ok(rm64_classic_get_tap_hit_hidden(session.handle, id, &flag), "read Tap hit visibility");
        return flag != 0;
    };
    for (const auto keys : {4u, 5u, 6u}) {
        Session session(imd({{0, 1000, 0, 0}, {0, 1000, 0, 0}, {0, 1100, 1, 0}, {0, 2000, 2, 0}}), keys);
        session.start();
        expect(!hidden(session, 0), "unplayed Tap is visible");
        session.inputs({{1000000, 12, 0, RM64_CLASSIC_DOWN}, {1000000, 13, 0, RM64_CLASSIC_DOWN},
                        {1000000, 13, 0, RM64_CLASSIC_UP}});
        session.advance(1000000);
        expect(hidden(session, 0) && hidden(session, 1) && session.snapshot().stats.grades[0] == 2,
               "both same-stamp Taps are visible only until matched");
        rm64_classic_event events[2]{};
        rm64_classic_event_page page{};
        ok(rm64_classic_read_events(session.handle, session.context(), 0, events, 2, &page), "read Tap events");
        expect(page.written == 2 && events[0].contact_id == 12 && events[1].contact_id == 13,
               "same-stamp sibling match keeps DOWN order");
        session.inputs({{1301000, 14, 1, RM64_CLASSIC_DOWN}});
        session.advance(1301000);
        session.advance(2210000);
        expect(!hidden(session, 2) && !hidden(session, 3) && session.snapshot().stats.grades[5] == 2,
               "late press and untouched timeout remain visible");
    }
}

void press_on_committed_tick() {
    // Android clamps historical samples to the already committed host clock.
    constexpr std::int64_t tick = 120 * 8333;
    for (const auto stamp : {tick - 1, tick, tick + 1}) {
        Session chord(imd({{0, 1000, 1, 0}, {0, 1000, 1, 0}, {0, 2600, 0, 0}}));
        chord.start();
        chord.advance(stamp);
        chord.inputs({{stamp, 7, 1, RM64_CLASSIC_DOWN}, {stamp, 3, 1, RM64_CLASSIC_DOWN},
                      {stamp + 3000, 3, 1, RM64_CLASSIC_UP}, {stamp + 4000, 7, 1, RM64_CLASSIC_UP}});
        chord.advance(1500000);
        rm64_classic_event events[2]{};
        rm64_classic_event_page page{};
        ok(rm64_classic_read_events(chord.handle, chord.context(), 0, events, 2, &page), "read clipped chord");
        expect(chord.snapshot().latest_event == 2 && chord.snapshot().stats.grades[0] == 2 &&
               events[0].contact_id == 7 && events[1].contact_id == 3 &&
               events[0].chart_us == stamp && events[1].chart_us == stamp,
               "short taps keep DOWN order and time even when lifted in reverse before the next tick");

        Session slide(imd({{1, 1000, 1, 1}, {0, 2600, 0, 0}}));
        slide.start();
        slide.advance(stamp);
        slide.inputs({{stamp, 7, 1, RM64_CLASSIC_DOWN}, {stamp + 3000, 7, 2, RM64_CLASSIC_MOVE},
                      {stamp + 5000, 7, 2, RM64_CLASSIC_UP}});
        slide.advance(1500000);
        ok(rm64_classic_read_events(slide.handle, slide.context(), 0, events, 2, &page), "read clipped Slide");
        expect(page.written == 1 && events[0].chart_us == stamp + 3000 && events[0].raw_grade == 0,
               "a quick MOVE uses the original binding and its own judgement time");
    }
}

void input_window_and_protection() {
    auto protected_once = [](Session& session, unsigned expected_skill) {
        std::array<rm64_classic_event, 16> events{};
        rm64_classic_event_page page{};
        ok(rm64_classic_read_events(session.handle, session.context(), 0, events.data(), events.size(), &page),
           "read input protection events");
        unsigned misses = 0;
        for (unsigned i = 0; i < page.written; ++i) {
            const auto& event = events[i];
            if (event.raw_grade != 5) continue;
            std::uint32_t mask = 0;
            ok(rm64_classic_get_event_skill_mask(session.handle, session.context(), event.sequence, &mask),
               "read protection mask");
            expect((mask & (1u << expected_skill)) && event.final_grade == 3, "Miss passed through role protection");
            ++misses;
        }
        expect(misses == 1, "one interruption must consume protection exactly once");
    };
    const auto linked = imd({{0x62, 1000, 1, 500}, {0x21, 1500, 1, 1}, {0xa2, 1500, 2, 375}, {0, 2600, 0, 0}});
    const auto hook = imd({{0x61, 1000, 1, 1}, {0xa2, 1000, 2, 375}, {0, 2600, 0, 0}});
    for (unsigned keys : {4u, 5u, 6u}) {
        for (unsigned role : {1004u, 1006u}) {
            const unsigned skill = role == 1004 ? 13 : 17;
            const std::int64_t last = role == 1004 ? 1219000 : 1215000;
            const auto hold = imd({{2, 1000, 1, 800}, {0, 2600, 0, 0}});
            Session included(hold, keys, role);
            included.start();
            included.inputs({{last, 1, 1, RM64_CLASSIC_DOWN}});
            included.advance(1900000);
            expect(included.snapshot().stats.grades[0] == 7, "positive window endpoint still binds a Hold");

            Session late(hold, keys, role);
            late.start();
            late.inputs({{last + 1000, 1, 1, RM64_CLASSIC_DOWN}});
            late.advance(1900000);
            protected_once(late, skill);
            expect(late.snapshot().latest_event == 1, "a late Hold cannot also score subdivisions");

            Session dense(imd({{0, 1000, 1, 0}, {0, 1100, 1, 0}, {0, 2600, 0, 0}}), keys, role);
            dense.start();
            dense.inputs({{last + 1000, 7, 1, RM64_CLASSIC_DOWN}});
            dense.advance(1550000);
            protected_once(dense, skill);
            rm64_classic_event tap{};
            rm64_classic_event_page page{};
            ok(rm64_classic_read_events(dense.handle, dense.context(), 1, &tap, 1, &page), "read dense press");
            expect(page.written == 1 && tap.note_id == 1 && tap.contact_id == 7 && tap.raw_grade == 3,
                   "expired candidate cannot steal the next tap");

            for (unsigned action : {RM64_CLASSIC_UP, RM64_CLASSIC_CANCEL_ALL}) {
                Session dropped(linked, keys, role);
                dropped.start();
                dropped.inputs({{1000000, 1, 1, RM64_CLASSIC_DOWN}, {1100000, 1, -1, action}});
                dropped.advance(2200000);
                protected_once(dropped, skill);
                expect(dropped.snapshot().latest_event == 2, "release does not revive a broken chain");
            }
            Session stuck(hook, keys, role);
            stuck.start();
            stuck.inputs({{1000000, 1, 1, RM64_CLASSIC_DOWN}});
            stuck.advance(1800000);
            protected_once(stuck, skill);
        }
    }
}

void pointer_excursions_and_tail_grace() {
    const auto hold = imd({{2, 1000, 1, 800}, {0, 2600, 0, 0}});
    auto start = [](Session& session) {
        session.start();
        session.inputs({{1000000, 1, 1, RM64_CLASSIC_DOWN}});
        session.advance(1650000);
        expect(session.snapshot().stats.grades[0] == 6, "one subdivision remains");
    };
    for (const auto up : {1675000, 1675001}) {
        Session session(hold);
        start(session);
        session.inputs({{up, 1, -1, RM64_CLASSIC_UP}});
        session.advance(1749000);
        expect(session.snapshot().latest_event == 6, "release cannot award the last unit early");
        session.advance(1900000);
        expect(session.snapshot().stats.grades[0] == (up == 1675000 ? 6 : 7), "strict quarter beat tail grace");
    }
    // The tempo doubles at 1700ms. 120ms before the end now exceeds a quarter beat.
    auto changed = hold;
    write(changed, 20, 1700, 4);
    write(changed, 24, UINT64_C(0x406e000000000000), 8);
    Session faster(changed);
    start(faster);
    faster.inputs({{1680000, 1, 1, RM64_CLASSIC_UP}});
    faster.advance(1900000);
    expect(faster.snapshot().latest_event == 6, "integrate actual tail tempo");
    auto slow = hold;
    write(slow, 12, UINT64_C(0x404e000000000000), 8); // 60 BPM, 250ms quarter
    for (const auto up : {1599000, 1600000}) {
        Session session(slow);
        session.start();
        session.inputs({{1000000, 1, 1, RM64_CLASSIC_DOWN}, {up, 1, 1, RM64_CLASSIC_UP}});
        session.advance(1900000);
        expect(session.snapshot().latest_event == (up == 1599000 ? 3 : 4), "Great window also limits tail grace");
    }
    Session canceled(hold);
    start(canceled);
    canceled.inputs({{1680000, 0, -1, RM64_CLASSIC_CANCEL_ALL}});
    canceled.advance(1900000);
    expect(canceled.snapshot().latest_event == 6, "physical cancellation never creates a pending tail");
    Session fold(imd({{0x62, 1000, 1, 500}, {0xa1, 1500, 1, 1}, {0, 2600, 0, 0}}));
    fold.start();
    fold.inputs({{1000000, 1, 1, RM64_CLASSIC_DOWN}, {1450000, 1, 1, RM64_CLASSIC_UP}});
    fold.advance(1850000);
    expect(fold.snapshot().stats.grades[5] == 1 && fold.snapshot().stats.grades[0] == 4,
           "a pending fold still needs a real turn even near the end");
    for (bool cancel : {false, true}) {
        Session interrupted(hold);
        start(interrupted);
        interrupted.inputs({{1680000, 1, 1, RM64_CLASSIC_UP}});
        if (cancel) interrupted.inputs({{1700000, 0, -1, RM64_CLASSIC_CANCEL_ALL}});
        else {
            ok(rm64_classic_pause(interrupted.handle, interrupted.context(), 1700000), "pause pending tail");
            ok(rm64_classic_resume(interrupted.handle, interrupted.context(), 1710000), "resume without tail");
        }
        interrupted.advance(1900000);
        expect(interrupted.snapshot().latest_event == 6, "cancel and pause abandon pending tail");
    }
    for (bool lifted : {false, true}) {
        Session next(imd({{2, 1000, 1, 800}, {0, 1680, 2, 0}, {0, 2600, 0, 0}}));
        start(next);
        if (lifted) next.inputs({{1680000, 1, 1, RM64_CLASSIC_UP}, {1680000, 1, 2, RM64_CLASSIC_DOWN}});
        else next.inputs({{1680000, 1, 2, RM64_CLASSIC_MOVE}});
        next.advance(2000000);
        expect(next.snapshot().stats.grades[0] == 8, "pending tail does not own the next contact");
    }
    Session pair(imd({{2, 1000, 1, 800}, {2, 1000, 2, 800}, {0, 2600, 0, 0}}));
    pair.start();
    pair.inputs({{1000000, 1, 1, RM64_CLASSIC_DOWN}, {1000000, 2, 2, RM64_CLASSIC_DOWN},
                 {1100000, 1, -1, RM64_CLASSIC_MOVE}, {1100000, 2, 2, RM64_CLASSIC_MOVE},
                 {1200000, 1, 1, RM64_CLASSIC_MOVE}, {1200000, 2, -1, RM64_CLASSIC_UP}});
    pair.advance(2000000);
    expect(pair.snapshot().stats.grades[0] == 9 && pair.snapshot().stats.grades[5] == 1,
           "outside MOVE preserves one pointer while outside UP ends the other");
    Session empty(imd({{0, 1000, 1, 0}, {0, 2600, 0, 0}}));
    empty.start();
    empty.inputs({{600000, 1, 1, RM64_CLASSIC_DOWN}, {1000000, 1, 1, RM64_CLASSIC_MOVE}});
    empty.advance(1500000);
    expect(empty.snapshot().stats.grades[5] == 1, "stationary finger cannot replay an empty press");
}

void missed_hold_gray_feedback() {
    constexpr std::int64_t missed_frame = 145 * 8333;
    constexpr std::int64_t gray_frame = missed_frame + 8333;
    const auto is_gray = [](const Session& session, std::uint32_t id) {
        std::uint32_t gray = 0;
        ok(rm64_classic_get_note_gray(session.handle, id, &gray), "read gray texture flag");
        return gray != 0;
    };
    for (const auto keys : {4u, 5u, 6u}) {
        const auto hold = imd({{2, 1000, 0, 750}, {0, 2400, 1, 0}});
        Session missed(hold, keys);
        missed.start();
        missed.advance(missed_frame);
        expect(!is_gray(missed, 0) && missed.snapshot().stats.grades[5] == 1,
               "the no-input Miss follows the original gray scan");
        missed.advance(gray_frame);
        expect(is_gray(missed, 0) && !is_gray(missed, 1), "next frame grays only the missed Hold");

        Session released(hold, keys);
        released.start();
        released.inputs({{1000000, 1, 0, RM64_CLASSIC_DOWN}});
        released.advance(1000000);
        expect(!is_gray(released, 0), "held head remains green");
        released.inputs({{1100000, 1, 0, RM64_CLASSIC_UP}});
        expect(is_gray(released, 0), "early release grays the active Hold in the same snapshot");

        Session repaired(hold, keys, 1017);
        repaired.start();
        repaired.inputs({{1000000, 1, 0, RM64_CLASSIC_DOWN}});
        repaired.advance(1000000);
        repaired.inputs({{1100000, 1, 0, RM64_CLASSIC_UP}});
        repaired.advance(1150000);
        expect(repaired.snapshot().hold_repairs == 99998 && !is_gray(repaired, 0),
               "a consumed structural repair keeps the Hold green");

        const auto linked = imd({{0x62, 1000, 1, 250}, {0x21, 1250, 1, 1}, {0xa2, 1250, 2, 500}, {0, 2400, 0, 0}});
        Session missed_chain(linked, keys);
        missed_chain.start();
        missed_chain.advance(missed_frame);
        expect(!is_gray(missed_chain, 2), "missed head waits for the next gray pass");
        missed_chain.advance(gray_frame);
        expect(is_gray(missed_chain, 0) && is_gray(missed_chain, 1) && is_gray(missed_chain, 2),
               "a missed chain head grays the linked ribbons and tail together");

        Session broken_chain(linked, keys);
        broken_chain.start();
        broken_chain.inputs({{1000000, 1, 1, RM64_CLASSIC_DOWN}});
        broken_chain.advance(1000000);
        broken_chain.inputs({{1250000, 1, 2, RM64_CLASSIC_MOVE}});
        broken_chain.advance(1350000);
        expect(!is_gray(broken_chain, 2), "an accepted fold keeps its successor green");
        broken_chain.inputs({{1370000, 1, 2, RM64_CLASSIC_UP}});
        expect(!is_gray(broken_chain, 0) && !is_gray(broken_chain, 1) && is_gray(broken_chain, 2),
               "early release grays the remaining chain without reintroducing the consumed prefix");
    }
}

void structural_repair_precedes_chain_break() {
    const auto linked = imd({{0x62, 1000, 1, 500}, {0x21, 1500, 1, 1}, {0x22, 1500, 2, 375},
                             {0x21, 1875, 2, UINT32_MAX}, {0xa2, 1875, 1, 375}, {0, 2600, 0, 0}});
    const auto terminal = imd({{0x62, 1000, 1, 250}, {0xa1, 1250, 1, 1}, {0, 2600, 0, 0}});
    const auto horizontal = imd({{0x61, 1000, 1, 1}, {0xa2, 1000, 2, 375}, {0, 2600, 0, 0}});
    const auto events = [](const Session& session) {
        rm64_classic_event_page page{};
        std::vector<rm64_classic_event> out(48);
        ok(rm64_classic_read_events(session.handle, session.context(), 0, out.data(), 48, &page),
           "read structural repair events");
        expect(page.written < out.size(), "repair fixture fits the event page");
        out.resize(page.written);
        return out;
    };
    const auto expect_protected = [](const Session& session, std::uint32_t note, int quota, const char* scenario) {
        std::uint32_t gray = 0;
        ok(rm64_classic_get_note_gray(session.handle, note, &gray), "read protected texture");
        const auto snapshot = session.snapshot();
        if (snapshot.hold_repairs != quota || snapshot.stats.grades[5] != 0 || gray != 0)
            std::cerr << scenario << ": quota " << snapshot.hold_repairs << '/' << quota
                      << ", misses " << snapshot.stats.grades[5] << ", gray " << gray << '\n';
        expect(snapshot.hold_repairs == quota && snapshot.stats.grades[5] == 0 && gray == 0,
               scenario);
    };
    for (const auto keys : {4u, 5u, 6u}) {
        for (const auto role : {1015u, 1017u}) {
            const auto mask = [&events, role](const Session& session, std::uint32_t expected_note, int secondary) {
                unsigned triggers = 0;
                for (const auto& event : events(session)) {
                    std::uint32_t used = 0;
                    ok(rm64_classic_get_event_skill_mask(session.handle, session.context(), event.sequence, &used),
                       "read structural skill mask");
                    if ((used & (1u << (role == 1017 ? 20 : 10))) == 0) continue;
                    expect(event.note_id == expected_note && event.raw_grade == 3 && event.secondary_grade == secondary,
                           "repair scores the original branch's target and subtype");
                    ++triggers;
                }
                expect(triggers == 1, "just one scored structural skill trigger");
            };
            const auto start_hold = [](Session& session) {
                session.start();
                session.inputs({{1000000, 1, 1, RM64_CLASSIC_DOWN}});
                session.advance(1000000);
                return session.snapshot().hold_repairs - 1;
            };

            // Cancel, early release and a MOVE outside the chain use the current Hold.
            for (const auto action : {RM64_CLASSIC_UP, RM64_CLASSIC_MOVE, RM64_CLASSIC_CANCEL_ALL}) {
                Session dropped(linked, keys, role);
                const auto quota = start_hold(dropped);
                const bool cancel = action == RM64_CLASSIC_CANCEL_ALL;
                dropped.inputs({{1100000, cancel ? 0u : 1u, action == RM64_CLASSIC_MOVE ? 0 : cancel ? -1 : 1,
                                 static_cast<std::uint32_t>(action)}});
                dropped.advance(1525000);
                expect_protected(dropped, 0, quota, "release/cancel and out-of-range MOVE repair once without Miss or gray");
                mask(dropped, 0, 4);
                expect(dropped.snapshot().stats.combo == 5, "protected subdivisions reach the end of the current Hold");
            }

            Session wrong_window(linked, keys, role);
            const auto wrong_quota = start_hold(wrong_window);
            wrong_window.inputs({{1100000, 1, 2, RM64_CLASSIC_MOVE}});
            wrong_window.advance(1600000);
            expect_protected(wrong_window, 1, wrong_quota, "wrong-window MOVE repairs once without Miss or gray");
            mask(wrong_window, 0, 4);
            unsigned continuation_units = 0;
            for (const auto& event : events(wrong_window)) {
                if (event.note_id == 1) ++continuation_units;
                expect(event.note_id <= 1, "passive suffix does not create extra scores");
            }
            expect(continuation_units == 3, "the failed turn carries the three remaining units");

            Session stayed(linked, keys, role);
            const auto stayed_quota = start_hold(stayed);
            stayed.advance(1930000);
            expect_protected(stayed, 2, stayed_quota, "missed middle turn repairs once without Miss or gray");
            mask(stayed, 2, 4);

            Session still_horizontal(terminal, keys, role);
            const auto tail_quota = start_hold(still_horizontal);
            still_horizontal.advance(1680000);
            expect_protected(still_horizontal, 1, tail_quota, "missed horizontal tail repairs once without Miss or gray");
            mask(still_horizontal, 1, 5);

            Session never_pressed(linked, keys, role);
            never_pressed.start();
            const auto missed_quota = never_pressed.snapshot().hold_repairs - 1;
            never_pressed.advance(1430000);
            expect_protected(never_pressed, 0, missed_quota, "missed chain head repairs once without Miss or gray");
            mask(never_pressed, 0, 4);

            Session released_horizontal(horizontal, keys, role);
            const auto no_score_quota = start_hold(released_horizontal);
            released_horizontal.inputs({{1100000, 1, 1, RM64_CLASSIC_UP}});
            released_horizontal.inputs({{2600000, 2, 0, RM64_CLASSIC_DOWN}});
            released_horizontal.advance(2600000);
            expect_protected(released_horizontal, 0, no_score_quota, "horizontal release spends a zero-unit repair");
            const auto horizontal_events = events(released_horizontal);
            expect(horizontal_events.size() == 1 && horizontal_events.front().note_id == 2,
                   "an early horizontal release consumes a charge without scoring phantom units");
            std::uint32_t used = 0;
            ok(rm64_classic_get_event_skill_mask(released_horizontal.handle, released_horizontal.context(),
                                                horizontal_events.front().sequence, &used), "read next tap skill mask");
            expect((used & ((1u << 10) | (1u << 20))) == 0, "a zero-unit repair does not mark the next Tap");
        }
    }

    Session allowance(linked, 4, 1015);
    const auto count = allowance.snapshot().hold_repairs;
    expect(count > 0, "1015 has finite structural repair charges");
    std::vector<Row> rows;
    for (int index = 0; index <= count; ++index)
        rows.push_back({2, static_cast<std::uint32_t>(1000 * (index + 1)), 1, 500});
    Session exhausted(imd_rows(rows, 1000 * (count + 2)), 4, 1015);
    exhausted.start();
    for (int index = 0; index <= count; ++index) {
        const std::int64_t stamp = 1000000LL * (index + 1);
        exhausted.inputs({{stamp, 1, 1, RM64_CLASSIC_DOWN}});
        exhausted.advance(stamp);
        exhausted.inputs({{stamp + 100000, 1, 1, RM64_CLASSIC_UP}});
        exhausted.advance(stamp + 110000);
        if (index < count) expect_protected(exhausted, index, count - index - 1,
                                            "available charges protect consecutive independent Holds");
    }
    std::uint32_t gray = 0;
    ok(rm64_classic_get_note_gray(exhausted.handle, count, &gray), "read broken Hold after using all charges");
    rm64_classic_event last{};
    rm64_classic_event_page page{};
    const auto after = exhausted.snapshot();
    ok(rm64_classic_read_events(exhausted.handle, exhausted.context(), after.latest_event - 1, &last, 1, &page),
       "read first unprotected structural break");
    expect(after.hold_repairs == 0 && page.written == 1 && last.note_id == count && last.raw_grade == 5 && gray,
           "a break follows the standard failure path after the last repair charge");
}

void natural_hold_tail_visibility() {
    for (const auto keys : {4u, 5u, 6u}) {
        const auto head_lane = static_cast<std::int32_t>(keys) - 2;
        const auto tail_lane = head_lane + 1;
        const auto chart = imd({{0x62, 1000, keys - 2, 250}, {0x21, 1250, keys - 2, 1},
                                {0xa2, 1250, keys - 1, 375}, {0, 2500, 0, 0}});
        auto read = [](const Session& session, std::uint32_t id, std::uint32_t state, bool complete) {
            rm64_classic_note note{};
            std::uint32_t count = 0;
            std::uint32_t flag = 0;
            ok(rm64_classic_read_notes(session.handle, id, &note, 1, &count), "read note state");
            ok(rm64_classic_get_natural_hold_tail_complete(session.handle, id, &flag), "read tail presentation flag");
            expect(count == 1 && note.state == state && flag == complete, "note state and tail flag");
        };
        auto effects = [](const Session& session) {
            rm64_classic_hold_effects active{};
            ok(rm64_classic_get_hold_effects(session.handle, &active), "read working Hold effects");
            return active;
        };
        auto highlight = [](const Session& session) {
            std::uint32_t mask = 0;
            ok(rm64_classic_get_highlight_lane_mask(session.handle, &mask), "read accepted highlighter lanes");
            return mask;
        };
        auto start_tail = [&](Session& session) {
            session.start();
            session.inputs({{980000, 1, head_lane, RM64_CLASSIC_DOWN}});
            session.advance(980000);
            const auto early = effects(session);
            expect(early.count == 1 && early.effects[0].note_id == 0 && early.effects[0].lane == keys - 2 &&
                   early.effects[0].started_us == 980000 && session.snapshot().latest_event == 0,
                   "Hold effect starts on matching before the first subdivision");
            session.advance(1000000);
            expect(highlight(session) == (1u << head_lane), "chain starts with the matched root lane");
            session.inputs({{1250000, 1, tail_lane, RM64_CLASSIC_MOVE}});
            const auto queued = effects(session);
            expect(queued.count == 1 && queued.effects[0].note_id == 0, "queued child is not an active effect");
            expect(highlight(session) == (1u << tail_lane),
                   "accepted turn moves the highlight before working Hold catches up");
            session.advance(1350000);
            read(session, 2, RM64_CLASSIC_HELD, false);
            const auto working = effects(session);
            expect(working.count == 1 && working.effects[0].note_id == 2 && working.effects[0].lane == keys - 1 &&
                   working.effects[0].started_us > 1250000 && working.effects[0].started_us <= 1350000,
                   "chain actor follows the working segment at its activation time");
        };
        Session native_tail(chart, keys, 0, RM64_CLASSIC_ST_OFF, true);
        start_tail(native_tail);
        native_tail.advance(1624000);
        read(native_tail, 2, RM64_CLASSIC_HELD, false);
        expect(effects(native_tail).count == 1, "unfinished tail still shows its Hold effect");
        native_tail.advance(1634000);
        read(native_tail, 2, RM64_CLASSIC_HELD, true);
        const auto last_subdivision = native_tail.snapshot();
        expect(last_subdivision.stats.grades[0] == 7, "the last subdivision immediately hides the tail");
        std::uint32_t green_keys = 0;
        ok(rm64_classic_get_fold_key_lane_mask(native_tail.handle, &green_keys), "read tail green key");
        expect(green_keys == 0 && effects(native_tail).count == 0, "completed Hold clears both feedback actors");
        native_tail.advance(1643000);
        read(native_tail, 0, RM64_CLASSIC_FINISHED, false);
        read(native_tail, 2, RM64_CLASSIC_FINISHED, true);
        expect(effects(native_tail).count == 0, "naturally exhausted lane has no Hold effect");
        expect(same_stats(last_subdivision.stats, native_tail.snapshot().stats) &&
                   last_subdivision.latest_event == native_tail.snapshot().latest_event,
               "tail presentation completion does not score or emit another judgement");
        ok(rm64_classic_seek(native_tail.handle, native_tail.context(), 1643000, 1643000), "replay completed tail");
        read(native_tail, 2, RM64_CLASSIC_FINISHED, true);
        ok(rm64_classic_seek(native_tail.handle, native_tail.context(), 1643000, 1350000), "seek before completion");
        read(native_tail, 2, RM64_CLASSIC_FINISHED, false); // practice seek clears the held contact

        Session standalone(imd({{2, 1000, 0, 450}, {0, 2500, 1, 0}}), keys);
        standalone.start();
        standalone.inputs({{1000000, 1, 0, RM64_CLASSIC_DOWN}});
        standalone.advance(1374000);
        read(standalone, 0, RM64_CLASSIC_HELD, false);
        expect(standalone.snapshot().stats.grades[0] == 3, "standalone Hold stays visible through its penultimate result");
        standalone.advance(1385000);
        read(standalone, 0, RM64_CLASSIC_HELD, true);
        expect(standalone.snapshot().stats.grades[0] == 4 && effects(standalone).count == 0,
            "last standalone subdivision hides the body before its authored tail falls off the screen");
        standalone.inputs({{1390000, 1, 0, RM64_CLASSIC_UP}});
        read(standalone, 0, RM64_CLASSIC_FINISHED, true);

        for (const auto action : {RM64_CLASSIC_UP, RM64_CLASSIC_MOVE, RM64_CLASSIC_CANCEL_ALL}) {
            Session interrupted(chart, keys);
            start_tail(interrupted);
            interrupted.inputs({{1350000, 1, action == RM64_CLASSIC_MOVE ? 0 : -1, static_cast<std::uint32_t>(action)}});
            interrupted.advance(1643000);
            read(interrupted, 2, RM64_CLASSIC_FINISHED, false);
            expect(effects(interrupted).count == 0, "interrupted tail has no Hold effect");
        }
        Session paused(chart, keys);
        start_tail(paused);
        ok(rm64_classic_pause(paused.handle, paused.context(), 1350000), "pause on chain tail");
        read(paused, 2, RM64_CLASSIC_FINISHED, false);
        expect(effects(paused).count == 0, "pause clears Hold effects");
        expect(highlight(paused) == 0, "pause clears chain highlights");

        Session siblings(imd({{2, 1000, 0, 500}, {2, 1100, 0, 500}}), keys);
        siblings.start();
        siblings.inputs({{1000000, 1, 0, RM64_CLASSIC_DOWN}, {1100000, 2, 0, RM64_CLASSIC_DOWN}});
        siblings.advance(1100000);
        const auto newest = effects(siblings);
        expect(newest.count == 1 && newest.effects[0].note_id == 1, "same-lane effects prefer newest working Hold");
        siblings.inputs({{1110000, 2, 0, RM64_CLASSIC_UP}});
        const auto remaining = effects(siblings);
        expect(remaining.count == 1 && remaining.effects[0].note_id == 0 && remaining.effects[0].started_us == 1000000,
               "releasing one of two working Holds preserves the other's clock");
    }
}

void accepted_fold_hides_only_played_prefix() {
    for (const auto keys : {4u, 5u, 6u}) {
        const auto right = keys - 1, left = keys - 2;
        const auto chart = imd({{0x62, 1000, right, 250}, {0x21, 1250, right, UINT32_MAX},
                                {0x22, 1250, left, 250}, {0x21, 1500, left, 1},
                                {0xa2, 1500, right, 375}, {0, 2500, 0, 0}});
        const auto hidden = [](const Session& session) {
            std::uint32_t mask = 0;
            for (std::uint32_t id = 0; id < 6; ++id) {
                std::uint32_t value = 0;
                ok(rm64_classic_get_fold_prefix_hidden(session.handle, id, &value), "read fold visibility");
                mask |= value << id;
            }
            return mask;
        };
        const auto green_keys = [](const Session& session) {
            std::uint32_t mask = 0;
            ok(rm64_classic_get_fold_key_lane_mask(session.handle, &mask), "read static green keys");
            return mask;
        };
        const auto start = [&](Session& session) {
            session.start();
            session.inputs({{1000000, 13, static_cast<int>(right), RM64_CLASSIC_DOWN}});
            session.advance(1000000);
            expect(hidden(session) == 0 && green_keys(session) == 0,
                "the matched root draws without a static green key");
        };
        Session session(chart, keys);
        start(session);
        session.advance(1250000);
        const auto before_first = session.snapshot();
        session.inputs({{1250000, 13, static_cast<int>(left), RM64_CLASSIC_MOVE}});
        expect(hidden(session) == 0b000011u, "first MOVE hides its root and turn in the same snapshot");
        expect(green_keys(session) == (1u << left), "first accepted turn immediately lights its destination");
        expect(same_stats(before_first.stats, session.snapshot().stats) &&
            before_first.latest_event == session.snapshot().latest_event, "fold visibility alone cannot score");
        session.advance(1500000);
        session.inputs({{1500000, 13, static_cast<int>(right), RM64_CLASSIC_MOVE}});
        expect(hidden(session) == 0b001111u, "return MOVE hides the former destination and second turn");
        expect(green_keys(session) == (1u << right), "second turn closes the old key and lights the return lane");
        session.advance(1920000);
        expect(hidden(session) == 0b001111u, "natural Hold completion cannot re-show played ribbons");
        expect(green_keys(session) == 0, "natural Hold completion clears the static green key");

        Session too_early(chart, keys);
        start(too_early);
        too_early.inputs({{1010000, 13, static_cast<int>(left), RM64_CLASSIC_MOVE}});
        expect(hidden(too_early) == 0 && green_keys(too_early) == 0,
            "an out-of-window MOVE cannot mark anything played or light a static key");

        Session released(chart, keys);
        start(released);
        released.inputs({{1250000, 13, static_cast<int>(left), RM64_CLASSIC_MOVE}});
        released.inputs({{1260000, 13, static_cast<int>(left), RM64_CLASSIC_UP}});
        expect(green_keys(released) == 0 && hidden(released) == 0b000011u,
            "UP clears the key without re-showing the preceding fold");

        const auto hook = imd({{0x61, 1000, right, UINT32_MAX}, {0x22, 1000, left, 250},
                               {0xa1, 1250, left, 1}, {0, 2500, 0, 0}});
        Session terminal(hook, keys);
        terminal.start();
        terminal.inputs({{1000000, 13, static_cast<int>(right), RM64_CLASSIC_DOWN},
                         {1000000, 13, static_cast<int>(left), RM64_CLASSIC_MOVE}});
        std::uint32_t head_hidden = 0;
        ok(rm64_classic_get_fold_prefix_hidden(terminal.handle, 0, &head_hidden), "read slide-root visibility");
        expect(head_hidden == 1, "a Slide root hides only after its MOVE is accepted");
        terminal.advance(1250000);
        terminal.inputs({{1250000, 13, static_cast<int>(right), RM64_CLASSIC_MOVE}});
        expect(green_keys(terminal) == 0, "terminal Slide clears the green key without lighting another");
        for (std::uint32_t id = 0; id < 3; ++id) {
            std::uint32_t value = 0;
            ok(rm64_classic_get_fold_prefix_hidden(terminal.handle, id, &value), "read terminal turn visibility");
            expect(value == 1, "an accepted terminal Slide hides the whole hook");
        }
    }
}

void rejected_batches_and_frames() {
    Session session(imd({{0, 1000, 0, 0}, {0, 2000, 1, 0}}));
    session.start();
    const auto before = session.snapshot();
    auto stale = before.context;
    ++stale.round_id;
    expect(rm64_classic_advance(session.handle, stale, 1000000) == RM64_CLASSIC_STALE_CONTEXT,
           "wrong round rejected");
    stale = before.context;
    ++stale.timeline_generation;
    const rm64_classic_input good{1000000, 1, 0, RM64_CLASSIC_DOWN};
    expect(rm64_classic_submit_inputs(session.handle, stale, &good, 1) == RM64_CLASSIC_STALE_CONTEXT,
           "wrong generation rejected");
    expect(rm64_classic_pause(session.handle, stale, 0) == RM64_CLASSIC_STALE_CONTEXT, "stale pause rejected");
    expect(same_snapshot(before, session.snapshot()), "invalid context mutated round");

    // Every batch begins with a valid DOWN; none of those prefixes may leak.
    const std::array<rm64_classic_input, 3> invalid_suffixes{{
        {1000000, 2, 4, RM64_CLASSIC_DOWN},
        {1000000, 2, -2, RM64_CLASSIC_DOWN},
        {1000000, 2, 0, 99},
    }};
    for (const auto& suffix : invalid_suffixes) {
        const std::array<rm64_classic_input, 2> batch{{good, suffix}};
        expect(rm64_classic_submit_inputs(session.handle, session.context(), batch.data(), 2) ==
                   RM64_CLASSIC_INVALID_ARGUMENT, "invalid suffix must reject entire batch");
        expect(same_snapshot(before, session.snapshot()), "invalid suffix partially committed batch");
    }
    const std::array<rm64_classic_input, 2> descending{{good, {999999, 2, 1, RM64_CLASSIC_DOWN}}};
    expect(rm64_classic_submit_inputs(session.handle, session.context(), descending.data(), 2) ==
               RM64_CLASSIC_CLOCK_ORDER, "descending batch rejected atomically");
    expect(same_snapshot(before, session.snapshot()), "descending batch mutated round");
    expect(rm64_classic_submit_inputs(session.handle, session.context(), nullptr, 1) ==
               RM64_CLASSIC_INVALID_ARGUMENT, "null nonempty batch");
    expect(same_snapshot(before, session.snapshot()), "null batch mutated round");
    std::array<rm64_classic_note, 2> notes{};
    std::uint32_t written = 0;
    ok(rm64_classic_read_notes(session.handle, 0, notes.data(), 2, &written), "notes after rejected batch");
    expect(written == 2 && notes[0].state == RM64_CLASSIC_WAITING &&
               notes[1].state == RM64_CLASSIC_WAITING, "rejected batch mutated note state");

    // Lower timestamp proves rejected prefixes did not advance the input watermark.
    session.inputs({{900000, 8, -1, RM64_CLASSIC_DOWN}, {900000, 8, -1, RM64_CLASSIC_UP}});
    session.advance(999999);
    expect(session.snapshot().latest_event == 0 && session.snapshot().stats.combo == 0,
           "rejected batch leaked its valid DOWN/contact");
    session.inputs({good});
    session.advance(1000000);
    expect(session.snapshot().stats.grades[0] == 1, "valid input after rejected batch");
    const auto hit = session.snapshot();
    const rm64_classic_input old{999999, 4, 1, RM64_CLASSIC_DOWN};
    expect(rm64_classic_submit_inputs(session.handle, session.context(), &old, 1) == RM64_CLASSIC_CLOCK_ORDER,
           "input older than prior accepted batch rejected");
    expect(rm64_classic_advance(session.handle, session.context(), 999999) == RM64_CLASSIC_CLOCK_ORDER,
           "backward frame rejected");
    expect(rm64_classic_advance(session.handle, session.context(), std::numeric_limits<std::int64_t>::max()) ==
               RM64_CLASSIC_INVALID_ARGUMENT, "out-of-range frame rejected");
    expect(same_snapshot(hit, session.snapshot()), "invalid frame mutated round");
    session.inputs({{1000000, 1, 0, RM64_CLASSIC_UP}});
    session.inputs({{2000000, 3, 1, RM64_CLASSIC_DOWN}});
    session.advance(2000000);
    expect(session.snapshot().stats.combo == 2, "invalid frame poisoned subsequent valid frame");
}

bool same_event(const rm64_classic_event& a, const rm64_classic_event& b) {
    return a.context.round_id == b.context.round_id &&
           a.context.timeline_generation == b.context.timeline_generation && a.sequence == b.sequence &&
           a.chart_us == b.chart_us && a.source_stamp_us == b.source_stamp_us &&
           a.note_id == b.note_id && a.carrier_flag == b.carrier_flag &&
           a.source_ordinal == b.source_ordinal && a.phase == b.phase &&
           a.raw_grade == b.raw_grade && a.secondary_grade == b.secondary_grade &&
           a.final_grade == b.final_grade && a.raw_distance_ms == b.raw_distance_ms &&
           a.lane == b.lane && a.contact_id == b.contact_id && a.segment == b.segment && a.flags == b.flags;
}

void event_paging() {
    Session session(imd({{0, 1000, 0, 0}, {0, 1000, 1, 0}, {0, 1000, 2, 0}}));
    session.start();
    session.inputs({{1000000, 10, 0, RM64_CLASSIC_DOWN}, {1000000, 11, 1, RM64_CLASSIC_DOWN},
                    {1000000, 12, 2, RM64_CLASSIC_DOWN}});
    session.advance(1000000);
    const auto before = session.snapshot();
    std::array<rm64_classic_event, 4> all{};
    rm64_classic_event_page page{};
    ok(rm64_classic_read_events(session.handle, before.context, 0, all.data(), 4, &page), "read all events");
    expect(page.written == 3 && page.latest_event == before.latest_event &&
               page.next_cursor == all[2].sequence, "event page metadata");
    for (std::size_t i = 0; i < 3; ++i) {
        expect(all[i].sequence > (i == 0 ? 0 : all[i - 1].sequence) &&
                   all[i].context.round_id == before.context.round_id &&
                   all[i].context.timeline_generation == before.context.timeline_generation &&
                   all[i].note_id == i && all[i].phase == RM64_CLASSIC_EVENT_TAP &&
                   all[i].final_grade == 0 && (all[i].flags & RM64_CLASSIC_EVENT_HAS_CONTACT) != 0 &&
                   all[i].contact_id == 10 + i, "event identity/order/judgement/contact");
    }
    std::uint64_t cursor = 0;
    for (std::size_t i = 0; i < 3; ++i) {
        rm64_classic_event item{};
        ok(rm64_classic_read_events(session.handle, before.context, cursor, &item, 1, &page), "one-event page");
        expect(page.written == 1 && same_event(item, all[i]) && page.next_cursor == item.sequence &&
                   page.latest_event == before.latest_event, "exclusive after-sequence pagination");
        cursor = page.next_cursor;
    }
    rm64_classic_event eof{};
    ok(rm64_classic_read_events(session.handle, before.context, cursor, &eof, 1, &page), "events EOF");
    expect(page.written == 0 && page.next_cursor == cursor, "events EOF cursor");
    ok(rm64_classic_read_events(session.handle, before.context, 0, nullptr, 0, &page), "events zero capacity");
    expect(page.written == 0 && page.next_cursor == 0 && page.latest_event == before.latest_event,
           "zero-capacity event read must not consume events");
    std::array<rm64_classic_event, 4> repeated{};
    ok(rm64_classic_read_events(session.handle, before.context, 0, repeated.data(), 4, &page), "reread events");
    expect(page.written == 3, "event reads must be non-destructive");
    for (std::size_t i = 0; i < 3; ++i)
        expect(same_event(all[i], repeated[i]), "reread event contents changed");
    expect(same_snapshot(before, session.snapshot()), "event reads mutated snapshot");
}

void quit_fail_and_isolation() {
    for (const auto phase : {RM64_CLASSIC_PREPARED, RM64_CLASSIC_PLAYING, RM64_CLASSIC_PAUSED}) {
        for (const bool fail : {false, true}) {
            Session session(imd({{0, 1000, 0, 0}}));
            if (phase != RM64_CLASSIC_PREPARED) session.start();
            if (phase == RM64_CLASSIC_PAUSED)
                ok(rm64_classic_pause(session.handle, session.context(), 0), "pause before terminal");
            session.not_ready();
            const auto before = session.snapshot();
            if (fail) {
                expect(rm64_classic_fail(session.handle, session.context(), 0) == RM64_CLASSIC_INVALID_ARGUMENT,
                       "invalid failure reason");
                expect(same_snapshot(before, session.snapshot()), "invalid failure mutated round");
                ok(rm64_classic_fail(session.handle, session.context(), RM64_CLASSIC_FAILURE_HOST), "explicit fail");
            } else {
                ok(rm64_classic_quit(session.handle, session.context()), "quit");
            }
            const auto result = session.result();
            expect(session.snapshot().phase == (fail ? RM64_CLASSIC_FAILED : RM64_CLASSIC_QUIT) &&
                       result.outcome == (fail ? RM64_CLASSIC_OUTCOME_FAILED : RM64_CLASSIC_OUTCOME_QUIT) &&
                       result.failure_reason == (fail ? RM64_CLASSIC_FAILURE_HOST : 0u) &&
                       result.eligible_for_local_record == 0 && same_stats(before.stats, result.base.stats),
                       "quit/fail must be distinct, ineligible, and preserve accepted stats");
            frozen(session);
        }
    }
    Session first(imd({{0, 1000, 0, 0}}));
    Session second(imd({{0, 1500, 5, 0}}), 6);
    expect(first.context().round_id != second.context().round_id, "independent round identities");
    const auto untouched = second.snapshot();
    first.start();
    first.inputs({{1000000, 1, 0, RM64_CLASSIC_DOWN}});
    first.advance(1000000);
    ok(rm64_classic_quit(first.handle, first.context()), "quit first isolated session");
    expect(same_snapshot(untouched, second.snapshot()), "sessions leaked state");
    second.not_ready();
    second.start();
    expect(second.snapshot().chart_us == 0 && second.snapshot().stats.combo == 0 &&
               second.snapshot().latest_event == 0, "second round must start clean");
}

void clock_controls() {
    constexpr std::int64_t origin = 875123000;
    const auto bytes = imd({{0, 400, 0, 0}, {0, 1300, 3, 0}});
    Session normal(bytes);
    normal.start(origin);
    const auto normal_before = normal.snapshot();
    expect(rm64_classic_set_rate(normal.handle, normal.context(), origin + 50000, RM64_CLASSIC_RATE_DOUBLE) ==
               RM64_CLASSIC_INVALID_STATE &&
           rm64_classic_seek(normal.handle, normal.context(), origin + 50000, 0) == RM64_CLASSIC_INVALID_STATE &&
           rm64_classic_begin_reverse(normal.handle, normal.context(), origin + 50000, RM64_CLASSIC_RATE_HALF) ==
               RM64_CLASSIC_INVALID_STATE &&
           same_snapshot(normal_before, normal.snapshot()), "recorded round permits only 1x forward");
    Session session(bytes, 4, 1002, RM64_CLASSIC_ST_MANUAL, true);
    session.start(origin);
    session.advance(origin + 400000);
    expect(session.snapshot().chart_us == 400000, "1x host projection");
    ok(rm64_classic_set_rate(session.handle, session.context(), origin + 400000, RM64_CLASSIC_RATE_DOUBLE), "set 2x");
    session.advance(origin + 800000);
    expect(session.snapshot().chart_us == 1200000, "2x host projection");
    ok(rm64_classic_pause(session.handle, session.context(), origin + 800000), "pause at projected time");
    const auto paused = session.snapshot();
    expect(rm64_classic_advance(session.handle, paused.context, origin + 1100000) == RM64_CLASSIC_INVALID_STATE &&
               same_snapshot(paused, session.snapshot()) && paused.chart_us == 1200000,
           "pause freezes state for 300 ms of host time");
    ok(rm64_classic_begin_reverse(session.handle, paused.context, origin + 1100000, RM64_CLASSIC_RATE_HALF),
       "begin half-speed reverse");
    session.advance(origin + 1500000);
    const auto reverse = session.snapshot();
    expect(reverse.phase == RM64_CLASSIC_REVERSING && reverse.rate == RM64_CLASSIC_RATE_HALF &&
               reverse.chart_us == 1000000 && same_stats(reverse.stats, paused.stats) &&
               reverse.latest_event == paused.latest_event && reverse.miss_to_great == paused.miss_to_great &&
               reverse.super_time_remaining_us == paused.super_time_remaining_us,
           "reverse changes only the playhead while rule state is frozen");
    const rm64_classic_input reverse_edge{origin + 1500000, 7, 0, RM64_CLASSIC_DOWN};
    expect(rm64_classic_submit_inputs(session.handle, reverse.context, &reverse_edge, 1) ==
               RM64_CLASSIC_INVALID_STATE, "reverse refuses input");
    ok(rm64_classic_end_reverse(session.handle, reverse.context, origin + 1500000), "rebuild at reverse cursor");
    const auto rebuilt = session.snapshot();
    expect(rebuilt.phase == RM64_CLASSIC_PAUSED && rebuilt.chart_us == 1000000 &&
               rebuilt.rate == RM64_CLASSIC_RATE_DOUBLE && rebuilt.context.timeline_generation == 2,
           "ending reverse rebuilds in a new generation and waits paused");
    ok(rm64_classic_resume(session.handle, rebuilt.context, origin + 1800000), "resume after reverse and pause");
    session.advance(origin + 1850000);
    expect(session.snapshot().chart_us == 1100000, "resume reanchors 2x without counting paused time");
    ok(rm64_classic_begin_reverse(session.handle, session.context(), origin + 1850000, RM64_CLASSIC_RATE_DOUBLE),
       "second reverse");
    session.advance(origin + 2850000);
    expect(session.snapshot().chart_us == 0, "reverse clamps at chart zero");

    Session fractional(bytes, 4, 0, RM64_CLASSIC_ST_OFF, true);
    fractional.start(origin);
    ok(rm64_classic_set_rate(fractional.handle, fractional.context(), origin, RM64_CLASSIC_RATE_HALF), "set half");
    fractional.advance(origin + 1);
    expect(fractional.snapshot().chart_us == 0, "half-microsecond projection floors for display");
    ok(rm64_classic_set_rate(fractional.handle, fractional.context(), origin + 1, RM64_CLASSIC_RATE_DOUBLE), "set 2x with remainder");
    fractional.advance(origin + 2);
    expect(fractional.snapshot().chart_us == 2, "rate change preserves the remainder");
    ok(rm64_classic_set_rate(fractional.handle, fractional.context(), origin + 2, RM64_CLASSIC_RATE_HALF), "set half again");
    fractional.advance(origin + 3);
    expect(fractional.snapshot().chart_us == 3, "retained half-microseconds carry across commands");
    ok(rm64_classic_pause(fractional.handle, fractional.context(), origin + 400003), "pause with host time between advances");
    expect(fractional.snapshot().chart_us == 200003, "pause projects time before freezing");
    ok(rm64_classic_resume(fractional.handle, fractional.context(), origin + 900003), "resume half speed");
    fractional.advance(origin + 1300003);
    expect(fractional.snapshot().chart_us == 400003, "positive half speed after pause");
    fractional.advance(origin + 1300004);
    ok(rm64_classic_begin_reverse(fractional.handle, fractional.context(), origin + 1300004, RM64_CLASSIC_RATE_HALF),
       "start reverse with a half-microsecond remainder");
    ok(rm64_classic_end_reverse(fractional.handle, fractional.context(), origin + 1300004),
       "return from reverse without moving");
    ok(rm64_classic_resume(fractional.handle, fractional.context(), origin + 1300004), "resume exact position");
    fractional.advance(origin + 1300005);
    expect(fractional.snapshot().chart_us == 400004, "direction change retains the half-microsecond remainder");

    for (const auto rate : {RM64_CLASSIC_RATE_HALF, RM64_CLASSIC_RATE_DOUBLE}) {
        Session window(imd({{0, 1000, 0, 0}, {0, 1500, 1, 0}}), 4, 0, RM64_CLASSIC_ST_OFF, true);
        window.start(origin);
        ok(rm64_classic_set_rate(window.handle, window.context(), origin, rate), "set practice judgement rate");
        const auto target_host = origin + 2000000 / rate;
        window.inputs({{target_host + 40000, 1, 0, RM64_CLASSIC_DOWN}});
        window.advance(target_host + 40000);
        const auto hit = window.snapshot();
        rm64_classic_event event{};
        rm64_classic_event_page page{};
        ok(rm64_classic_read_events(window.handle, hit.context, 0, &event, 1, &page), "read rate-window event");
        const auto half = rate == RM64_CLASSIC_RATE_HALF;
        expect(page.written == 1 && event.raw_grade == (half ? 0 : 3) &&
                   event.raw_distance_ms == (half ? 20 : 80) &&
                   event.source_stamp_us == (half ? 1020000 : 1080000),
               "the same 40ms host error projects to 20ms at 0.5x and 80ms at 2x");
        window.advance(target_host + 40000);
        expect(same_snapshot(hit, window.snapshot()), "repeat host timestamp must not add a rule update");
    }
}

void hold_update_grid() {
    Session session(imd({{2, 1000, 0, 500}, {0, 2000, 1, 0}}));
    session.start();
    session.inputs({{1150000, 0, 0, RM64_CLASSIC_DOWN}});
    session.advance(1150000);
    const auto one = session.snapshot();
    expect(one.latest_event == 1, "an input-time update awards only one overdue Hold segment");
    session.advance(1150000);
    expect(same_snapshot(one, session.snapshot()), "same-time host advance cannot award a second due Hold segment");
    session.advance(1150001);
    expect(session.snapshot().latest_event == 1, "irregular host advance before grid boundary does not tick Hold");
    session.advance(1158287); // 139 * 8333.
    expect(session.snapshot().latest_event == 2, "next rule update awards the next Hold segment");
}

void replay_role_and_super_time() {
    const auto bytes = imd({{0, 100, 0, 0}, {0, 200, 1, 0}, {0, 500, 2, 0}, {0, 850, 3, 0},
                            {0, 1300, 0, 0}, {0, 2100, 1, 0}, {0, 2400, 2, 0}});
    Session session(bytes, 4, 1002, RM64_CLASSIC_ST_MANUAL, true);
    session.start();
    const auto tap = [&session](std::int64_t host, int lane) {
        session.inputs({{host, 0, lane, RM64_CLASSIC_DOWN}});
        session.advance(host);
        session.inputs({{host, 0, lane, RM64_CLASSIC_UP}});
    };
    tap(100000, 0);
    tap(200000, 1);
    session.advance(300000);
    expect(session.snapshot().super_time_ready == 1, "two genuine hits charge manual ST");
    ok(rm64_classic_request_super_time(session.handle, session.context()), "activate manual ST");
    session.advance(800000);
    const auto prefix = session.snapshot();
    expect(prefix.stats.score == 600 && prefix.miss_to_great == 11 && prefix.super_time_starts == 1 &&
               prefix.super_time_protections == 1 && prefix.latest_event == 3, "prefix includes a saved Miss");
    tap(850000, 3);
    session.advance(1100000);
    const auto first = session.snapshot();
    expect(first.stats.score == 800 && first.super_time_protections == 2 && first.latest_event == 4,
           "old suffix scores once");
    ok(rm64_classic_begin_reverse(session.handle, first.context, 1100000, RM64_CLASSIC_RATE_DOUBLE),
       "reverse while ST is active");
    const auto reverse_start = session.snapshot();
    session.advance(1250000);
    const auto preview = session.snapshot();
    expect(preview.chart_us == 800000 && same_stats(preview.stats, reverse_start.stats) &&
               preview.miss_to_great == reverse_start.miss_to_great &&
               preview.super_time_starts == reverse_start.super_time_starts &&
               preview.super_time_remaining_us == reverse_start.super_time_remaining_us,
           "reverse browsing preserves active ST timer and the current balances");
    ok(rm64_classic_end_reverse(session.handle, first.context, 1250000), "rebuild prefix before last tap");
    const auto restored = session.snapshot();
    expect(restored.phase == RM64_CLASSIC_PAUSED && restored.chart_us == prefix.chart_us &&
               same_stats(restored.stats, prefix.stats) && restored.miss_to_great == prefix.miss_to_great &&
               restored.super_time_starts == prefix.super_time_starts &&
               restored.super_time_protections == prefix.super_time_protections &&
               restored.super_time_remaining_us == prefix.super_time_remaining_us &&
               restored.event_floor == prefix.latest_event && restored.latest_event == prefix.latest_event,
           "rewind restores score, role debits, ST starts/protections/timer and effect floor");
    rm64_classic_event item{};
    rm64_classic_event_page page{};
    expect(rm64_classic_read_events(session.handle, first.context, 0, &item, 1, &page) == RM64_CLASSIC_STALE_CONTEXT &&
               rm64_classic_resume(session.handle, first.context, 1400000) == RM64_CLASSIC_STALE_CONTEXT,
           "old generation cannot resume or publish old effects");
    ok(rm64_classic_read_events(session.handle, restored.context, 0, &item, 1, &page), "read event floor after rewind");
    expect(page.written == 0 && page.next_cursor == restored.event_floor, "reconstructed events are hidden from consumers");
    expect(rm64_classic_advance(session.handle, restored.context, 1350000) == RM64_CLASSIC_INVALID_STATE &&
               same_snapshot(restored, session.snapshot()), "active ST timer remains frozen during pause");
    ok(rm64_classic_resume(session.handle, restored.context, 1400000), "resume restored prefix");
    tap(1450000, 3);
    session.advance(1700000);
    const auto again = session.snapshot();
    expect(same_stats(again.stats, first.stats) && again.miss_to_great == first.miss_to_great &&
               again.super_time_remaining_us == first.super_time_remaining_us &&
               again.super_time_starts == 1 && again.super_time_protections == first.super_time_protections,
           "same suffix reproduced without repeated score or skill use");
    ok(rm64_classic_read_events(session.handle, again.context, 0, &item, 1, &page), "read first new branch event");
    expect(page.written == 1 && page.latest_event == 4 && page.next_cursor == 4 &&
               item.note_id == 3 && item.context.timeline_generation == again.context.timeline_generation,
           "only the new suffix publishes an effect");
}

void replay_dream_girl_repair() {
    const auto bytes = imd({{2, 300, 0, 750}, {0, 1800, 1, 0}, {0, 2500, 2, 0}});
    Session session(bytes, 4, 1017, RM64_CLASSIC_ST_OFF, true);
    session.start();
    session.advance(900000);
    std::uint32_t completed = 0;
    ok(rm64_classic_get_natural_hold_tail_complete(session.handle, 0, &completed), "read incomplete repaired Hold");
    expect(completed == 0, "repair keeps its remaining subdivisions visible");
    const auto prefix = session.snapshot();
    expect(prefix.hold_repairs == 99998 && prefix.stats.grades[0] > 0 && prefix.stats.grades[0] < 7,
           "1017 has an active per-segment Hold repair at the cut");
    session.advance(1500000);
    const auto original = session.snapshot();
    expect(original.hold_repairs == 99998 && original.stats.grades[0] == 7, "repair completes all seven segments");
    ok(rm64_classic_get_natural_hold_tail_complete(session.handle, 0, &completed), "read completed repaired Hold");
    expect(completed == 1, "last repair subdivision hides the finished Hold");
    ok(rm64_classic_seek(session.handle, original.context, 1500000, 900000), "rewind into a scheduled repair");
    const auto rewind = session.snapshot();
    ok(rm64_classic_get_natural_hold_tail_complete(session.handle, 0, &completed), "read rewound repaired Hold");
    expect(completed == 0, "the completion flag rewinds with its judgement");
    expect(same_stats(prefix.stats, rewind.stats) && prefix.hold_repairs == rewind.hold_repairs &&
               prefix.grade_protection == rewind.grade_protection && rewind.event_floor == prefix.latest_event,
           "repair quota and existing scores rebuild exactly");
    ok(rm64_classic_resume(session.handle, rewind.context, 2000000), "resume scheduled repair");
    session.advance(2600000);
    const auto repeated = session.snapshot();
    expect(same_stats(original.stats, repeated.stats) && original.hold_repairs == repeated.hold_repairs &&
               original.grade_protection == repeated.grade_protection &&
               original.latest_event == repeated.latest_event, "remaining segments complete without another repair charge");
}

void practice_hold_and_slide_boundaries() {
    const auto bytes = imd({{2, 500, 0, 800}, {0x62, 800, 1, 300}, {0x21, 1100, 1, 1},
                            {0xa2, 1100, 2, 250}, {0, 1200, 3, 0}, {0, 1500, 4, 0}});
    Session session(bytes, 6, 0, RM64_CLASSIC_ST_OFF, true);
    session.start();
    session.inputs({{500000, 0, 0, RM64_CLASSIC_DOWN}});
    session.advance(900000);
    const auto held = session.snapshot();
    expect(held.stats.grades[0] == 4, "actual Hold progress before backward seek");
    session.advance(950000);
    ok(rm64_classic_seek(session.handle, held.context, 950000, 900000), "backward seek within physical Hold");
    const auto cut = session.snapshot();
    expect(same_stats(cut.stats, held.stats) && cut.event_floor == held.latest_event, "Hold prefix is restored");
    ok(rm64_classic_resume(session.handle, cut.context, 1000000), "resume before future jump");
    session.advance(1125000);
    expect(session.snapshot().stats.grades[0] == held.stats.grades[0], "restored Hold requires a new physical touch");
    ok(rm64_classic_seek(session.handle, session.context(), 1125000, 1200000), "forward jump into practice segment");
    const auto fresh = session.snapshot();
    expect(fresh.practice == 1 && fresh.segment_start_us == 1200000 && fresh.stats.quota == 2 &&
               fresh.stats.score == 0 && fresh.stats.grades[5] == 0 && fresh.latest_event == 0,
           "new segment excludes past notes from all statistics");
    std::array<rm64_classic_note, 6> notes{};
    std::uint32_t count = 0;
    ok(rm64_classic_read_notes(session.handle, 0, notes.data(), 6, &count), "read practice segment note state");
    expect(count == 6 && notes[0].state == RM64_CLASSIC_FINISHED && notes[1].state == RM64_CLASSIC_FINISHED &&
               notes[2].state == RM64_CLASSIC_FINISHED && notes[3].state == RM64_CLASSIC_FINISHED &&
               notes[4].state == RM64_CLASSIC_WAITING && notes[5].state == RM64_CLASSIC_WAITING,
           "overlapping Hold and Slide are excluded in full, at-target Tap remains playable");
    ok(rm64_classic_resume(session.handle, fresh.context, 2000000), "resume forward jump");
    session.inputs({{2000000, 8, 3, RM64_CLASSIC_DOWN}});
    session.advance(2000000);
    expect(session.snapshot().stats.score == 200, "first note exactly at segment origin");
    session.advance(3800000);
    const auto final = session.result();
    expect(final.outcome == RM64_CLASSIC_OUTCOME_COMPLETE && final.eligible_for_local_record == 0 &&
               final.final.stats.grades[0] == 1 && final.final.stats.grades[5] == 1 &&
               final.final.stats.quota == 2, "practice result is complete with segment stats and remains ineligible");
}

void judge_clock(const Session& session, std::int64_t expected, std::int32_t offset) {
    std::int64_t judge = -1;
    std::int32_t actual = 999;
    ok(rm64_classic_get_judge_clock(session.handle, &judge, &actual), "read separate judgement clock");
    expect(judge == expected && actual == offset, "media minus exact persisted offset");
}

void offset_hold_slide_and_result() {
    for (const auto offset : {-200, 0, 200}) {
        Session session(imd({{2, 1000, 0, 500}, {1, 2200, 1, 1}}));
        ok(rm64_classic_set_judge_offset(session.handle, session.context(), 0, offset), "Hold/Slide offset");
        session.start();
        const std::int64_t delta = offset * 1000;
        session.inputs({{1000000 + delta, 1, 0, RM64_CLASSIC_DOWN}});
        session.advance(1000000 + delta);
        rm64_classic_hold_effects effects{};
        ok(rm64_classic_get_hold_effects(session.handle, &effects), "offset Hold effect");
        expect(effects.count == 1 && effects.effects[0].started_us == 1000000 + delta,
               "Hold actor start remains media time");
        session.advance(1600000 + delta);
        expect(session.snapshot().stats.grades[0] == 5, "global offset does not replace Hold subdivision offset");
        session.inputs({{1600000 + delta, 1, 0, RM64_CLASSIC_UP},
                        {2200000 + delta, 2, 1, RM64_CLASSIC_DOWN}});
        session.advance(2200000 + delta);
        session.inputs({{2250000 + delta, 2, 2, RM64_CLASSIC_MOVE}});
        session.advance(2250000 + delta);
        expect(session.snapshot().stats.grades[1] == 1, "Slide MOVE uses judge clock once");
        session.advance(2475000 + delta);
        ok(rm64_classic_acknowledge_full_combo(session.handle, session.context()), "offset finish ACK");
        session.advance(3000000 + delta - 1);
        session.not_ready();
        session.advance(3000000 + delta);
        const auto result = session.result();
        expect(result.chart_us == 3000000 + delta && result.final.stats.grades[0] == 5 &&
                   result.final.stats.grades[1] == 1, "offset natural completion retains media timestamp");
        judge_clock(session, 3000000, offset);
        frozen(session);
        expect(rm64_classic_set_judge_offset(session.handle, session.context(), session.snapshot().host_us, 0) ==
                   RM64_CLASSIC_INVALID_STATE, "offset cannot mutate frozen result");
    }

    for (const auto offset : {-200, 200}) {
        Session session(imd({{2, 1000, 0, 800}, {0, 2400, 1, 0}}));
        session.start();
        session.inputs({{1000000, 1, 0, RM64_CLASSIC_DOWN}});
        session.advance(1300000);
        ok(rm64_classic_pause(session.handle, session.context(), 1300000), "pause active Hold");
        const auto before = session.snapshot();
        ok(rm64_classic_set_judge_offset(session.handle, before.context, 1400000, offset), "Hold pause offset");
        ok(rm64_classic_resume(session.handle, before.context, 1500000), "Hold resume");
        session.advance(2200000);
        expect(session.snapshot().latest_event == before.latest_event && same_stats(session.snapshot().stats, before.stats),
               "pause-cleared Hold never replays committed subdivisions after either clock shift");
    }

    // An already running Dream Girl repair keeps its segment and spent skill budget.
    // This is a host no-replay contract; original mid-repair offset timing is not captured.
    for (const auto offset : {-200, 200}) {
        Session session(imd({{2, 1000, 0, 800}, {0, 2400, 1, 0}}), 4, 1017);
        session.start();
        session.inputs({{1000000, 1, 0, RM64_CLASSIC_DOWN}});
        session.advance(1000000);
        session.inputs({{1100000, 1, 0, RM64_CLASSIC_UP}});
        ok(rm64_classic_pause(session.handle, session.context(), 1100000), "pause existing repair");
        const auto before = session.snapshot();
        ok(rm64_classic_set_judge_offset(session.handle, before.context, 1100000, offset), "repair offset");
        expect(same_snapshot(before, session.snapshot()), "offset itself never spends repair budget");
        ok(rm64_classic_resume(session.handle, before.context, 1100000), "repair resume");
        session.advance(2100000);
        std::array<rm64_classic_event, 16> events{};
        rm64_classic_event_page page{};
        ok(rm64_classic_read_events(session.handle, before.context, 0, events.data(), 16, &page), "repair events");
        std::uint32_t next_segment = 0;
        for (std::uint32_t i = 0; i < page.written; ++i) {
            expect(events[i].note_id == 0 && events[i].segment == next_segment++, "repair segments never duplicate or rewind");
        }
        expect(page.written == 7 && session.snapshot().hold_repairs == before.hold_repairs,
               "all seven original Hold units commit once, with no extra role debit");
    }
}

void paused_judge_offset() {
    // Both endpoints and a legacy non-grid cold read shift a genuine tap centre.
    for (const auto offset : {-200, -15, 0, 15, 200}) {
        Session session(imd({{0, 1000, 0, 0}, {0, 2200, 1, 0}}));
        ok(rm64_classic_set_judge_offset(session.handle, session.context(), 0, offset), "cold-read offset");
        judge_clock(session, -offset * 1000, offset);
        session.start(7000000);
        const std::int64_t media = 1000000 + offset * 1000;
        session.inputs({{7000000 + media, 1, 0, RM64_CLASSIC_DOWN}});
        session.advance(7000000 + media);
        expect(session.snapshot().stats.grades[0] == 1 && session.snapshot().chart_us == media,
               "offset changes judgment centre, not media position");
        rm64_classic_event event{};
        rm64_classic_event_page page{};
        ok(rm64_classic_read_events(session.handle, session.context(), 0, &event, 1, &page), "offset event");
        expect(page.written == 1 && event.chart_us == media && event.source_stamp_us == media &&
                   event.raw_distance_ms == 0, "ABI event clocks retain media semantics");
        judge_clock(session, 1000000, offset);
    }

    // Original primary window (-200,+200], with offset applied to DOWN and expiration.
    for (const auto offset : {-200, 200}) {
        for (const auto error : {-200000, -199000, 200000, 201000}) {
            Session session(imd({{0, 1000, 0, 0}, {0, 2400, 1, 0}}));
            session.start();
            ok(rm64_classic_pause(session.handle, session.context(), 500000), "pause before boundary");
            const auto before = session.snapshot();
            ok(rm64_classic_set_judge_offset(session.handle, before.context, 600000, offset), "paused boundary offset");
            expect(session.snapshot().chart_us == before.chart_us && session.snapshot().latest_event == 0,
                   "offset setter does not seek or judge");
            ok(rm64_classic_resume(session.handle, session.context(), 700000), "resume boundary");
            const std::int64_t media = 1000000 + offset * 1000 + error;
            const auto host = media + 200000;
            session.inputs({{host, 1, 0, RM64_CLASSIC_DOWN}});
            session.advance(host);
            rm64_classic_event event{};
            rm64_classic_event_page page{};
            ok(rm64_classic_read_events(session.handle, session.context(), 0, &event, 1, &page), "boundary event");
            if (error == -200000) {
                expect(page.written == 0, "negative 200ms boundary excluded");
            } else {
                expect(page.written == 1 && event.raw_grade == (error == 201000 ? 5 : 4),
                       "positive 200ms included; timeout strictly later");
            }
        }
    }

    Session session(imd({{0, 100, 0, 0}, {0, 200, 1, 0}, {0, 500, 2, 0},
                         {0, 1300, 3, 0}, {0, 2100, 0, 0}}), 4, 1002, RM64_CLASSIC_ST_MANUAL);
    session.start();
    for (int i = 1; i <= 2; ++i) {
        session.inputs({{i * 100000, 1, i - 1, RM64_CLASSIC_DOWN}});
        session.advance(i * 100000);
        session.inputs({{i * 100000, 1, i - 1, RM64_CLASSIC_UP}});
    }
    ok(rm64_classic_request_super_time(session.handle, session.context()), "ST before offset");
    session.advance(800000); // role/ST has already committed a real timeout.
    ok(rm64_classic_pause(session.handle, session.context(), 800000), "pause with committed role/ST");
    const auto before = session.snapshot();
    std::array<rm64_classic_event, 16> events{};
    rm64_classic_event_page page{};
    ok(rm64_classic_read_events(session.handle, before.context, 0, events.data(), 16, &page), "prefix events");
    const auto prefix_count = page.written;
    for (const auto offset : {10, -10, 200, -200, 15, 25, 195, 200, -195, -200, 0}) {
        ok(rm64_classic_set_judge_offset(session.handle, before.context, 900000, offset), "paused sequence");
        auto expected = before;
        expected.host_us = 900000;
        expect(same_snapshot(expected, session.snapshot()), "offset preserves score, role, ST, event floor and generation");
        judge_clock(session, 800000 - offset * 1000, offset);
    }
    for (const auto invalid : {-201, 201, INT32_MIN, INT32_MAX}) {
        expect(rm64_classic_set_judge_offset(session.handle, before.context, 900000, invalid) ==
                   RM64_CLASSIC_INVALID_ARGUMENT, "out of range rejected explicitly");
    }
    expect(rm64_classic_set_judge_offset(session.handle, before.context, 899999, 20) ==
               RM64_CLASSIC_CLOCK_ORDER, "offset cannot rewind host");
    auto stale = before.context;
    ++stale.timeline_generation;
    expect(rm64_classic_set_judge_offset(session.handle, stale, 900000, 20) ==
               RM64_CLASSIC_STALE_CONTEXT, "stale offset rejected");
    ok(rm64_classic_resume(session.handle, before.context, 1000000), "resume offset sequence");
    expect(rm64_classic_set_judge_offset(session.handle, before.context, 1000000, 10) ==
               RM64_CLASSIC_INVALID_STATE, "playing offset rejected");
    session.advance(1200000);
    ok(rm64_classic_pause(session.handle, before.context, 1200000), "settle ST at exact media sample");
    const auto after = session.snapshot();
    expect(after.latest_event == before.latest_event && same_stats(after.stats, before.stats) &&
               after.miss_to_great == before.miss_to_great &&
               after.super_time_starts == before.super_time_starts &&
               after.super_time_protections == before.super_time_protections &&
               before.super_time_remaining_us - after.super_time_remaining_us == 200000,
           "past notes never replay; ST counts monotonic media elapsed only");
    std::array<rm64_classic_event, 16> repeated{};
    ok(rm64_classic_read_events(session.handle, before.context, 0, repeated.data(), 16, &page), "prefix after offset");
    expect(page.written == prefix_count, "offset did not append historical events");
    for (std::uint32_t i = 0; i < page.written; ++i)
        expect(same_event(events[i], repeated[i]), "offset rewrote committed event");

    Session practice(imd({{0, 1000, 0, 0}}), 4, 0, RM64_CLASSIC_ST_OFF, true);
    expect(rm64_classic_set_judge_offset(practice.handle, practice.context(), 0, 10) ==
               RM64_CLASSIC_INVALID_STATE, "nonzero practice requires a separate replay contract");
    ok(rm64_classic_set_judge_offset(practice.handle, practice.context(), 0, 0), "neutral practice unchanged");
    expect(rm64_classic_get_judge_clock(nullptr, nullptr, nullptr) == RM64_CLASSIC_INVALID_ARGUMENT,
           "judge getter pointer contract");
}

void life_refill_only_consumes_on_final_low_life_miss() {
    const auto bytes = imd({{0, 500, 0, 0}, {0, 1000, 0, 0}, {0, 1500, 0, 0}, {0, 2000, 0, 0},
        {0, 2500, 0, 0}, {0, 3000, 0, 0}, {0, 3500, 0, 0}, {0, 4000, 0, 0}, {0, 4500, 0, 0},
        {0, 5000, 0, 0}, {0, 5500, 0, 0}, {0, 6000, 0, 0}, {0, 6500, 0, 0}, {0, 7000, 0, 0},
        {0, 7500, 0, 0}, {0, 8000, 0, 0}, {0, 8500, 0, 0}, {0, 9000, 0, 0}}, 10000);
    for (const std::uint32_t keys : {4, 5, 6}) {
        Session stock(bytes, keys);
        Session armed(bytes, keys, 0, RM64_CLASSIC_ST_OFF, false, 2);
        Session converted(bytes, keys, 1017, RM64_CLASSIC_ST_OFF, false, 2);
        for (auto session : {&stock, &armed, &converted}) {
            session->start();
            session->advance(4300000);
            std::int64_t marker = -1;
            expect(rm64_classic_get_life_refill(session->handle, &marker) == RM64_CLASSIC_NOT_READY && marker == -1,
                   "refill before the first low-life Miss");
            session->advance(4800000);
        }
        expect(stock.snapshot().stats.life == 1450 && stock.snapshot().stats.grades[5] == 9,
               "without item a threshold Miss still drains HP");
        expect(armed.snapshot().stats.life == 10000 && armed.snapshot().stats.grades[5] == 9,
               "item refills after damage without changing Miss or score");
        expect(converted.snapshot().stats.grades[5] == 0, "Dream Girl changes final judgement");
        std::int64_t at = -1;
        expect(rm64_classic_get_life_refill(converted.handle, &at) == RM64_CLASSIC_NOT_READY,
               "raw Miss converted into a Perfect cannot spend the item");
        ok(rm64_classic_get_life_refill(armed.handle, &at), "refill HUD marker");
        expect(at > 4500000 && at <= 4800000, "refill marker is on the scoring chart clock");
        ok(rm64_classic_pause(armed.handle, armed.context(), 4800000), "pause at refill");
        ok(rm64_classic_resume(armed.handle, armed.context(), 5800000), "resume at refill");
        armed.advance(10300000);
        std::int64_t after = 0;
        ok(rm64_classic_get_life_refill(armed.handle, &after), "refill marker after next threshold");
        expect(at == after && armed.snapshot().stats.life == 1450 && armed.snapshot().stats.grades[5] == 18,
               "second threshold does not consume the same item again");
    }
}

std::vector<Row> tap_series(std::uint32_t count) {
    std::vector<Row> rows;
    for (std::uint32_t i = 1; i <= count; ++i) rows.push_back({0, i * 500, 0, 0});
    return rows;
}

void configure_items(Session& session, std::initializer_list<std::uint32_t> ids) {
    ok(rm64_classic_configure_items(session.handle, session.context(), ids.begin(),
        static_cast<std::uint32_t>(ids.size())), "configure pre-start item loadout");
}

void tap_at(Session& session, std::int64_t host_us) {
    session.inputs({{host_us, 0, 0, RM64_CLASSIC_DOWN}});
    session.advance(host_us);
    session.inputs({{host_us, 0, 0, RM64_CLASSIC_UP}});
}

void configure_local_items_boundary() {
    const auto bytes = imd_rows(tap_series(10), 6000);
    Session session(bytes);
    const auto before = session.snapshot();
    configure_items(session, {1});
    auto selected = std::uint32_t{10};
    ok(rm64_classic_configure_items(session.handle, before.context, &selected, 1), "replace the full selection");
    selected = 1;
    for (const std::uint32_t unsupported : {0, 3, 4, 5, 7, 8, 9, 11}) {
        const std::uint32_t invalid[]{6, unsupported};
        expect(rm64_classic_configure_items(session.handle, before.context, invalid, 2) == RM64_CLASSIC_INVALID_ARGUMENT,
               "unsupported item rejects the entire selection");
    }
    const std::uint32_t duplicate[]{6, 6};
    expect(rm64_classic_configure_items(session.handle, before.context, duplicate, 2) == RM64_CLASSIC_INVALID_ARGUMENT &&
           rm64_classic_configure_items(session.handle, before.context, nullptr, 1) == RM64_CLASSIC_INVALID_ARGUMENT &&
           rm64_classic_configure_items(session.handle, before.context, &selected, 5) == RM64_CLASSIC_INVALID_ARGUMENT,
           "duplicate, missing array and oversized loadouts");
    auto stale = before.context;
    ++stale.timeline_generation;
    expect(rm64_classic_configure_items(session.handle, stale, &selected, 1) == RM64_CLASSIC_STALE_CONTEXT &&
           same_snapshot(before, session.snapshot()), "configuration keeps the prepared timeline and identity");
    ok(rm64_classic_start_with_preroll(session.handle, before.context, 0, 100000), "start with configured preroll");
    expect(rm64_classic_configure_items(session.handle, before.context, &selected, 1) == RM64_CLASSIC_INVALID_STATE,
           "preroll is already started");
    ok(rm64_classic_pause(session.handle, before.context, 100000), "pause configured session");
    expect(rm64_classic_configure_items(session.handle, before.context, nullptr, 0) == RM64_CLASSIC_INVALID_STATE,
           "paused phase cannot alter item uses");
    ok(rm64_classic_resume(session.handle, before.context, 100000), "resume configured session");
    session.advance(6100000);
    expect(session.result().final.stats.grades[4] == 9 && session.result().final.stats.grades[5] == 1,
           "a failed replacement and a changed caller buffer leave the copied THING10 loadout intact");
    expect(rm64_classic_configure_items(session.handle, before.context, nullptr, 0) == RM64_CLASSIC_INVALID_STATE,
           "terminal phase cannot alter item uses");

    Session cleared(bytes, 4, 0, RM64_CLASSIC_ST_OFF, false, 2);
    configure_items(cleared, {});
    cleared.start();
    cleared.advance(4800000);
    std::int64_t refill = -1;
    expect(cleared.snapshot().stats.life == 1450 &&
           rm64_classic_get_life_refill(cleared.handle, &refill) == RM64_CLASSIC_NOT_READY,
           "empty loadout clears the legacy prepare seed");

    auto rejected_config = config();
    rm64_classic_session* handle = nullptr;
    for (const std::uint32_t id : {1, 6, 10}) {
        expect(rm64_classic_prepare_with_item(&rejected_config, bytes.data(), bytes.size(), id, &handle, nullptr) ==
                   RM64_CLASSIC_INVALID_ARGUMENT && handle == nullptr,
               "legacy single-item prepare retains its 0/2 input contract");
    }
}

void local_item_grade_pools() {
    const auto bytes = imd_rows(tap_series(13), 7000);
    struct Case {
        std::initializer_list<std::uint32_t> ids;
        std::uint32_t perfect_2;
        std::uint32_t great;
    };
    for (const Case test : {Case{{1}, 0, 3}, Case{{10}, 0, 9}, Case{{10, 1}, 0, 12},
                           Case{{6}, 0, 0}, Case{{6, 10, 2, 1}, 5, 7}}) {
        Session session(bytes);
        configure_items(session, test.ids);
        session.start();
        session.advance(6800000);
        const auto value = session.snapshot();
        expect(value.stats.grades[2] == test.perfect_2 && value.stats.grades[4] == test.great &&
               value.stats.grades[5] == 13 - test.perfect_2 - test.great &&
               value.stats.score == 173 * test.perfect_2 + 80 * test.great, "miss item pools and exact grade base score");
        std::array<rm64_classic_event, 13> events{};
        rm64_classic_event_page page{};
        ok(rm64_classic_read_events(session.handle, value.context, 0, events.data(), events.size(), &page),
           "read item judgement events");
        expect(page.written == events.size(), "item conversion still publishes exactly one event per raw Miss");
        for (std::uint32_t i = 0; i < events.size(); ++i) {
            const int expected = i < test.perfect_2 ? 2 : i < test.perfect_2 + test.great ? 4 : 5;
            expect(events[i].raw_grade == 5 && events[i].final_grade == expected &&
                   !(events[i].flags & RM64_CLASSIC_EVENT_ROLE), "item conversions preserve raw grade and have no role flag");
        }
    }

    Session great(imd_rows(tap_series(6), 3500));
    configure_items(great, {6});
    great.start();
    for (std::int64_t i = 1; i <= 6; ++i) tap_at(great, i * 500000 + 150000);
    const auto score = great.snapshot().stats;
    expect(score.grades[2] == 5 && score.grades[4] == 1 && score.score == 5 * 173 + 80,
           "natural Great uses THING6 five times, then remains Great");
}

void local_items_and_role_contributions() {
    const auto bytes = imd({{0, 500, 0, 0}}, 1000);
    struct Case {
        std::initializer_list<std::uint32_t> ids;
        int grade;
        int points;
        std::uint32_t consumed_role;
        std::uint32_t perfect;
        std::uint32_t miss;
    };
    for (const Case test : {Case{{1}, 3, 163, 1u << 9, 1, 0}, Case{{1, 6}, 2, 173, 0, 0, 0},
                           Case{{6}, 2, 173, 1u << 8, 0, 1}}) {
        Session session(bytes, 4, 1003);
        configure_items(session, test.ids);
        session.start();
        session.advance(800000);
        rm64_classic_event event{};
        rm64_classic_event_page page{};
        const auto context = session.context();
        ok(rm64_classic_read_events(session.handle, context, 0, &event, 1, &page), "read role/item judgement");
        std::uint32_t consumed = 0;
        ok(rm64_classic_get_event_skill_mask(session.handle, context, event.sequence, &consumed), "role consumption mask");
        expect(page.written == 1 && event.raw_grade == 5 && event.final_grade == test.grade &&
               consumed == test.consumed_role && !!(event.flags & RM64_CLASSIC_EVENT_ROLE) == (consumed != 0),
               "item and character stages spend only the quotas that acted");
        ok(rm64_classic_acknowledge_full_combo(session.handle, context), "ack converted full combo");
        session.advance(1000000);
        std::uint32_t perfect = 0, miss = 0;
        ok(rm64_classic_get_result_role_contributions(session.handle, &perfect, &miss), "read role contribution");
        expect(perfect == test.perfect && miss == test.miss && session.result().final.stats.score == test.points,
               "only role conversions contribute to the character result");
    }
}

void local_items_and_super_time() {
    const auto bytes = imd({{0, 100, 0, 0}, {0, 200, 0, 0}, {0, 300, 0, 0}, {0, 800, 0, 0},
        {0, 1200, 0, 0}, {0, 11000, 0, 0}, {0, 11500, 0, 0}, {0, 12000, 0, 0},
        {0, 12500, 0, 0}, {0, 13000, 0, 0}, {0, 14000, 0, 0}, {0, 14500, 0, 0}, {0, 15000, 0, 0}}, 16000);
    for (const auto role : {0u, 1003u}) {
        Session session(bytes, 4, role, RM64_CLASSIC_ST_MANUAL);
        configure_items(session, role == 0 ? std::initializer_list<std::uint32_t>{1, 6} :
            std::initializer_list<std::uint32_t>{6});
        session.start();
        for (const auto beat : {100000, 200000, 300000}) tap_at(session, beat);
        ok(rm64_classic_request_super_time(session.handle, session.context()), "activate ST for item gate");
        tap_at(session, 950000);
        session.advance(1500000);
        const auto protected_hits = session.snapshot();
        expect(protected_hits.stats.grades[0] == 5 && protected_hits.super_time_protections == 2,
               "ST protects an incoming Great and a rescued Miss");
        for (const auto beat : {11000000, 11500000, 12000000, 12500000, 13000000}) tap_at(session, beat + 150000);
        const auto after = session.snapshot();
        expect(after.stats.grades[2] == (role == 0 ? 4u : 5u) && after.stats.grades[4] == (role == 0 ? 1u : 0u),
               "only the item-rescued ST Miss spends THING6, not the raw Great or the role-rescued ST Miss");
        if (role == 0) {
            session.advance(15300000);
            const auto exhausted = session.snapshot().stats;
            expect(exhausted.grades[4] == 3 && exhausted.grades[5] == 1,
                   "the ST Miss spent one of three THING1 uses");
        }
    }
}

void local_refill_includes_role_life_and_preserves_hold_break() {
    auto rows = tap_series(31);
    rows.push_back({2, 16000, 0, 750});
    Session session(imd_rows(rows, 18000), 4, 1008);
    configure_items(session, {2});
    session.start();
    session.advance(15800000);
    std::int64_t refill = -1;
    expect(session.snapshot().stats.max_life == 19000 && session.snapshot().stats.life == 3800 &&
           rm64_classic_get_life_refill(session.handle, &refill) == RM64_CLASSIC_NOT_READY,
           "f32 threshold is strict at exactly 20 percent of the role maximum");
    session.inputs({{16000000, 0, 0, RM64_CLASSIC_DOWN}});
    session.advance(16000000);
    rm64_classic_hold_effects effects{};
    ok(rm64_classic_get_hold_effects(session.handle, &effects), "hold before low-life release");
    expect(effects.count == 1, "hold is active before its release");
    const auto before_release = session.snapshot();
    session.inputs({{16050000, 0, 0, RM64_CLASSIC_UP}});
    const auto after = session.snapshot();
    ok(rm64_classic_get_life_refill(session.handle, &refill), "low-life release consumes THING2");
    ok(rm64_classic_get_hold_effects(session.handle, &effects), "hold effects after refill");
    expect(refill == 16050000 && after.stats.life == 19000 && after.stats.grades[5] == before_release.stats.grades[5] + 1 &&
           after.stats.score == before_release.stats.score && effects.count == 0, "refill keeps committed Miss, score and release");
    session.advance(16800000);
    expect(session.snapshot().latest_event == after.latest_event, "healing does not restart the released Hold");
}

void local_items_replay_keeps_loadout() {
    Session session(imd_rows(tap_series(18), 10000), 4, 0, RM64_CLASSIC_ST_OFF, true);
    configure_items(session, {1, 2, 6});
    session.start();
    session.advance(6300000);
    const auto prefix = session.snapshot();
    std::int64_t refill = -1;
    ok(rm64_classic_get_life_refill(session.handle, &refill), "refill before practice rewind");
    expect(prefix.stats.grades[2] == 3 && prefix.stats.grades[5] == 9 && prefix.stats.life == 10000,
           "prefix spends the grade and refill items");
    session.advance(7300000);
    const auto old_context = session.context();
    ok(rm64_classic_seek(session.handle, old_context, 7300000, 5800000), "rewind before original refill");
    const auto rewind = session.snapshot();
    std::int64_t replayed = -1;
    expect(rewind.stats.grades[2] == 3 && rewind.stats.grades[5] == 8 && rewind.stats.life == 2400 &&
           rewind.event_floor == 11 && rm64_classic_get_life_refill(session.handle, &replayed) == RM64_CLASSIC_NOT_READY,
           "rewind replays item debits through its exact prefix");
    ok(rm64_classic_resume(session.handle, rewind.context, 8000000), "resume before replayed refill");
    session.advance(8500000);
    ok(rm64_classic_get_life_refill(session.handle, &replayed), "refill reproduced on the new branch");
    expect(replayed == refill && same_stats(session.snapshot().stats, prefix.stats),
           "same judgement and life state after the same input prefix");
}

void local_song_preroll() {
    const auto song = imd({{0, 0, 0, 0}, {0, 500, 1, 0}});
    Session session(song);
    const auto context = session.context();
    constexpr std::int64_t started = 1000000;
    constexpr std::int64_t delay = 30000000;
    for (const auto invalid : {-1, 30000001}) {
        expect(rm64_classic_start_with_preroll(session.handle, context, started, invalid) ==
               RM64_CLASSIC_INVALID_ARGUMENT && session.snapshot().phase == RM64_CLASSIC_PREPARED,
               "invalid preroll leaves round prepared");
    }
    ok(rm64_classic_set_judge_offset(session.handle, context, 0, -10), "set judge offset");
    ok(rm64_classic_start_with_preroll(session.handle, context, started, delay), "start max preroll");
    const auto start = session.snapshot();
    expect(start.host_us == started && start.chart_us == -delay && start.duration_us == 3000000 &&
           start.context.timeline_generation == context.timeline_generation && start.latest_event == 0,
           "negative opening position retains engine identity and original duration");
    std::int64_t judge;
    std::int32_t offset;
    ok(rm64_classic_get_judge_clock(session.handle, &judge, &offset), "read negative judge clock");
    expect(judge == -delay + 10000 && offset == -10, "both clocks shift, retaining the judge offset");

    ok(rm64_classic_pause(session.handle, context, started + 10000000), "pause during preroll");
    const auto paused = session.snapshot();
    expect(paused.chart_us == -20000000 && paused.latest_event == 0, "pause settles negative time");
    constexpr std::int64_t resumed = started + 14000000;
    ok(rm64_classic_resume(session.handle, context, resumed), "resume during preroll");
    expect(session.snapshot().chart_us == paused.chart_us, "paused wall time does not count");
    constexpr std::int64_t zero = resumed + 20000000;
    session.inputs({{zero - 15000, 7, 0, RM64_CLASSIC_DOWN},
                    {zero - 9000, 7, 0, RM64_CLASSIC_UP}});
    session.advance(zero - 1);
    expect(session.snapshot().chart_us == -1 && session.snapshot().stats.grades[0] == 1,
           "pending input judges and drains before zero");
    ok(rm64_classic_pause_with_holds(session.handle, context, zero), "freeze exact media zero");
    expect(session.snapshot().chart_us == 0 && session.snapshot().phase == RM64_CLASSIC_PAUSED,
           "zero is an exact frozen position");
    ok(rm64_classic_resume(session.handle, context, zero + 200000), "resume on the audio anchor");
    session.advance(zero + 217000);
    expect(session.snapshot().chart_us == 17000 && session.snapshot().latest_event == 1,
           "anchor wait does not advance either clock or replay the opening hit");

    Session practice(song, 4, 0, RM64_CLASSIC_ST_OFF, true);
    expect(rm64_classic_start_with_preroll(practice.handle, practice.context(), started, 1) ==
           RM64_CLASSIC_INVALID_STATE, "preroll is not a practice transport feature");
    practice.start(started);
}

void complete_fixed_roster_on_all_key_counts() {
    for (const auto keys : {4u, 5u, 6u}) {
        const auto bytes = imd({{0, 1000, 0, 0}, {0, 2000, keys - 1, 0}});
        for (std::uint32_t role = 1001; role <= 1017; ++role) {
            const int grade = role == 1017 ? 0 :
                (role == 1001 || role == 1002 || role == 1014 || role == 1016) ? 4 : 3;
            Session session(bytes, keys, role);
            session.start();
            session.advance(3000000);
            if (session.snapshot().ending == RM64_CLASSIC_ENDING_PENDING) {
                ok(rm64_classic_acknowledge_full_combo(session.handle, session.context()), "roster full-combo ack");
            }
            const auto result = session.result();
            expect(result.role_id == role && result.keys == keys && result.outcome == RM64_CLASSIC_OUTCOME_COMPLETE &&
                result.final.stats.grades[grade] == 2 && result.final.stats.grades[5] == 0,
                "fixed personal role grade and frozen identity");
        }
    }
}

} // namespace

int main() {
    try {
        preparation_and_notes();
        natural_miss_completion();
        duration_before_final_note_end();
        full_combo_completion();
        frozen_role_contributions();
        pause_clears_contacts();
    pause_regrips_holds();
    interleaved_gestures();
    hold_at_final_tempo();
    hold_before_first_tempo();
    visible_note_window_and_consumption();
        tap_hit_visibility_and_same_stamp_input();
        press_on_committed_tick();
        input_window_and_protection();
        pointer_excursions_and_tail_grace();
        natural_hold_tail_visibility();
        missed_hold_gray_feedback();
        structural_repair_precedes_chain_break();
        accepted_fold_hides_only_played_prefix();
        rejected_batches_and_frames();
        event_paging();
        quit_fail_and_isolation();
        clock_controls();
        local_song_preroll();
        hold_update_grid();
        replay_role_and_super_time();
        replay_dream_girl_repair();
        practice_hold_and_slide_boundaries();
        paused_judge_offset();
        offset_hold_slide_and_result();
        configure_local_items_boundary();
        local_item_grade_pools();
        local_items_and_role_contributions();
        local_items_and_super_time();
        local_refill_includes_role_life_and_preserves_hold_break();
        local_items_replay_keeps_loadout();
        life_refill_only_consumes_on_final_low_life_miss();
        complete_fixed_roster_on_all_key_counts();
    } catch (const std::exception& error) {
        std::cerr << "FAIL_CLASSIC_SESSION_ABI_V3: " << error.what() << '\n';
        return 1;
    }
    std::cout << "PASS_CLASSIC_SESSION_ABI_V3\n";
    return 0;
}
