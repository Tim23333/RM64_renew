#include "rm64/papa_session_abi.h"

#include <inttypes.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

/* Keep the 64-bit FFI layout stable for the input, event and result paths. */
_Static_assert(sizeof(rm64_papa_input) == 12 && offsetof(rm64_papa_input, x) == 8, "PaPa input ABI");
_Static_assert(sizeof(rm64_papa_frame_input) == 32 && offsetof(rm64_papa_frame_input, camera_x) == 8,
               "PaPa frame input ABI");
_Static_assert(sizeof(rm64_papa_judgement_event) == 44, "PaPa judgement ABI");
_Static_assert(sizeof(rm64_papa_feedback_batch) == 148 && offsetof(rm64_papa_feedback_batch, rows) == 4,
               "PaPa feedback ABI");
_Static_assert(RM64_PAPA_RESULT_SUMMARY_SIZE == 40, "PaPa original result packet size");
#if UINTPTR_MAX == UINT64_MAX
_Static_assert(sizeof(rm64_papa_setup) == 80 && offsetof(rm64_papa_setup, role) == 20, "PaPa setup ABI");
_Static_assert(sizeof(rm64_papa_event) == 56 && offsetof(rm64_papa_event, value) == 12, "PaPa event ABI");
_Static_assert(sizeof(rm64_papa_snapshot_data) == 64, "PaPa snapshot ABI");
_Static_assert(sizeof(rm64_papa_result) == 96 && offsetof(rm64_papa_result, record_score) == 72,
               "PaPa result ABI");
#endif

#define CHECK(test) do { \
    if (!(test)) { \
        fprintf(stderr, "%s:%d: %s\n", __FILE__, __LINE__, #test); \
        exit(EXIT_FAILURE); \
    } \
} while (0)

/* Target ARM32 0x5292C0, ordinary normal-chart replay, Stage 0x25. */
static const uint8_t original_summary[40] = {
    0x00, 0x00, 0x05, 0xca, 0x12, 0x00, 0x00, 0xca, 0x12, 0x00,
    0x00, 0x77, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
    0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
    0x00, 0x00, 0x77, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
};

typedef struct {
    uint64_t sequence;
    unsigned music_volume, play, pause, resume;
    unsigned heads, segments, early_up, auto_down, auto_up;
    unsigned summary, result_stage;
    int32_t notice_start;
    unsigned notice_events;
} receipt;

static void read_batch(const rm64_papa_session* session, receipt* seen) {
    rm64_papa_event events[8];
    uint32_t count;
    do {
        CHECK(rm64_papa_read_events(session, seen->sequence, events, 8, &count) == RM64_PAPA_OK);
        for (uint32_t i = 0; i < count; ++i) {
            const rm64_papa_event* event = &events[i];
            CHECK(event->sequence == ++seen->sequence);
            switch (event->type) {
                case RM64_PAPA_EVENT_MUSIC_VOLUME:
                    CHECK(event->value.background_volume == 0.95f);
                    ++seen->music_volume;
                    break;
                case RM64_PAPA_EVENT_MUSIC:
                    if (event->value.music == RM64_PAPA_MUSIC_PLAY) ++seen->play;
                    if (event->value.music == RM64_PAPA_MUSIC_PAUSE) ++seen->pause;
                    if (event->value.music == RM64_PAPA_MUSIC_RESUME) ++seen->resume;
                    if (event->value.music == RM64_PAPA_MUSIC_STOP) CHECK(seen->notice_events++ == 1);
                    if (event->value.music == RM64_PAPA_MUSIC_PLAY_ALL_COMBO) CHECK(seen->notice_events++ == 2);
                    break;
                case RM64_PAPA_EVENT_JUDGEMENT:
                    if (event->value.judgement.kind == RM64_PAPA_NOTE_HEAD) ++seen->heads;
                    if (event->value.judgement.kind == RM64_PAPA_NOTE_SEGMENT) ++seen->segments;
                    if (event->value.judgement.kind == RM64_PAPA_NOTE_EARLY_UP) {
                        CHECK(event->value.judgement.raw_grade == 3 && event->value.judgement.note_id == 0);
                        ++seen->early_up;
                    }
                    break;
                case RM64_PAPA_EVENT_DEMO_TOUCH:
                    if (event->value.demonstration.touch.action == RM64_PAPA_DOWN) ++seen->auto_down;
                    if (event->value.demonstration.touch.action == RM64_PAPA_UP) ++seen->auto_up;
                    break;
                case RM64_PAPA_EVENT_NO_MISS_NOTICE:
                    if (event->value.no_miss_notice == RM64_PAPA_NO_MISS_SHOW) {
                        CHECK(seen->notice_events++ == 0);
                        rm64_papa_snapshot_data snapshot;
                        CHECK(rm64_papa_snapshot(session, &snapshot) == RM64_PAPA_OK);
                        seen->notice_start = snapshot.stage_clock_ms;
                    } else {
                        CHECK(event->value.no_miss_notice == RM64_PAPA_NO_MISS_HIDE);
                        CHECK(seen->notice_events++ == 3);
                    }
                    break;
                case RM64_PAPA_EVENT_RESULT_SUMMARY:
                    CHECK(seen->result_stage == 0 && seen->notice_events == 4);
                    CHECK(memcmp(event->value.result_summary, original_summary, sizeof original_summary) == 0);
                    ++seen->summary;
                    break;
                case RM64_PAPA_EVENT_RESULT_STAGE:
                    CHECK(event->value.result_stage == RM64_PAPA_STAGE_RESULT && seen->summary == 1);
                    ++seen->result_stage;
                    break;
                case RM64_PAPA_EVENT_DEMO_GUIDE:
                    CHECK(0 && "ordinary and auto-replay sessions do not publish tutorial actors");
                    break;
            }
        }
    } while (count == 8);
}

typedef struct {
    uint32_t wall_ms;
    unsigned reads;
} role_clock;

static uint32_t read_role_clock(void* context) {
    role_clock* clock = context;
    ++clock->reads;
    return clock->wall_ms;
}

static rm64_papa_session* start(const void* mde, size_t size, uint32_t mode, uint64_t round, receipt* seen,
                                role_clock* clock) {
    rm64_papa_setup setup = {0};
    setup.round_id = round;
    setup.mode = mode;
    setup.selected_song_seconds = 117;
    setup.role.id = 1004;
    setup.role.timing_property_1 = 100;
    CHECK(rm64_papa_setup_role_life(&setup, 150, 60, 0) == RM64_PAPA_OK);
    const rm64_papa_star_setup stars = {1, 3, 72, 18};
    rm64_papa_session* session;
    CHECK(rm64_papa_create(&setup, mde, size, &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_configure_stars(session, &stars) == RM64_PAPA_OK);
    if (clock) {
        CHECK(rm64_papa_configure_role_score_property(session, 25) == RM64_PAPA_OK);
        CHECK(rm64_papa_configure_role_timing_lifetime(session, 1000, 10, read_role_clock, clock) == RM64_PAPA_OK);
    }
    rm64_papa_snapshot_data snapshot;
    CHECK(rm64_papa_snapshot(session, &snapshot) == RM64_PAPA_OK);
    CHECK(snapshot.round_id == round && snapshot.stage_clock_ms == 120 && snapshot.latest_event_sequence == 0);
    CHECK(snapshot.score == 0 && snapshot.miss == 0 && snapshot.combo == 0 && snapshot.life == setup.life.life_capacity);
    rm64_papa_contact_state contact;
    uint32_t count;
    CHECK(rm64_papa_read_contacts(session, 0, &contact, 1, &count) == RM64_PAPA_OK && count == 0);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    read_batch(session, seen);
    CHECK(seen->music_volume == 1 && seen->play == 1 && seen->pause == 1 && seen->sequence == 3);
    return session;
}

static unsigned step(rm64_papa_session* session, receipt* seen, int32_t delta, uint32_t gates,
                     const rm64_papa_input* touches, uint32_t count) {
    rm64_papa_frame_output frame;
    CHECK(rm64_papa_step_chart(session, delta, gates, touches, count, &frame) == RM64_PAPA_OK);
    CHECK(frame.ignored_inputs == 0);
    read_batch(session, seen);
    return frame.gameplay_updated;
}

static void long_frame_during_pair(const void* mde, size_t size) {
    for (unsigned catchup = 0; catchup <= 1; ++catchup) {
        receipt seen = {0};
        rm64_papa_session* session = start(mde, size, RM64_PAPA_ORDINARY, 20 + catchup, &seen, NULL);
        for (unsigned i = 0; i < 4; ++i) CHECK(!step(session, &seen, 16, 0, NULL, 0));
        CHECK(step(session, &seen, 3684, 0, NULL, 0));
        CHECK(step(session, &seen, 950, 0, NULL, 0));

        const int32_t resume_at = catchup ? 8420 : 8520;
        const rm64_papa_input down[] = {{RM64_PAPA_DOWN, 0, 355, 261}, {RM64_PAPA_DOWN, 1, 612, 454}};
        const rm64_papa_frame_input heads = {resume_at - 4754, 0, 836.21490478515625,
                                            645.6536865234375, 298.10678100585938};
        rm64_papa_frame_output update;
        CHECK(rm64_papa_step(session, &heads, down, 2, &update) == RM64_PAPA_OK && !update.ignored_inputs);
        read_batch(session, &seen);
        CHECK(seen.heads == 2 && seen.segments == 0);

        const rm64_papa_input move[] = {{RM64_PAPA_MOVE, 0, 392, 261}, {RM64_PAPA_MOVE, 1, 626, 437}};
        const rm64_papa_frame_input resumed = {17, 0, 810, 640, catchup ? 328.12933349609375 : 326.37353515625};
        CHECK(rm64_papa_step(session, &resumed, move, 2, &update) == RM64_PAPA_OK && !update.ignored_inputs);
        rm64_papa_event page[17];
        uint32_t count;
        unsigned segments = 0;
        do {
            CHECK(rm64_papa_read_events(session, seen.sequence, page, 17, &count) == RM64_PAPA_OK);
            for (uint32_t i = 0; i < count; ++i) {
                CHECK(page[i].sequence == ++seen.sequence);
                if (page[i].type != RM64_PAPA_EVENT_JUDGEMENT) continue;
                const rm64_papa_judgement_event* hit = &page[i].value.judgement;
                CHECK(catchup && hit->stage_clock_ms == resume_at && hit->kind == RM64_PAPA_NOTE_SEGMENT);
                CHECK(hit->note_id == (int32_t)(segments / 48) && hit->segment == 1 + (int32_t)(segments % 48));
                CHECK(hit->raw_grade == 0 && hit->adjusted_grade == 0);
                ++segments;
                CHECK(hit->score == 24 + 12 * (int32_t)segments);
            }
        } while (count == 17);

        rm64_papa_snapshot_data state;
        CHECK(rm64_papa_snapshot(session, &state) == RM64_PAPA_OK && state.miss == 0);
        CHECK(segments == (catchup ? 96 : 0) && state.score == (catchup ? 1176 : 24));
        CHECK(state.combo == 2 + segments && state.amazing == 2 + segments);
        rm64_papa_feedback_batch feedback;
        CHECK(rm64_papa_feedback_get(session, &feedback) == RM64_PAPA_OK);
        CHECK(feedback.count == (catchup ? 4 : 0));
        for (uint32_t i = 0; i < feedback.count; ++i) {
            CHECK(feedback.rows[i].note_id == 0 && feedback.rows[i].combo_before == 2 + i);
        }
        rm64_papa_destroy(session);
    }
    puts("PASS_PAPA_184_C_PAIR_STALL catchup_segments=96 feedback=4 skip_segments=0 miss=0");
}

static void quit_before_first_judgement(const void* mde, size_t size) {
    receipt seen = {0};
    rm64_papa_session* session = start(mde, size, RM64_PAPA_ORDINARY, 10, &seen, NULL);
    const rm64_papa_input down = {RM64_PAPA_DOWN, 0, 353, 260};
    CHECK(!step(session, &seen, 16, RM64_PAPA_GATE_ITEMS, &down, 1));
    CHECK(seen.heads == 0 && seen.resume == 0);

    CHECK(rm64_papa_control(session, RM64_PAPA_QUIT) == RM64_PAPA_OK);
    rm64_papa_event event;
    uint32_t written;
    CHECK(rm64_papa_read_events(session, seen.sequence, &event, 1, &written) == RM64_PAPA_OK);
    CHECK(written == 0);
    rm64_papa_result result;
    CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_OK);
    CHECK(result.outcome == RM64_PAPA_QUIT_OUTCOME && !result.has_natural_summary);
    CHECK(result.record_score == 0 && result.terminal.score == 0 && result.terminal.round_id == 10);
    CHECK(result.terminal.stage_clock_ms == 120 && result.terminal.latest_event_sequence == seen.sequence);

    const rm64_papa_input up = {RM64_PAPA_UP, 0, 353, 260};
    rm64_papa_frame_output frame;
    CHECK(rm64_papa_step_chart(session, 16, 0, &up, 1, &frame) == RM64_PAPA_BAD_STATE);
    CHECK(rm64_papa_control(session, RM64_PAPA_QUIT) == RM64_PAPA_BAD_STATE);
    CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_OK);
    CHECK(result.outcome == RM64_PAPA_QUIT_OUTCOME && result.record_score == 0 &&
          result.terminal.latest_event_sequence == seen.sequence);
    rm64_papa_destroy(session);
}

static void hud_star_points_through_pause(const void* mde, size_t size) {
    const rm64_papa_setup setup = {11, RM64_PAPA_ORDINARY, 117, 0, {1002}, {10000, 38, 950, 0, 0}};
    const rm64_papa_star_setup stars = {1, 3, 33, 18};
    rm64_papa_session* session;
    CHECK(rm64_papa_create(&setup, mde, size, &session) == RM64_PAPA_OK);
    int32_t points = -1;
    CHECK(rm64_papa_hud_star_points_get(session, &points) == RM64_PAPA_BAD_STATE && points == -1);
    CHECK(rm64_papa_configure_stars(session, &stars) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    CHECK(rm64_papa_hud_star_points_get(session, &points) == RM64_PAPA_OK && points == 69);
    const uint16_t boost = 103;
    CHECK(rm64_papa_apply_item_effects(session, &boost, 1) == RM64_PAPA_OK);
    rm64_papa_frame_input frame = {0, 0, 960, 640, 320};
    rm64_papa_frame_output update;
    for (unsigned i = 0; i < 4; ++i)
        CHECK(rm64_papa_step(session, &frame, NULL, 0, &update) == RM64_PAPA_OK && !update.gameplay_updated);
    frame.delta_ms = 4629;
    CHECK(rm64_papa_step(session, &frame, NULL, 0, &update) == RM64_PAPA_OK && update.gameplay_updated);

    const rm64_papa_input upper = {RM64_PAPA_DOWN, 0, 240, 260}, lower = {RM64_PAPA_DOWN, 1, 480, 440};
    frame.delta_ms = 1;
    CHECK(rm64_papa_step(session, &frame, &upper, 1, &update) == RM64_PAPA_OK);
    CHECK(rm64_papa_hud_star_points_get(session, &points) == RM64_PAPA_OK && points == 70);
    CHECK(rm64_papa_step(session, &frame, &lower, 1, &update) == RM64_PAPA_OK);
    CHECK(rm64_papa_hud_star_points_get(session, &points) == RM64_PAPA_OK && points == 72);
    rm64_papa_hud hud;
    CHECK(rm64_papa_hud_get(session, &hud) == RM64_PAPA_OK && hud.stars == 3);

    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE) == RM64_PAPA_OK);
    const rm64_papa_input up = {RM64_PAPA_UP, 0, 240, 260};
    CHECK(rm64_papa_step(session, &frame, &up, 1, &update) == RM64_PAPA_OK && !update.gameplay_updated);
    rm64_papa_snapshot_data live;
    CHECK(rm64_papa_snapshot(session, &live) == RM64_PAPA_OK && live.miss == 1 && live.stars == 2);
    CHECK(rm64_papa_hud_star_points_get(session, &points) == RM64_PAPA_OK && points == 72);
    CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
    CHECK(rm64_papa_hud_star_points_get(session, &points) == RM64_PAPA_OK && points == 54);
    CHECK(rm64_papa_hud_get(session, &hud) == RM64_PAPA_OK && hud.stars == 2 && hud.stage_clock_ms == 4751);
    rm64_papa_destroy(session);
}

static void manual_then_quit(const void* mde, size_t size) {
    receipt seen = {0};
    rm64_papa_session* session = start(mde, size, RM64_PAPA_ORDINARY, 1, &seen, NULL);
    rm64_papa_background_transform entry_background;
    CHECK(rm64_papa_background_transform_get(session, 960, 640, &entry_background) == RM64_PAPA_OK);
    CHECK(entry_background.has_transform && entry_background.x == -480 && entry_background.y == -320);
    CHECK(entry_background.scale_x == 2.0f && entry_background.scale_y == 2.0f);
    CHECK(!step(session, &seen, 1000, RM64_PAPA_GATE_ITEMS, NULL, 0));
    CHECK(!step(session, &seen, 1000, RM64_PAPA_GATE_ROLE_MASK, NULL, 0));
    for (unsigned i = 0; i < 4; ++i) CHECK(!step(session, &seen, 16, 0, NULL, 0));
    CHECK(seen.resume == 1);
    CHECK(step(session, &seen, 3684, 0, NULL, 0));
    CHECK(step(session, &seen, 0, 0, NULL, 0));
    rm64_papa_long_note_layout approach;
    CHECK(rm64_papa_long_note_layout_at(session, 0, &approach) == RM64_PAPA_OK);
    CHECK(approach.has_layout && approach.id == 0 && approach.head_alpha == 255);
    CHECK(approach.head.x == approach.body.x && approach.head.y == approach.body.y);
    rm64_papa_note_pose generic_approach;
    uint32_t approach_count;
    CHECK(rm64_papa_read_notes(session, 0, &generic_approach, 1, &approach_count) == RM64_PAPA_OK && approach_count == 1);
    CHECK(generic_approach.center.x != 720 && generic_approach.approach_scale < 1.0f);
    CHECK(step(session, &seen, 944, 0, NULL, 0));

    rm64_papa_touch_slots mapper;
    rm64_papa_input pair[2];
    uint32_t emitted;
    CHECK(rm64_papa_touch_slots_init(&mapper) == RM64_PAPA_OK);
    CHECK(rm64_papa_touch_slots_route_view(&mapper, RM64_PAPA_DOWN, 7, 706, 520,
                                         1920, 1280, &pair[0], &emitted) == RM64_PAPA_OK && emitted == 1);
    CHECK(rm64_papa_touch_slots_route_view(&mapper, RM64_PAPA_DOWN, 17, 1220, 908,
                                         1920, 1280, &pair[1], &emitted) == RM64_PAPA_OK && emitted == 1);
    int32_t gate = 1;
    uint32_t may_pop;
    CHECK(rm64_papa_touch_dispatch_gate(&gate, &may_pop) == RM64_PAPA_OK && gate == 0 && may_pop == 0);
    CHECK(step(session, &seen, 1, 0, NULL, 0) && seen.heads == 0);
    CHECK(rm64_papa_touch_dispatch_gate(&gate, &may_pop) == RM64_PAPA_OK && may_pop == 1);
    CHECK(step(session, &seen, 1, 0, pair, 2) && seen.heads == 2);
    rm64_papa_feedback_batch feedback;
    CHECK(rm64_papa_feedback_get(session, &feedback) == RM64_PAPA_OK && feedback.count == 2);
    rm64_papa_contact_state contacts[2];
    uint32_t count;
    CHECK(rm64_papa_read_contacts(session, 0, contacts, 2, &count) == RM64_PAPA_OK && count == 2);
    for (uint32_t i = 0; i < count; ++i) {
        rm64_papa_hit_fx fx;
        CHECK(contacts[i].id == i && contacts[i].has_matched_note && contacts[i].matched_note_id == (int32_t)i);
        CHECK(feedback.rows[i].note_id == (int32_t)i && feedback.rows[i].has_hit_actor);
        CHECK(rm64_papa_hit_fx_get(session, i, &fx) == RM64_PAPA_OK);
        CHECK(fx.resource_uid == 60 && fx.scale == 1.25f && fx.rotation_degrees == 0 && fx.repeat_after_ms == 150);
    }

    rm64_papa_background_transform playing_background, paused_background;
    CHECK(rm64_papa_background_transform_get(session, 960, 640, &playing_background) == RM64_PAPA_OK);
    CHECK(playing_background.has_transform && playing_background.x != entry_background.x);
    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE) == RM64_PAPA_OK);
    rm64_papa_hit_fx stale;
    CHECK(rm64_papa_hit_fx_get(session, 0, &stale) == RM64_PAPA_INVALID);
    read_batch(session, &seen);
    CHECK(rm64_papa_touch_slots_route_view(&mapper, RM64_PAPA_UP, 7, 706, 520,
                                         1920, 1280, &pair[0], &emitted) == RM64_PAPA_OK && emitted == 1);
    CHECK(!step(session, &seen, 5000, 0, pair, 1) && seen.early_up == 1);
    CHECK(rm64_papa_background_transform_get(session, 960, 640, &paused_background) == RM64_PAPA_OK);
    CHECK(paused_background.has_transform && paused_background.x == playing_background.x &&
          paused_background.y == playing_background.y && paused_background.scale_x == playing_background.scale_x &&
          paused_background.scale_y == playing_background.scale_y);
    CHECK(rm64_papa_read_contacts(session, 0, contacts, 2, &count) == RM64_PAPA_OK && count == 1);
    CHECK(contacts[0].id == 1 && contacts[0].has_matched_note && contacts[0].matched_note_id == 1);
    rm64_papa_long_note_frames upper, lower;
    CHECK(rm64_papa_long_note_frames_at(session, 0, &upper) == RM64_PAPA_OK && upper.has_long_frames);
    CHECK(rm64_papa_long_note_frames_at(session, 1, &lower) == RM64_PAPA_OK && lower.has_long_frames);
    CHECK(upper.id == 0 && upper.head.frame == 84 && upper.body.frame == 81);
    CHECK(lower.id == 1 && lower.head.frame == 0 && lower.body.frame == 13);
    rm64_papa_long_note_layout upper_layout, lower_layout;
    CHECK(rm64_papa_long_note_layout_at(session, 0, &upper_layout) == RM64_PAPA_OK && upper_layout.head_alpha == 255);
    CHECK(rm64_papa_long_note_layout_at(session, 1, &lower_layout) == RM64_PAPA_OK && lower_layout.head_alpha == 255);
    CHECK(upper_layout.id == 0 && lower_layout.id == 1);
    CHECK(upper_layout.head.x == upper_layout.body.x && lower_layout.head.x == lower_layout.body.x);

    CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
    read_batch(session, &seen);
    CHECK(!step(session, &seen, 3000, 0, NULL, 0));
    CHECK(!step(session, &seen, 16, 0, NULL, 0) && seen.resume == 2);
    CHECK(step(session, &seen, 16, 0, NULL, 0) && seen.segments == 1);
    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE) == RM64_PAPA_OK);
    read_batch(session, &seen);
    /* The caller keeps this MOVE pending until it drops the old round's FIFO. */
    rm64_papa_input pending_move;
    CHECK(rm64_papa_touch_slots_route_view(&mapper, RM64_PAPA_MOVE, 17, 1230, 918,
                                         1920, 1280, &pending_move, &emitted) == RM64_PAPA_OK && emitted == 1);
    CHECK(pending_move.id == 1 && pending_move.action == RM64_PAPA_MOVE);
    const uint64_t before_quit = seen.sequence;
    CHECK(rm64_papa_control(session, RM64_PAPA_QUIT) == RM64_PAPA_OK);
    read_batch(session, &seen);
    CHECK(seen.sequence == before_quit);
    CHECK(rm64_papa_read_contacts(session, 0, contacts, 2, &count) == RM64_PAPA_OK && count == 1);
    CHECK(contacts[0].id == 1 && contacts[0].has_matched_note && contacts[0].matched_note_id == 1);
    rm64_papa_result result;
    CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_OK);
    CHECK(result.outcome == RM64_PAPA_QUIT_OUTCOME && !result.has_natural_summary && result.record_score == 36);
    CHECK(result.terminal.stage_clock_ms == 4766 && seen.summary == 0 && seen.result_stage == 0);
    CHECK(result.terminal.latest_event_sequence == before_quit);
    CHECK(rm64_papa_touch_slots_clear(&mapper) == RM64_PAPA_OK);
    CHECK(mapper.slots[1].pointer_id == 17 && !mapper.slots[1].active);
    rm64_papa_destroy(session);

    CHECK(rm64_papa_touch_slots_route_view(&mapper, RM64_PAPA_MOVE, 17, 1230, 918,
                                         1920, 1280, &pair[0], &emitted) == RM64_PAPA_OK && emitted == 0);
    CHECK(rm64_papa_touch_slots_route_view(&mapper, RM64_PAPA_UP, 17, 1230, 918,
                                         1920, 1280, &pair[0], &emitted) == RM64_PAPA_OK && emitted == 0);
    receipt next = {0};
    session = start(mde, size, RM64_PAPA_ORDINARY, 22, &next, NULL);
    CHECK(rm64_papa_touch_slots_route_view(&mapper, RM64_PAPA_DOWN, 17, 1220, 908,
                                         1920, 1280, &pair[0], &emitted) == RM64_PAPA_OK && emitted == 1);
    CHECK(pair[0].id == 0);
    CHECK(!step(session, &next, 16, RM64_PAPA_GATE_ITEMS, pair, 1));
    CHECK(rm64_papa_read_contacts(session, 0, contacts, 2, &count) == RM64_PAPA_OK && count == 1);
    CHECK(contacts[0].id == 0 && !contacts[0].has_matched_note);
    rm64_papa_destroy(session);
    puts("PASS_PAPA_184_C_CONSUMER manual two_holds=2 early_up=1 resume_segment=1 quit_score=36");
    puts("PASS_PAPA_184_C_QUIT_THROUGH_PAUSE round=1 freeze_ms=4766 record=36 stale_input=0 next_round=22 next_slot=0");
}

static void paused_fifo_before_continue(const void* mde, size_t size) {
    rm64_papa_setup setup = {0};
    setup.round_id = 7;
    setup.mode = RM64_PAPA_ORDINARY;
    setup.selected_song_seconds = 117;
    setup.role.id = 1002;
    setup.role.timing_property_1 = 80;
    setup.role.miss_protection_8 = 12;
    CHECK(rm64_papa_setup_role_life(&setup, 0, 0, 0) == RM64_PAPA_OK);
    rm64_papa_session* session;
    CHECK(rm64_papa_create(&setup, mde, size, &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    receipt seen = {0};
    read_batch(session, &seen);
    for (unsigned i = 0; i < 4; ++i) CHECK(!step(session, &seen, 0, 0, NULL, 0));
    CHECK(step(session, &seen, 3685, 0, NULL, 0));
    CHECK(step(session, &seen, 944, 0, NULL, 0));
    const rm64_papa_input pair[] = {{RM64_PAPA_DOWN, 0, 353, 260}, {RM64_PAPA_DOWN, 1, 610, 454}};
    CHECK(step(session, &seen, 1, 0, pair, 2) && seen.heads == 2);
    for (int delta = 524; delta > 0;) {
        const int frame = delta < 8 ? delta : 8;
        CHECK(step(session, &seen, frame, 0, NULL, 0));
        delta -= frame;
    }

    uint32_t ignored;
    const rm64_papa_input pause_down = {RM64_PAPA_DOWN, 2, 918, 40};
    CHECK(rm64_papa_dispatch_inputs(session, &pause_down, 1, &ignored) == RM64_PAPA_OK && ignored == 0);
    read_batch(session, &seen);
    rm64_papa_snapshot_data snapshot;
    CHECK(rm64_papa_snapshot(session, &snapshot) == RM64_PAPA_OK);
    CHECK(snapshot.stage_clock_ms == 5274 && snapshot.score == 192);
    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE) == RM64_PAPA_OK);
    read_batch(session, &seen);

    const rm64_papa_input paused[] = {{RM64_PAPA_UP, 2, 918, 40}, {RM64_PAPA_MOVE, 0, 0, 0}};
    CHECK(rm64_papa_dispatch_inputs(session, paused, 2, &ignored) == RM64_PAPA_OK && ignored == 0);
    read_batch(session, &seen);
    rm64_papa_contact_state contacts[3];
    uint32_t count;
    CHECK(rm64_papa_read_contacts(session, 0, contacts, 3, &count) == RM64_PAPA_OK && count == 2);
    CHECK(contacts[0].id == 0 && contacts[0].has_matched_note && contacts[0].matched_note_id == 0);
    CHECK(contacts[0].x == 0 && contacts[0].y == 0);
    CHECK(contacts[1].id == 1 && contacts[1].has_matched_note && contacts[1].matched_note_id == 1);
    CHECK(!step(session, &seen, 1000, 0, NULL, 0) && seen.early_up == 0);

    const rm64_papa_input same_frame[] = {{RM64_PAPA_DOWN, 2, 493, 190}, {RM64_PAPA_UP, 0, 0, 0}};
    CHECK(rm64_papa_dispatch_inputs(session, same_frame, 2, &ignored) == RM64_PAPA_OK && ignored == 0);
    read_batch(session, &seen);
    CHECK(rm64_papa_snapshot(session, &snapshot) == RM64_PAPA_OK);
    CHECK(snapshot.phase == RM64_PAPA_PHASE_PAUSED && snapshot.stage_clock_ms == 5274 && snapshot.score == 197);
    CHECK(seen.early_up == 1);
    CHECK(rm64_papa_read_contacts(session, 0, contacts, 3, &count) == RM64_PAPA_OK && count == 2);
    CHECK(contacts[0].id == 2 && !contacts[0].has_matched_note);
    CHECK(contacts[1].id == 1 && contacts[1].has_matched_note && contacts[1].matched_note_id == 1);
    rm64_papa_hud hud;
    CHECK(rm64_papa_hud_get(session, &hud) == RM64_PAPA_OK && hud.score == 192);
    rm64_papa_feedback_batch feedback;
    CHECK(rm64_papa_feedback_get(session, &feedback) == RM64_PAPA_OK && feedback.count == 0);

    CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
    read_batch(session, &seen);
    CHECK(rm64_papa_hud_get(session, &hud) == RM64_PAPA_OK && hud.stage_clock_ms == 5274 && hud.score == 197);
    const rm64_papa_input continue_up = {RM64_PAPA_UP, 2, 493, 190};
    CHECK(!step(session, &seen, 3000, 0, &continue_up, 1));
    CHECK(!step(session, &seen, 16, 0, NULL, 0) && seen.resume == 2);
    CHECK(step(session, &seen, 16, 0, NULL, 0) && seen.early_up == 1);
    CHECK(rm64_papa_feedback_get(session, &feedback) == RM64_PAPA_OK && feedback.count >= 1);
    CHECK(feedback.rows[0].note_id == 0 && feedback.rows[0].raw_grade == 3 && feedback.rows[0].adjusted_grade == 2);
    CHECK(step(session, &seen, 16, 0, NULL, 0) && seen.early_up == 1);
    rm64_papa_destroy(session);
    puts("PASS_PAPA_184_C_FIFO_BEFORE_CONTINUE stage=5274 hud_before=192 hud_after=197 early_up=1");
}

static void timed_role_through_pause(const void* mde, size_t size, uint32_t role_id) {
    const int personal_override = role_id == 1012;
    rm64_papa_setup setup = {0};
    setup.round_id = 3;
    setup.mode = RM64_PAPA_ORDINARY;
    setup.selected_song_seconds = 117;
    /* The original 1012 roster lacks property 1. The query hook supplies it. */
    setup.role = personal_override ? (rm64_papa_role_config){1012, 0, 20, 15, 0, 25, 50} :
                                     (rm64_papa_role_config){1002, 80, 12, 0, 0, 0, 60};
    CHECK(rm64_papa_setup_role_life(&setup, personal_override ? 170 : 0, personal_override ? 70 : 0,
                                  personal_override ? 0 : 45) == RM64_PAPA_OK);
    receipt seen = {0};
    role_clock clock = {1009, 0};
    rm64_papa_session* session;
    CHECK(rm64_papa_create(&setup, mde, size, &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_configure_role_timing_lifetime(session, 1000, 10, NULL, NULL) == RM64_PAPA_INVALID);
    CHECK(rm64_papa_configure_role_timing_lifetime(session, 1000, 10, read_role_clock, &clock) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    read_batch(session, &seen);
    CHECK(rm64_papa_configure_role_timing_lifetime(session, 0, 0, NULL, NULL) == RM64_PAPA_BAD_STATE);
    for (unsigned i = 0; i < 4; ++i) CHECK(!step(session, &seen, 16, 0, NULL, 0));
    CHECK(step(session, &seen, 3684, 0, NULL, 0));
    CHECK(step(session, &seen, 965, 0, NULL, 0));
    const rm64_papa_input pair[] = {{RM64_PAPA_DOWN, 7, 353, 260}, {RM64_PAPA_DOWN, 17, 610, 454}};
    CHECK(step(session, &seen, 180, 0, pair, 2) && seen.heads == 2);
    rm64_papa_snapshot_data state;
    CHECK(rm64_papa_snapshot(session, &state) == RM64_PAPA_OK);
    CHECK(state.stage_clock_ms == 4949 && state.amazing == 2 && state.score == 24);
    CHECK(clock.reads == (personal_override ? 0 : 6));
    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE) == RM64_PAPA_OK);
    read_batch(session, &seen);
    clock.wall_ms = 1010;
    CHECK(!step(session, &seen, 2000, 0, NULL, 0) && seen.segments == 0);
    CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
    read_batch(session, &seen);
    CHECK(!step(session, &seen, 3000, 0, NULL, 0));
    CHECK(!step(session, &seen, 16, 0, NULL, 0));
    CHECK(clock.reads == (personal_override ? 0 : 6));
    CHECK(step(session, &seen, 16, 0, NULL, 0) && seen.segments == 6);
    CHECK(rm64_papa_snapshot(session, &state) == RM64_PAPA_OK);
    CHECK(state.amazing == (personal_override ? 8 : 2) && state.perfect == (personal_override ? 0 : 6));
    CHECK(state.score == (personal_override ? 96 : 84));
    CHECK(clock.reads == (personal_override ? 0 : 12));
    rm64_papa_role_charges charges;
    rm64_papa_role_revive_state revival;
    CHECK(rm64_papa_role_charges_get(session, &charges) == RM64_PAPA_OK &&
          charges.property_8 == setup.role.miss_protection_8);
    CHECK(rm64_papa_role_revive_state_get(session, &revival) == RM64_PAPA_OK && revival.enabled);
    rm64_papa_destroy(session);
    printf("PASS_PAPA_184_C_TIMED_ROLE role=%" PRIu32 " heads=2 segments=6 score=%" PRId32 " clock_reads=%u\n",
           role_id, state.score, clock.reads);
}

static void fail_with_other_finger_held(const void* mde, size_t size) {
    const rm64_papa_setup setup = {4, RM64_PAPA_ORDINARY, 117, 0, {1002}, {950, 38, 950, 0, 0}};
    const rm64_papa_star_setup stars = {1, 3, 72, 18};
    rm64_papa_session* session;
    CHECK(rm64_papa_create(&setup, mde, size, &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_configure_stars(session, &stars) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    rm64_papa_frame_input frame = {0, 0, 960, 640, 320};
    rm64_papa_frame_output update;
    for (unsigned i = 0; i < 4; ++i) {
        CHECK(rm64_papa_step(session, &frame, NULL, 0, &update) == RM64_PAPA_OK && !update.gameplay_updated);
    }
    frame.delta_ms = 3684;
    CHECK(rm64_papa_step(session, &frame, NULL, 0, &update) == RM64_PAPA_OK && update.gameplay_updated);
    frame.delta_ms = 945;
    CHECK(rm64_papa_step(session, &frame, NULL, 0, &update) == RM64_PAPA_OK && update.gameplay_updated);

    rm64_papa_touch_slots mapper;
    rm64_papa_input pair[2];
    uint32_t emitted;
    CHECK(rm64_papa_touch_slots_init(&mapper) == RM64_PAPA_OK);
    CHECK(rm64_papa_touch_slots_route(&mapper, RM64_PAPA_DOWN, 7, 240, 260, &pair[0], &emitted) ==
          RM64_PAPA_OK && emitted == 1 && pair[0].id == 0);
    CHECK(rm64_papa_touch_slots_route(&mapper, RM64_PAPA_DOWN, 17, 480, 440, &pair[1], &emitted) ==
          RM64_PAPA_OK && emitted == 1 && pair[1].id == 1);
    frame.delta_ms = 468;
    CHECK(rm64_papa_step(session, &frame, pair, 2, &update) == RM64_PAPA_OK && update.ignored_inputs == 0);
    frame.delta_ms = 57;
    CHECK(rm64_papa_step(session, &frame, NULL, 0, &update) == RM64_PAPA_OK && update.gameplay_updated);
    rm64_papa_snapshot_data before;
    CHECK(rm64_papa_snapshot(session, &before) == RM64_PAPA_OK && before.stage_clock_ms == 5274);
    CHECK(before.amazing == 16 && before.score == 192 && before.life == 950);

    CHECK(rm64_papa_touch_slots_route(&mapper, RM64_PAPA_UP, 7, 240, 260, &pair[0], &emitted) ==
          RM64_PAPA_OK && emitted == 1);
    frame.delta_ms = 16;
    CHECK(rm64_papa_step(session, &frame, pair, 1, &update) == RM64_PAPA_OK && !update.gameplay_updated);
    rm64_papa_event ending[4];
    uint32_t count;
    CHECK(rm64_papa_read_events(session, before.latest_event_sequence, ending, 4, &count) == RM64_PAPA_OK);
    CHECK(count == 4 && ending[0].type == RM64_PAPA_EVENT_ROLE_NOTICE && ending[0].value.role_notice.code == 16);
    CHECK(ending[1].type == RM64_PAPA_EVENT_JUDGEMENT && ending[1].value.judgement.note_id == 0 &&
          ending[1].value.judgement.kind == RM64_PAPA_NOTE_EARLY_UP &&
          ending[1].value.judgement.raw_grade == 3 && ending[1].value.judgement.life == 0);
    CHECK(ending[2].type == RM64_PAPA_EVENT_NOTE_SOUND && ending[2].value.note_sound.action == RM64_PAPA_NOTE_SOUND_STOP &&
          ending[2].value.note_sound.note_id == 0);
    CHECK(ending[3].type == RM64_PAPA_EVENT_RESULT_STAGE && ending[3].value.result_stage == RM64_PAPA_STAGE_FAILED);
    rm64_papa_result result;
    CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_OK && result.outcome == RM64_PAPA_FAILED);
    CHECK(result.terminal.stage_clock_ms == 5274 && result.terminal.miss == 1 && result.record_score == 192);
    CHECK(result.finalized_score == 222 && result.chart_hit_ratio == 2.0f / 195.0f);
    CHECK(result.terminal.latest_event_sequence == ending[3].sequence && !result.has_natural_summary);
    rm64_papa_contact_state held;
    CHECK(rm64_papa_read_contacts(session, 0, &held, 1, &count) == RM64_PAPA_OK && count == 1);
    CHECK(held.id == 1 && held.has_matched_note && held.matched_note_id == 1 && mapper.slots[1].active);

    rm64_papa_input queued_move;
    CHECK(rm64_papa_touch_slots_route(&mapper, RM64_PAPA_MOVE, 17, 481, 442, &queued_move, &emitted) ==
          RM64_PAPA_OK && emitted == 1 && queued_move.id == 1);
    CHECK(rm64_papa_touch_slots_clear(&mapper) == RM64_PAPA_OK);
    rm64_papa_destroy(session);

    CHECK(rm64_papa_touch_slots_route(&mapper, RM64_PAPA_MOVE, 17, 480, 440, &pair[1], &emitted) ==
          RM64_PAPA_OK && emitted == 0);
    CHECK(rm64_papa_touch_slots_route(&mapper, RM64_PAPA_UP, 17, 480, 440, &pair[1], &emitted) ==
          RM64_PAPA_OK && emitted == 0);
    puts("PASS_PAPA_184_C_FAILED_BEFORE_RETRY round=4 score=192 freeze_ms=5274 held_slot=1 stale_input=0 stage=0x24");
    /* Loading can acquire a physical slot before gameplay accepts its DOWN. */
    CHECK(rm64_papa_touch_slots_route_view(&mapper, RM64_PAPA_DOWN, 31, 1020, 520, 2772, 1280,
                                         &pair[0], &emitted) == RM64_PAPA_OK && emitted == 1 && pair[0].id == 0);
    receipt seen = {0};
    session = start(mde, size, RM64_PAPA_ORDINARY, 5, &seen, NULL);
    CHECK(rm64_papa_touch_slots_route_view(&mapper, RM64_PAPA_MOVE, 31, 1028, 528, 2772, 1280,
                                         &pair[0], &emitted) == RM64_PAPA_OK && emitted == 1 && pair[0].id == 0);
    CHECK(rm64_papa_touch_slots_route_view(&mapper, RM64_PAPA_UP, 31, 1028, 528, 2772, 1280,
                                         &pair[1], &emitted) == RM64_PAPA_OK && emitted == 1 && pair[1].id == 0);
    uint32_t ignored;
    CHECK(rm64_papa_dispatch_inputs(session, pair, 2, &ignored) == RM64_PAPA_OK && ignored == 2);
    rm64_papa_snapshot_data fresh;
    CHECK(rm64_papa_snapshot(session, &fresh) == RM64_PAPA_OK && fresh.round_id == 5);
    CHECK(fresh.stage_clock_ms == 120 && fresh.latest_event_sequence == seen.sequence && fresh.score == 0);
    CHECK(rm64_papa_read_contacts(session, 0, &held, 1, &count) == RM64_PAPA_OK && count == 0);

    for (unsigned i = 0; i < 4; ++i) CHECK(!step(session, &seen, 0, 0, NULL, 0));
    CHECK(step(session, &seen, 3685, 0, NULL, 0));
    CHECK(step(session, &seen, 944, 0, NULL, 0));
    CHECK(rm64_papa_touch_slots_route_view(&mapper, RM64_PAPA_DOWN, 17, 1762, 909, 2772, 1280,
                                         &pair[0], &emitted) == RM64_PAPA_OK && emitted == 1 && pair[0].id == 0);
    CHECK(rm64_papa_touch_slots_route_view(&mapper, RM64_PAPA_DOWN, 7, 1020, 520, 2772, 1280,
                                         &pair[1], &emitted) == RM64_PAPA_OK && emitted == 1 && pair[1].id == 1);
    CHECK(step(session, &seen, 8, 0, pair, 2) && seen.heads == 2);
    rm64_papa_contact_state restored[2];
    CHECK(rm64_papa_read_contacts(session, 0, restored, 2, &count) == RM64_PAPA_OK && count == 2);
    CHECK(restored[0].id == 0 && restored[0].has_matched_note && restored[0].matched_note_id == 1);
    CHECK(restored[1].id == 1 && restored[1].has_matched_note && restored[1].matched_note_id == 0);
    CHECK(restored[0].last_match_clock_ms == 4749 && restored[1].last_match_clock_ms == 4749);
    CHECK(rm64_papa_snapshot(session, &fresh) == RM64_PAPA_OK && fresh.score == 24);
    rm64_papa_destroy(session);
    puts("PASS_PAPA_184_C_MANUAL_RETRY round=5 ignored_loading_edges=2 first_match_ms=4749 slots=0:1,1:0 score=24");
}

static void opening_fifo_boundary(const void* mde, size_t size) {
    /* MotionEvent is the same in both cases. ARM32 0x12DBD8 assigns its
       upper UP to a different frame depending on the final empty() read. */
    for (unsigned next_frame = 0; next_frame < 2; ++next_frame) {
        receipt seen = {0};
        rm64_papa_session* session = start(mde, size, RM64_PAPA_ORDINARY, 8 + next_frame, &seen, NULL);
        for (unsigned i = 0; i < 4; ++i) CHECK(!step(session, &seen, 0, 0, NULL, 0));
        CHECK(step(session, &seen, 4628, 0, NULL, 0));
        CHECK(step(session, &seen, 1, 0, NULL, 0));

        rm64_papa_touch_slots mapper;
        CHECK(rm64_papa_touch_slots_init(&mapper) == RM64_PAPA_OK);
        const uint32_t actions[] = {RM64_PAPA_DOWN, RM64_PAPA_DOWN, RM64_PAPA_UP, RM64_PAPA_UP};
        const int32_t ids[] = {7, 17, 7, 17};
        const int32_t xs[] = {1025, 1765, 1025, 1765};
        const int32_t ys[] = {522, 908, 522, 908};
        rm64_papa_input batch[4];
        for (unsigned i = 0; i < 4; ++i) {
            uint32_t emitted;
            CHECK(rm64_papa_touch_slots_route_view(&mapper, actions[i], ids[i], xs[i], ys[i],
                                                  2772, 1280, &batch[i], &emitted) == RM64_PAPA_OK);
            CHECK(emitted == 1 && batch[i].id == i % 2);
        }
        const rm64_papa_input* inputs[] = {batch, &batch[2], NULL, &batch[3]};
        const uint32_t counts[] = {3 - next_frame, next_frame, 0, 1};
        const int32_t deltas[] = {8, 193, 324, 8};
        unsigned judgements = 0;
        for (unsigned i = 0; i < 4; ++i) {
            const rm64_papa_frame_input frame = {deltas[i], 0, 836.26355, 645.6537, 298.7};
            rm64_papa_frame_output result;
            CHECK(rm64_papa_step(session, &frame, inputs[i], counts[i], &result) == RM64_PAPA_OK);
            CHECK(result.gameplay_updated && !result.ignored_inputs);
            rm64_papa_event event;
            uint32_t written;
            do {
                CHECK(rm64_papa_read_events(session, seen.sequence, &event, 1, &written) == RM64_PAPA_OK);
                if (!written) break;
                CHECK(event.sequence == ++seen.sequence);
                if (event.type != RM64_PAPA_EVENT_JUDGEMENT) continue;
                const rm64_papa_judgement_event* hit = &event.value.judgement;
                CHECK(hit->adjusted_grade == hit->raw_grade);
                ++judgements;
                printf("FIFO_J\t%u\t%" PRId32 "\t%" PRId32 "\t%" PRId32 "\t%" PRId32 "\t%u\t%" PRId32 "\t%" PRId32 "\n",
                       next_frame, hit->stage_clock_ms, hit->note_id,
                       hit->has_contact ? (int32_t)hit->contact_id : -1, hit->segment, hit->kind,
                       hit->raw_grade, hit->candidate_grade);
            } while (written);
        }
        rm64_papa_snapshot_data state;
        CHECK(rm64_papa_snapshot(session, &state) == RM64_PAPA_OK);
        CHECK(judgements == 6 + next_frame && state.amazing == 4 + next_frame && state.miss == 2);
        CHECK(state.score == 48 + (int32_t)next_frame * 12);
        rm64_papa_destroy(session);
    }
}

static void resume_after_notice_pauses(rm64_papa_session* session, receipt* seen) {
    const int32_t clock = seen->notice_start;
    rm64_papa_snapshot_data snapshot;
    rm64_papa_result result;
    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE_FORCED) == RM64_PAPA_OK);
    read_batch(session, seen);
    CHECK(seen->pause == 2 && seen->resume == 1);
    CHECK(!step(session, seen, 2750, RM64_PAPA_GATE_NO_MISS_NOTICE, NULL, 0));
    CHECK(rm64_papa_snapshot(session, &snapshot) == RM64_PAPA_OK);
    CHECK(snapshot.stage_clock_ms == clock && snapshot.phase == RM64_PAPA_PHASE_PAUSED);
    CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_NO_RESULT);

    // The scene clips finish during the pause. Foreground alone keeps an
    // ordinary auto-replay paused, so the user must still press Continue.
    CHECK(rm64_papa_control(session, RM64_PAPA_APP_FOREGROUND) == RM64_PAPA_OK);
    CHECK(!step(session, seen, 16, 0, NULL, 0));
    CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
    rm64_papa_event sound;
    uint32_t written;
    CHECK(rm64_papa_read_events(session, seen->sequence, &sound, 1, &written) == RM64_PAPA_OK);
    CHECK(written == 1 && sound.sequence == seen->sequence + 1 &&
          sound.type == RM64_PAPA_EVENT_STAGE_SOUND && sound.value.stage_sound.sound_id == RM64_PAPA_STAGE_SOUND_CONTINUE &&
          sound.value.stage_sound.stage_clock_ms == clock);
    read_batch(session, seen);
    const int32_t pictures[] = {2, 1, 0, -1, -1};
    for (unsigned i = 0; i < sizeof pictures / sizeof pictures[0]; ++i) {
        const uint32_t gates = i == 3 ? RM64_PAPA_GATE_COUNTDOWN : 0;
        rm64_papa_frame_output frame;
        const int32_t delta = i < 3 ? 1000 : 16;
        CHECK(rm64_papa_step_chart(session, delta, gates, NULL, 0, &frame) == RM64_PAPA_OK);
        read_batch(session, seen);
        CHECK(!frame.gameplay_updated && frame.countdown_picture == pictures[i]);
        CHECK(frame.withdraw_countdown == (i == 3) && seen->resume == 1 + (i == 4));
        CHECK(rm64_papa_snapshot(session, &snapshot) == RM64_PAPA_OK && snapshot.stage_clock_ms == clock);
        CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_NO_RESULT);
    }

    CHECK(step(session, seen, 117999 - clock, 0, NULL, 0));
    CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_NO_RESULT);
    CHECK(step(session, seen, 1, 0, NULL, 0));
    CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_OK);
    CHECK(result.terminal.stage_clock_ms == 118000 && seen->notice_events == 4);
}

static void automatic_to_result(const void* mde, size_t size, int pause_notice) {
    receipt seen = {0};
    role_clock clock = {1009, 0};
    const uint64_t round = pause_notice ? 3 : 2;
    rm64_papa_session* session = start(mde, size, RM64_PAPA_AUTO_REPLAY, round, &seen, &clock);
    rm64_papa_result result;
    rm64_papa_role_result_tips tips;
    CHECK(rm64_papa_role_result_tips_get(session, &tips) == RM64_PAPA_NO_RESULT && clock.reads == 0);
    int32_t notice_ms = 0;
    int32_t release_frame_delta = 0;
    for (unsigned frame = 0; frame < 7500 && !seen.result_stage; ++frame) {
        const uint32_t gates = seen.notice_start && notice_ms < 2730 ? RM64_PAPA_GATE_NO_MISS_NOTICE : 0;
        const int32_t scheduled_delta = frame % 3 == 0 ? 16 : 17;
        const int32_t delta = gates ? 2750 : scheduled_delta;
        step(session, &seen, delta, gates, NULL, 0);
        if (gates) CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_NO_RESULT);
        // The stage consumed the previous scene state. Advance the four
        // loaded clips only after draining this frame's stage events.
        if (seen.notice_start && notice_ms < 2730) {
            const float seconds = (float)delta / 1000.0f;
            notice_ms += (int32_t)(seconds * 1000.0f);
        }
        if (seen.result_stage) release_frame_delta = delta;
        if (pause_notice && seen.notice_start) {
            resume_after_notice_pauses(session, &seen);
            break;
        }
    }
    CHECK(seen.summary == 1 && seen.result_stage == 1 && seen.resume == (pause_notice ? 2 : 1));
    CHECK(seen.auto_down == 195 && seen.auto_up == 195);
    CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_OK);
    CHECK(result.outcome == RM64_PAPA_COMPLETED && result.has_natural_summary && result.record_score == 4810);
    CHECK(result.terminal.round_id == round && result.terminal.amazing == 375 && result.terminal.miss == 0);
    CHECK(seen.notice_start == 116070 && seen.notice_events == 4);
    if (pause_notice) {
        printf("PASS_PAPA_184_C_NOTICE_PAUSE round=%" PRIu64 " score=%" PRId32
               " notice_ms=%" PRId32 " scene_pause_ms=2750 result_ms=%" PRId32 " stage=0x25\n",
               round, result.record_score, seen.notice_start, result.terminal.stage_clock_ms);
        rm64_papa_destroy(session);
        return;
    }
    CHECK(notice_ms >= 2730 && result.terminal.stage_clock_ms == seen.notice_start + 2750 + release_frame_delta);
    printf("PASS_PAPA_184_C_CONSUMER auto round=%" PRIu64 " score=%" PRId32 " amazing=%" PRIu32
           " summary_bytes=%zu stage=0x25 notice_ms=%" PRId32 " wait_through_ms=%" PRId32 " result_ms=%" PRId32 "\n",
           result.terminal.round_id, result.record_score, result.terminal.amazing, sizeof original_summary,
           seen.notice_start, seen.notice_start + 2750, result.terminal.stage_clock_ms);
    const unsigned reads_before_result_view = clock.reads;
    CHECK(rm64_papa_role_result_tips_get(session, &tips) == RM64_PAPA_OK && tips.count == 1);
    CHECK(tips.rows[0].property_id == 18 && tips.rows[0].kind == 2 &&
          tips.rows[0].text_key == 847 && tips.rows[0].value == 962);
    const rm64_papa_role_result_tips open_view = tips;
    clock.wall_ms = 1010;
    CHECK(rm64_papa_role_result_tips_get(session, &tips) == RM64_PAPA_OK && tips.count == 0);
    CHECK(open_view.count == 1 && open_view.rows[0].value == 962);
    CHECK(clock.reads == reads_before_result_view + 2);
    rm64_papa_result after_expiry;
    CHECK(rm64_papa_result_get(session, &after_expiry) == RM64_PAPA_OK);
    CHECK(after_expiry.record_score == result.record_score && after_expiry.finalized_score == result.finalized_score &&
          after_expiry.terminal.latest_event_sequence == result.terminal.latest_event_sequence);
    puts("PASS_PAPA_184_C_RESULT_ROLE_EXPIRY score=4810 before=962 at_expiry=hidden packet_bytes=40");
    rm64_papa_destroy(session);
}

static void slot_reuse_trace(const void* mde, size_t size) {
    rm64_papa_session* session = NULL;
    rm64_papa_touch_slots mapper;
    rm64_papa_touch_dispatch dispatch;
    rm64_papa_input batch[RM64_PAPA_TOUCH_SLOT_COUNT];
    uint64_t cursor = 0;
    uint32_t count = 0;
    int previous = -1;
    int trial, a, b, c, d;
    char operation;
    while (scanf("%d %c %d %d %d %d", &trial, &operation, &a, &b, &c, &d) == 6) {
        if (trial != previous) {
            if (session) rm64_papa_destroy(session);
            rm64_papa_setup setup = {0};
            setup.round_id = 1 + trial;
            setup.mode = RM64_PAPA_ORDINARY;
            setup.selected_song_seconds = 117;
            setup.role.id = 1002;
            setup.role.timing_property_1 = 80;
            CHECK(rm64_papa_setup_role_life(&setup, 0, 0, 0) == RM64_PAPA_OK);
            CHECK(rm64_papa_create(&setup, mde, size, &session) == RM64_PAPA_OK);
            CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
            receipt seen = {0};
            read_batch(session, &seen);
            for (unsigned i = 0; i < 4; ++i) CHECK(!step(session, &seen, 0, 0, NULL, 0));
            CHECK(step(session, &seen, 4628, 0, NULL, 0));
            cursor = seen.sequence;
            CHECK(rm64_papa_touch_slots_init(&mapper) == RM64_PAPA_OK);
            dispatch = (rm64_papa_touch_dispatch){0};
            CHECK(count == 0);
            previous = trial;
        }
        if (operation == 'P') {
            uint32_t emitted;
            rm64_papa_input edge;
            CHECK(rm64_papa_touch_slots_route_view(&mapper, a, b, c, d, 2772, 1280,
                                                  &edge, &emitted) == RM64_PAPA_OK && emitted == 1);
            CHECK(rm64_papa_touch_dispatch_filter(&dispatch, &edge, &emitted) == RM64_PAPA_OK && emitted == 1);
            CHECK(count < RM64_PAPA_TOUCH_SLOT_COUNT);
            batch[count++] = edge;
            continue;
        }
        CHECK(operation == 'F');
        const rm64_papa_frame_input frame = {b, 0, 836.26355, 645.6537, 480};
        rm64_papa_snapshot_data state;
        CHECK(rm64_papa_snapshot(session, &state) == RM64_PAPA_OK && state.stage_clock_ms == a);
        for (uint32_t i = 0; i < count; ++i) {
            const rm64_papa_input* edge = &batch[i];
            printf("E\t%d\t%d\t%u\t%u\t%d\t%d\n", trial, a, edge->action, edge->id, edge->x, edge->y);
        }
        rm64_papa_frame_output update;
        CHECK(rm64_papa_step(session, &frame, batch, count, &update) == RM64_PAPA_OK &&
              update.gameplay_updated && update.ignored_inputs == 0);
        count = 0;
        for (;;) {
            rm64_papa_event event;
            uint32_t written;
            CHECK(rm64_papa_read_events(session, cursor, &event, 1, &written) == RM64_PAPA_OK);
            if (!written) break;
            CHECK(event.sequence == ++cursor);
            if (event.type != RM64_PAPA_EVENT_JUDGEMENT) continue;
            const rm64_papa_judgement_event* hit = &event.value.judgement;
            CHECK(hit->adjusted_grade == hit->raw_grade);
            printf("J\t%d\t%" PRId32 "\t%" PRId32 "\t%" PRId32 "\t%" PRId32 "\t%u\t%" PRId32 "\t%" PRId32 "\n",
                   trial, hit->stage_clock_ms, hit->note_id, hit->has_contact ? (int32_t)hit->contact_id : -1,
                   hit->segment, hit->kind, hit->raw_grade, hit->candidate_grade);
        }
    }
    CHECK(session && count == 0);
    rm64_papa_destroy(session);
}

int main(int argc, char** argv) {
    const int trace = argc == 3 && strcmp(argv[1], "--slot-reuse-trace") == 0;
    CHECK((argc == 2 || trace) && rm64_papa_get_abi_version() == RM64_PAPA_ABI_VERSION);
    FILE* input = fopen(argv[trace ? 2 : 1], "rb");
    CHECK(input != NULL && fseek(input, 0, SEEK_END) == 0);
    const long size = ftell(input);
    CHECK(size > 0 && fseek(input, 0, SEEK_SET) == 0);
    char* mde = malloc((size_t)size);
    CHECK(mde != NULL && fread(mde, 1, (size_t)size, input) == (size_t)size);
    CHECK(fclose(input) == 0);
    if (trace) {
        slot_reuse_trace(mde, (size_t)size);
        free(mde);
        return EXIT_SUCCESS;
    }
    long_frame_during_pair(mde, (size_t)size);
    quit_before_first_judgement(mde, (size_t)size);
    hud_star_points_through_pause(mde, (size_t)size);
    manual_then_quit(mde, (size_t)size);
    paused_fifo_before_continue(mde, (size_t)size);
    timed_role_through_pause(mde, (size_t)size, 1002);
    timed_role_through_pause(mde, (size_t)size, 1012);
    fail_with_other_finger_held(mde, (size_t)size);
    opening_fifo_boundary(mde, (size_t)size);
    automatic_to_result(mde, (size_t)size, 0);
    automatic_to_result(mde, (size_t)size, 1);
    free(mde);
    return EXIT_SUCCESS;
}
