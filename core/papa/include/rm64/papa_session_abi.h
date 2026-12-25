#ifndef RM64_PAPA_SESSION_ABI_H
#define RM64_PAPA_SESSION_ABI_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct rm64_papa_session rm64_papa_session;

enum {
    RM64_PAPA_ABI_VERSION = 1,
    RM64_PAPA_OK = 0,
    RM64_PAPA_INVALID = 1,
    RM64_PAPA_BAD_STATE = 2,
    RM64_PAPA_NO_RESULT = 3,
    RM64_PAPA_EVENTS_EXPIRED = 4,
    RM64_PAPA_INTERNAL = 5,
    RM64_PAPA_NO_CAMERA = 6,
    RM64_PAPA_OFFSET_NOT_SAVED = 7
};

enum { RM64_PAPA_ORDINARY = 0, RM64_PAPA_DEMONSTRATION = 1, RM64_PAPA_AUTO_REPLAY = 2 };
enum { RM64_PAPA_ENTER = 1, RM64_PAPA_PAUSE, RM64_PAPA_CONTINUE, RM64_PAPA_QUIT,
       RM64_PAPA_REVIVE_ACCEPTED, RM64_PAPA_REVIVE_REJECTED, RM64_PAPA_PAUSE_FORCED,
       RM64_PAPA_APP_FOREGROUND,
       RM64_PAPA_ROLE_INTRO_ARRIVED }; /* Ordinary role mask's incoming animation completed. */
enum { RM64_PAPA_DOWN = 1, RM64_PAPA_MOVE, RM64_PAPA_UP };
enum {
    RM64_PAPA_PHASE_ENTERING = 0, RM64_PAPA_PHASE_GATED, RM64_PAPA_PHASE_PLAYING,
    RM64_PAPA_PHASE_PAUSED, RM64_PAPA_PHASE_FINISHED
};
enum { RM64_PAPA_COMPLETED = 0, RM64_PAPA_FAILED, RM64_PAPA_QUIT_OUTCOME };
enum {
    RM64_PAPA_GATE_MODAL = 1u << 0,
    RM64_PAPA_GATE_NO_MISS_NOTICE = 1u << 1, /* Notice root visible and at least one of its four clips playing. */
    RM64_PAPA_GATE_ITEMS = 1u << 2,
    RM64_PAPA_GATE_ROLE_MASK = 1u << 3,
    RM64_PAPA_GATE_COUNTDOWN = 1u << 4
};
enum { RM64_PAPA_EVENT_MUSIC = 1, RM64_PAPA_EVENT_JUDGEMENT, RM64_PAPA_EVENT_DEMO_TOUCH,
       RM64_PAPA_EVENT_NO_MISS_NOTICE, RM64_PAPA_EVENT_REVIVE_OFFER, RM64_PAPA_EVENT_REVIVE_PROTECTION,
       RM64_PAPA_EVENT_RUNTIME_MISS_IMMUNITY, RM64_PAPA_EVENT_DEMO_EXIT,
       RM64_PAPA_EVENT_DEMO_GUIDE, RM64_PAPA_EVENT_RESULT_SUMMARY, RM64_PAPA_EVENT_RESULT_STAGE,
       RM64_PAPA_EVENT_JUDGEMENT_ITEM, RM64_PAPA_EVENT_ITEM_STAR_GAIN, RM64_PAPA_EVENT_ROLE_REVIVE,
       RM64_PAPA_EVENT_NOTE_SOUND, RM64_PAPA_EVENT_MUSIC_VOLUME, RM64_PAPA_EVENT_ROLE_NOTICE,
       RM64_PAPA_EVENT_STAGE_SOUND, RM64_PAPA_EVENT_PAID_REVIVE,
       RM64_PAPA_EVENT_ROLE_INTRO_EXIT }; /* Begin the outgoing animation. No payload. */
enum { RM64_PAPA_NOTE_SOUND_PLAY = 1, RM64_PAPA_NOTE_SOUND_STOP };
enum { RM64_PAPA_STAGE_SOUND_CONTINUE = 12 }; /* song/start_time.wav, once if sound is enabled. */
enum { RM64_PAPA_ITEM_MISS_TO_GREAT = 101, RM64_PAPA_ITEM_GREAT_TO_PERFECT = 102 };
enum { RM64_PAPA_ITEM_EFFECTS_MAX = 99 };
enum { RM64_PAPA_RESULT_SUMMARY_SIZE = 40 };
enum { RM64_PAPA_STAGE_FAILED = 0x24, RM64_PAPA_STAGE_RESULT = 0x25 };
enum { RM64_PAPA_DEMO_BEFORE_TOUCH = 1, RM64_PAPA_DEMO_FOLLOW, RM64_PAPA_DEMO_SLIDE,
       RM64_PAPA_DEMO_RELEASE };
enum { RM64_PAPA_MUSIC_PLAY = 1, RM64_PAPA_MUSIC_PAUSE, RM64_PAPA_MUSIC_RESUME,
       RM64_PAPA_MUSIC_STOP, RM64_PAPA_MUSIC_PLAY_ALL_COMBO, RM64_PAPA_MUSIC_PLAY_TITLE_BGM };
enum { RM64_PAPA_NO_MISS_SHOW = 1, RM64_PAPA_NO_MISS_HIDE };
enum { RM64_PAPA_PROTECTION_START = 1, RM64_PAPA_PROTECTION_END };
enum {
    RM64_PAPA_NOTE_HEAD = 0, RM64_PAPA_NOTE_SEGMENT, RM64_PAPA_NOTE_EARLY_UP,
    RM64_PAPA_NOTE_OUTSIDE, RM64_PAPA_NOTE_TIMEOUT, RM64_PAPA_NOTE_FILL, RM64_PAPA_NOTE_SLIDE
};
enum { RM64_PAPA_POSE_TAP = 1, RM64_PAPA_POSE_SLIDE, RM64_PAPA_POSE_HOLD, RM64_PAPA_POSE_LONG_SLIDE };
enum { RM64_PAPA_ACTOR_OPEN = 0, RM64_PAPA_ACTOR_HELD, RM64_PAPA_ACTOR_CLOSED };

typedef struct {
    uint32_t id;
    /* Role 1012 supplies property 1 from the personal-version query hook. */
    int32_t timing_property_1, miss_protection_8, great_upgrade_9, long_fill_10;
    int32_t tail_fill_13, revive_cooldown_seconds_16, grade_protection_17;
    int32_t dream_protection_19, dream_long_fill_20;
} rm64_papa_role_config;

typedef struct {
    int32_t life_capacity, life_per_hit, life_per_miss, starting_star_bonus, star_loss_per_miss;
} rm64_papa_life_config;

typedef struct {
    int32_t selected_chart_level; /* 0..255 as in the selected row, -1 for no row. */
    int32_t bonus_max_level, bonus_points, miss_loss;
} rm64_papa_star_setup;

typedef struct {
    uint64_t round_id;
    uint32_t mode;
    int32_t selected_song_seconds, saved_offset_ms;
    rm64_papa_role_config role;
    rm64_papa_life_config life;
} rm64_papa_setup;

typedef struct {
    int32_t prices[5]; /* Nonpositive entries stop play. Attempt 4 and later use slot 4. */
    int32_t protection_ms;
} rm64_papa_revive_setup;

typedef struct {
    int32_t miss_to_great, great_to_perfect;
} rm64_papa_judgement_items;

typedef struct {
    rm64_papa_judgement_items judgement_items;
    uint32_t miss_immunity;
    float star_gain_per_hit;
} rm64_papa_item_state;

typedef struct {
    uint32_t indicator_id; /* 101, 102 or 122. Zero for an unused row. */
    int32_t remaining; /* -1 for the unnumbered 122 badge. */
} rm64_papa_item_indicator;

typedef struct {
    uint32_t count;
    rm64_papa_item_indicator rows[3]; /* Compact, in original HUD order. */
} rm64_papa_item_hud;

typedef struct {
    uint32_t attempt; /* Zero-based. */
    int32_t price;
} rm64_papa_revive_offer;

typedef struct {
    int64_t elapsed_ms, last_revive_ms; /* Role clock; -1 if never used. */
    int32_t cooldown_display_seconds; /* Original HUD value, zero if ready. */
    uint32_t enabled;
} rm64_papa_role_revive_state;

typedef struct {
    uint32_t action, id;
    int16_t x, y; /* Original PaPa logical touch coordinates. In Android playback id is the native slot. */
} rm64_papa_input;

enum { RM64_PAPA_TOUCH_SLOT_COUNT = 10 };
typedef struct {
    int32_t pointer_id;
    uint32_t active;
} rm64_papa_touch_slot;

typedef struct {
    rm64_papa_touch_slot slots[RM64_PAPA_TOUCH_SLOT_COUNT];
} rm64_papa_touch_slots;

typedef struct {
    int32_t pointer_id, view_x, view_y; /* Current View coordinates after Java float-to-int conversion. */
} rm64_papa_view_pointer;

typedef struct {
    int16_t last_x, last_y; /* Initialize to zero for a fresh TouchScreen. */
} rm64_papa_touch_dispatch;

typedef struct {
    int32_t delta_ms;
    uint32_t gates;
    double camera_x, camera_y, camera_size;
} rm64_papa_frame_input;

typedef struct {
    double length_seconds, default_camera_size, canvas_width, canvas_height; /* Runtime camera default is 320. */
    uint32_t note_count, judgement_count, camera_key_count;
} rm64_papa_chart_info;

typedef struct {
    double x, y, size;
} rm64_papa_camera_pose;

typedef struct {
    int32_t stage_clock_ms;
    rm64_papa_camera_pose camera;
    float bpm, beat_origin_ms, beat_scale;
} rm64_papa_timeline;

typedef struct {
    uint32_t has_transform;
    int32_t x, y; /* Image top-left in original 960x640 logical pixels. */
    float scale_x, scale_y;
} rm64_papa_background_transform;

typedef struct {
    uint32_t initialized;
    int32_t previous_pose_ms;
} rm64_papa_slide_uv_clock;

typedef struct {
    double x, y;
} rm64_papa_point;

typedef struct {
    float x, y, u, v;
} rm64_papa_ribbon_vertex;

typedef struct {
    int64_t first, count;
} rm64_papa_vertex_range;

typedef struct {
    int32_t id;
    uint32_t has_path;
    rm64_papa_vertex_range body, secondary;
    uint64_t secondary_generated_vertices;
} rm64_papa_path_draw_ranges;

typedef struct {
    rm64_papa_point position;
    uint32_t sample_index;
} rm64_papa_path_cursor;

typedef struct {
    int32_t id, show_tick_ms, head_tick_ms, end_tick_ms;
    uint32_t kind, state;
    int32_t segment;
    uint32_t has_primary_contact, primary_contact;
    rm64_papa_point center;
    float draw_factor, approach_scale;
    uint32_t path_sample_count;
    rm64_papa_path_cursor path_head, path_outer;
    uint32_t draw_arrow, draw_link;
    double arrow_rotation;
    int32_t link_note_id;
    rm64_papa_point link_position;
} rm64_papa_note_pose;

enum { RM64_PAPA_NOTE_LINK_VERTEX_COUNT = 6 };

typedef struct {
    int32_t id;
    float cue_factor;
    uint32_t has_link, link_alpha;
    int32_t link_anchor_x, link_anchor_y;
    float link_scale;
    /* Two triangles, offsets relative to the projected anchor before applying link_scale. */
    rm64_papa_point link_offsets[RM64_PAPA_NOTE_LINK_VERTEX_COUNT];
} rm64_papa_note_overlays;

typedef struct {
    int32_t countdown_picture; /* -1 if there is no picture request. */
    uint32_t withdraw_countdown, gameplay_updated, ignored_inputs;
    uint32_t demonstration_exit_stage; /* Mirror of DEMO_EXIT, or 0. Consume the request once. */
} rm64_papa_frame_output;

typedef struct {
    int32_t stage_clock_ms, note_id, segment;
    uint32_t kind, has_contact, contact_id;
    int32_t raw_grade, candidate_grade, adjusted_grade, score, life;
} rm64_papa_judgement_event;

enum { RM64_PAPA_FEEDBACK_MAX = 4 };
typedef struct {
    int32_t note_id, x, y; /* Original logical actor anchor, rounded toward zero. */
    int32_t raw_grade, adjusted_grade;
    uint32_t has_contact, contact_id;
    uint32_t combo_before;
    uint32_t has_hit_actor; /* Original extra actor runs for adjusted_grade != MISS. */
} rm64_papa_judgement_feedback;

typedef struct {
    uint32_t count; /* Rows in display order. The zero-based row is the original actor ordinal. */
    rm64_papa_judgement_feedback rows[RM64_PAPA_FEEDBACK_MAX];
} rm64_papa_feedback_batch;

typedef struct {
    uint32_t resource_uid; /* SpriteConfig UID. 0 means no hit actor for this row. */
    float scale;
    int32_t rotation_degrees; /* Original short Slide transform request. */
    uint32_t repeat_after_ms; /* 0 means no on-rebind restart. Otherwise strict greater-than. */
} rm64_papa_hit_fx;

/* Request to a demonstration actor. The actor applies its own state gates.
   Link selects the original secondary actor slot. Direction is used only for
   SLIDE and follows the original Up, Down, Left, Right, UL, UR, DL, DR order.
   RELEASE follows the corresponding simulated UP. On a visible actor the
   request stores stage_clock_ms as the exit start. The original actor uses
   abs(actor_clock_ms - start) for the 200 ms ramp from 0.8 to 1.0 and hides
   once elapsed exceeds the duration. An absent or hidden actor ignores it. */
typedef struct {
    int32_t stage_clock_ms, note_id, duration_ms;
    uint32_t kind, use_link_actor, direction;
    float x, y; /* Logical screen coordinates. Slide and Release pass (0, 0). */
} rm64_papa_demonstration_guide;

typedef struct {
    uint64_t sequence;
    uint32_t type;
    union {
        uint32_t music;
        float background_volume; /* MUSIC_VOLUME gain for the background channel. */
        uint32_t demonstration_exit_stage;
        rm64_papa_demonstration_guide demonstration_guide;
        uint8_t result_summary[RM64_PAPA_RESULT_SUMMARY_SIZE];
        uint32_t result_stage;
        struct { int32_t stage_clock_ms, note_id, segment, remaining; uint32_t effect_id; } judgement_item;
        float item_star_gain_per_hit;
        struct { int32_t stage_clock_ms, restored_life; } role_revival;
        struct { int32_t stage_clock_ms, restored_life; } paid_revival;
        struct { int32_t stage_clock_ms, note_id, segment; uint32_t code; } role_notice;
        struct { int32_t stage_clock_ms, note_id; uint32_t sound_id, action; } note_sound;
        struct { int32_t stage_clock_ms; uint32_t sound_id; } stage_sound;
        uint32_t no_miss_notice;
        uint32_t revive_protection;
        rm64_papa_revive_offer revive_offer;
        struct { int32_t stage_clock_ms, note_id, segment; } runtime_miss_immunity;
        rm64_papa_judgement_event judgement;
        struct {
            int32_t origin_note_id;
            rm64_papa_input touch;
        } demonstration;
    } value;
} rm64_papa_event;

typedef struct {
    uint64_t round_id, latest_event_sequence;
    uint32_t phase;
    int32_t stage_clock_ms, score, life;
    uint32_t combo, max_combo, stars, amazing, perfect, great, miss;
} rm64_papa_snapshot_data;

typedef struct {
    uint32_t initialized, has_progress;
    int32_t stage_clock_ms, score, life;
    uint32_t stars;
    float progress; /* Original pre-advance ratio, with the HUD's upper cap. */
} rm64_papa_hud;

enum { RM64_PAPA_TIMING_BUCKET_COUNT = 10 };
typedef struct {
    /* Original absolute offset bins [0,10], [11,20], ..., [91,100] ms. */
    uint16_t absolute_offset_hits[RM64_PAPA_TIMING_BUCKET_COUNT];
} rm64_papa_timing_stats;

typedef struct {
    int64_t note_pose_clock_ms;
    uint32_t active_note_count;
} rm64_papa_pose_data;

typedef struct {
    uint32_t id, active, has_matched_note;
    int32_t matched_note_id, down_clock_ms, last_match_clock_ms;
    int16_t x, y, last_match_x, last_match_y;
} rm64_papa_contact_state;

enum { RM64_PAPA_CONTACT_MARKER_COUNT = 4 };

typedef struct {
    int16_t x, y;
} rm64_papa_contact_marker;

typedef struct {
    uint32_t visible_mask; /* Bit i refers to original contact ID i. */
    rm64_papa_contact_marker slots[RM64_PAPA_CONTACT_MARKER_COUNT];
} rm64_papa_contact_markers;

typedef struct {
    rm64_papa_snapshot_data terminal;
    uint32_t outcome, has_natural_summary; /* True only for ordinary completion. */
    int32_t record_score;
    int32_t finalized_score; /* Computed on completion and failure. */
    float chart_hit_ratio, combo_ratio; /* A completed zero-note chart has an undefined hit ratio (quiet NaN). */
    uint32_t all_amazing_or_perfect;
} rm64_papa_result;

typedef struct {
    uint32_t perfect_added, miss_reduced; /* Display as Perfect +N and Miss -N. */
} rm64_papa_role_feedback;

typedef struct {
    int32_t property_8, property_13, property_17, property_9, property_10;
} rm64_papa_role_charges;

enum { RM64_PAPA_ROLE_RESULT_TIP_MAX = 3 };

typedef struct {
    uint32_t property_id, kind, text_key;
    int32_t value;
} rm64_papa_role_result_tip;

typedef struct {
    uint32_t count;
    rm64_papa_role_result_tip rows[RM64_PAPA_ROLE_RESULT_TIP_MAX];
} rm64_papa_role_result_tips;

uint32_t rm64_papa_get_abi_version(void);
/* Caller-owned mapper for Android physical pointer IDs. Initialize once when the
   input stream starts. Keep it across a normal or forced pause. */
int32_t rm64_papa_touch_slots_init(rm64_papa_touch_slots* mapper);
/* Original stage-leave reset. Marks all slots inactive without synthesizing UP.
   The caller discards its pending delivery queue at the same boundary. */
int32_t rm64_papa_touch_slots_clear(rm64_papa_touch_slots* mapper);
/* Routes one logical DOWN/MOVE/UP sample. An unadmitted edge returns OK with
   emitted=0. For Android CANCEL call with UP for each listed pointer in order. */
int32_t rm64_papa_touch_slots_route(rm64_papa_touch_slots* mapper, uint32_t action,
                                   int32_t pointer_id, int16_t x, int16_t y,
                                   rm64_papa_input* out, uint32_t* emitted);
/* Routes original Android View pixels after Java float-to-int conversion.
   View dimensions are the positive dimensions used by the renderer. */
int32_t rm64_papa_touch_slots_route_view(rm64_papa_touch_slots* mapper, uint32_t action,
                                        int32_t pointer_id, int32_t view_x, int32_t view_y,
                                        int32_t view_width, int32_t view_height,
                                        rm64_papa_input* out, uint32_t* emitted);
/* Routes one accepted Android MotionEvent using its encoded getAction() and
   current pointers in Android pointer-index order. DOWN/UP use the encoded
   index, MOVE/CANCEL visit every current pointer (no historical samples).
   Supply output capacity for the selected span (one or pointer_count).
   Events are ready to enqueue; actual FIFO timing remains the caller's. */
int32_t rm64_papa_touch_slots_route_motion_event(rm64_papa_touch_slots* mapper, uint32_t android_action,
                                                const rm64_papa_view_pointer* pointers, uint32_t pointer_count,
                                                int32_t view_width, int32_t view_height,
                                                rm64_papa_input* out, uint32_t capacity, uint32_t* written);
/* Apply the original FIFO gate once per renderer input pass, even with an
   empty queue. Zero permits draining. Positive values decrement but defer
   the whole pass. Negative values defer without changing. This does not gate
   the stage update. The caller owns the gate value and pending FIFO. */
int32_t rm64_papa_touch_dispatch_gate(int32_t* remaining_frames, uint32_t* may_pop);
/* Call on each dequeued slot event before stage delivery. Repeated MOVE coordinates
   yield emitted=0 even for another slot. Retain this state across pause and slot clear. */
int32_t rm64_papa_touch_dispatch_filter(rm64_papa_touch_dispatch* dispatch,
                                        const rm64_papa_input* input, uint32_t* emitted);
/* Reproduces the original renderer's delta between successive low 32-bit
   millisecond samples. Keep this sampling outside the session. */
int32_t rm64_papa_android_frame_delta(uint32_t previous_ms, uint32_t current_ms);
/* Computes the three original PaPa life fields from effective role properties
   2, 4 and 5. Leaves the selection, role counters and star settings intact. */
int32_t rm64_papa_setup_role_life(rm64_papa_setup* setup, int32_t property_2,
                                 int32_t property_4, int32_t property_5);
/* Copies the MDE. Setup contains effective in-round role properties.
   AUTO_REPLAY exercises ordinary play with generated inputs. Pass an empty input
   batch and treat DEMO_TOUCH events as observation of already submitted inputs. */
int32_t rm64_papa_create(const rm64_papa_setup* setup, const void* mde, size_t length,
                        rm64_papa_session** out);
void rm64_papa_destroy(rm64_papa_session* session);
int32_t rm64_papa_chart_info_get(const rm64_papa_session* session, rm64_papa_chart_info* out);
/* Queries authored keys only. The caller supplies the effective pose to step. */
int32_t rm64_papa_camera_at(const rm64_papa_session* session, int32_t stage_ms,
                           rm64_papa_camera_pose* out);
/* Effective native stage pose. Loaded at tick zero and refreshed after
   successful gameplay updates. Use its camera for the next input frame. */
int32_t rm64_papa_timeline_get(const rm64_papa_session* session, rm64_papa_timeline* out);
/* Uses the published chart camera. Call with the loaded sprite frame's positive
   pixel dimensions. Without authored camera keys the original leaves the
   background actor untouched, reported here as has_transform=0. */
int32_t rm64_papa_background_transform_get(const rm64_papa_session* session, uint32_t frame_width,
                                           uint32_t frame_height, rm64_papa_background_transform* out);
/* Display targets at the last HUD refresh. Paused touch judgements can change
   the ledger before the next HUD refresh. */
int32_t rm64_papa_hud_get(const rm64_papa_session* session, rm64_papa_hud* out);
/* Truncated points supplied to the last HUD refresh. Before ENTER: BAD_STATE. */
int32_t rm64_papa_hud_star_points_get(const rm64_papa_session* session, int32_t* out);

/* Optional before ENTER in ordinary play. The caller handles the offer and
   reports the outcome using REVIVE_ACCEPTED or REVIVE_REJECTED. */
int32_t rm64_papa_configure_revival(rm64_papa_session* session, const rm64_papa_revive_setup* setup);
/* Optional before ENTER in ordinary play. Supplies effective original
   effect counters 101 and 102, after the host resolves equipped items. */
int32_t rm64_papa_configure_judgement_items(rm64_papa_session* session, const rm64_papa_judgement_items* setup);
/* Applies the accepted original PaPa effect reply after ENTER. One successful
   call starts an event batch and replaces tracked item counters and presence. */
int32_t rm64_papa_apply_item_effects(rm64_papa_session* session, const uint16_t* ids, uint32_t count);
int32_t rm64_papa_item_state_get(const rm64_papa_session* session, rm64_papa_item_state* out);
/* Read-only projection of the three original HUD actor slots. */
int32_t rm64_papa_item_hud_get(const rm64_papa_session* session, rm64_papa_item_hud* out);
/* Optional before ENTER. Apply the selected PaPa row and GameInfo.xml values. */
int32_t rm64_papa_configure_stars(rm64_papa_session* session, const rm64_papa_star_setup* setup);
/* Optional before ENTER. Carry the original process's texture clock across
   replacement rounds. An uninitialized value models a cold process. */
int32_t rm64_papa_configure_slide_uv_clock(rm64_papa_session* session, const rm64_papa_slide_uv_clock* clock);
int32_t rm64_papa_slide_uv_clock_get(const rm64_papa_session* session, rm64_papa_slide_uv_clock* out);
/* Optional before ENTER for a time-limited role. Supply the low 32 bits of
   wall-clock milliseconds used by the original Character lifetime fields.
   Set setup.role.timing_property_1 to the effective value while valid.
   Role 1012 uses its fixed property 1 value (120) without sampling the clock.
   Zero duration is unlimited. With a nonzero duration, read_clock is called
   synchronously for each primary judgement window and a configured positive
   property 18 when building the result tips. Return zero on clock failure.
   Keep the context alive through the round and do not reenter the session. */
typedef uint32_t (*rm64_papa_role_wall_clock_ms)(void* context);
int32_t rm64_papa_configure_role_timing_lifetime(rm64_papa_session* session, uint32_t started_ms,
                                               uint32_t duration_ms, rm64_papa_role_wall_clock_ms read_clock,
                                               void* context);
/* Optional before ENTER. Role property 18 while valid, for the result score tip. */
int32_t rm64_papa_configure_role_score_property(rm64_papa_session* session, int32_t property_18);
/* Apply presence (0 or 1) of original active effect 220 for this ordinary round.
   Apply again when the original active effect list is replaced. */
int32_t rm64_papa_set_runtime_miss_immunity(rm64_papa_session* session, uint32_t enabled);
/* PAUSE is the stage button route, PAUSE_FORCED is the application-inactive
   route. On successful pause, withdraw any displayed countdown.
   CONTINUE represents the pause-menu button. It and REVIVE_ACCEPTED emit
   STAGE_SOUND before the next countdown step. Drain the control batch first.
   REVIVE_ACCEPTED then emits PAID_REVIVE for the restored life and revive actor.
   The separate REVIVE_PROTECTION starts in the first admitted gameplay frame.
   APP_FOREGROUND continues a paused tutorial without this sound request.
   It leaves ordinary play and automatic ordinary replay unchanged. */
int32_t rm64_papa_control(rm64_papa_session* session, uint32_t action);
int32_t rm64_papa_saved_offset_get(const rm64_papa_session* session, int32_t* offset_ms);
/* Save the proposed total synchronously. Return nonzero only on durable success.
   Do not reenter or release this session from the callback. On success only the
   saved total and stage clock change. The caller owns settings storage. */
typedef int32_t (*rm64_papa_offset_save)(void* context, int32_t proposed_offset_ms);
int32_t rm64_papa_adjust_paused_offset(rm64_papa_session* session, int32_t delta_ms,
                                       rm64_papa_offset_save save, void* context);
/* Deliver a prefix of the stage's FIFO without updating the stage. For a
   synchronous UI control, dispatch through its triggering edge, drain those
   events, submit the control and dispatch the suffix. Deferred UI controls
   run after the FIFO. Step once per frame without resending dispatched edges. */
int32_t rm64_papa_dispatch_inputs(rm64_papa_session* session, const rm64_papa_input* inputs,
                                 uint32_t count, uint32_t* ignored);
/* Supply the logical contacts delivered for this frame, in dispatch order.
   All contacts use the current stage clock before the update. delta_ms advances
   that clock only when the stage update is admitted. Input capture timestamps,
   media position and the post-update clock do not assign a contact's note time.
   External edges in the tutorial are ignored, as at the original JNI entry. */
int32_t rm64_papa_step(rm64_papa_session* session, const rm64_papa_frame_input* frame,
                      const rm64_papa_input* inputs, uint32_t count, rm64_papa_frame_output* out);
/* Normal authored-chart path. Uses the session's current MDE camera for this
   input batch and publishes the next camera only after an admitted update. */
int32_t rm64_papa_step_chart(rm64_papa_session* session, int32_t delta_ms, uint32_t gates,
                             const rm64_papa_input* inputs, uint32_t count, rm64_papa_frame_output* out);
int32_t rm64_papa_snapshot(const rm64_papa_session* session, rm64_papa_snapshot_data* out);
/* Feedback emitted by the last successful step. Input-only dispatch and
   stage-changing controls clear the visible batch. Only rows [0,count) are written. */
int32_t rm64_papa_feedback_get(const rm64_papa_session* session, rm64_papa_feedback_batch* out);
/* Shares the current feedback batch's index and lifetime. The renderer owns
   actor reuse, elapsed times and animation playback. */
int32_t rm64_papa_hit_fx_get(const rm64_papa_session* session, uint32_t feedback_index, rm64_papa_hit_fx* out);
int32_t rm64_papa_timing_stats_get(const rm64_papa_session* session, rm64_papa_timing_stats* out);
int32_t rm64_papa_role_revive_state_get(const rm64_papa_session* session, rm64_papa_role_revive_state* out);
int32_t rm64_papa_pose_snapshot(const rm64_papa_session* session, rm64_papa_pose_data* out);
/* World-space poses for the current active queue, including closed notes that
   remain queued for their exit. Pages are stable until the next mutating call. */
int32_t rm64_papa_read_notes(const rm64_papa_session* session, uint32_t first,
                            rm64_papa_note_pose* out, uint32_t capacity, uint32_t* written);
/* Same index and clock as read_notes. Counts are signed native request values.
   The original default mesh draw reads count / 2 slots from first for a
   positive count. Read only generated slots. Secondary is the Hold marker
   mesh or the second LongSlide body mesh. */
int32_t rm64_papa_path_draw_ranges_at(const rm64_papa_session* session, uint32_t active_index,
                                     rm64_papa_path_draw_ranges* out);

typedef struct {
    uint32_t mode, frame; /* Original resource selector. */
} rm64_papa_sprite_frame;

typedef struct {
    int32_t id;
    uint32_t has_long_frames;
    rm64_papa_sprite_frame head, body, secondary, outer_marker;
} rm64_papa_long_note_frames;

/* Long-note frame selections for the next render pass, in read_notes order.
   Secondary selects the Hold marker mesh or the second LongSlide mesh.
   Tap and Slide return has_long_frames=0. */
int32_t rm64_papa_long_note_frames_at(const rm64_papa_session* session, uint32_t active_index,
                                     rm64_papa_long_note_frames* out);

typedef struct {
    int32_t x, y; /* Original 960x640 logical pixels, truncated toward zero. */
    float scale;
} rm64_papa_sprite_placement;

typedef struct {
    int32_t id;
    uint32_t has_layout, head_alpha;
    rm64_papa_sprite_placement head, body, outer_marker;
} rm64_papa_long_note_layout;

/* Same active-note index as read_notes. Body and secondary share a placement.
   The long-note draw pass enables both mesh actors and the outer marker and
   hides the common arrow actor. Mesh culling uses path_draw_ranges_at.
   has_layout is zero when the note has no generated path samples. */
int32_t rm64_papa_long_note_layout_at(const rm64_papa_session* session, uint32_t active_index,
                                     rm64_papa_long_note_layout* out);
typedef struct {
    int32_t id;
    uint32_t has_layout, alpha, arrow_visible;
    rm64_papa_sprite_frame head_frame, approach_frame, arrow_frame;
    rm64_papa_sprite_placement head, approach, chart_arrow;
    /* Original degrees passed to the sprite rotation setter, before normalization.
       Both moving and fixed sprites rotate about head.x/head.y. The chart arrow
       rotates about the same point and has its own rotation. */
    float rotation_degrees, arrow_rotation_degrees;
} rm64_papa_short_note_layout;

/* Tap and short Slide draw placements, in read_notes order. Hold and LongSlide
   return has_layout=0. Alpha is shared by head, approach and visible chart arrow. */
int32_t rm64_papa_short_note_layout_at(const rm64_papa_session* session, uint32_t active_index,
                                      rm64_papa_short_note_layout* out);
/* Same active-note indices as read_notes. Link projection produces logical
   pixels. A LongSlide link reactivated after retirement retains its last
   projected sprite transform. Hidden-link fields are zero. */
int32_t rm64_papa_read_note_overlays(const rm64_papa_session* session, uint32_t first,
                                    rm64_papa_note_overlays* out, uint32_t capacity, uint32_t* written);
/* Current contact vector in the original dispatch order. A detached contact
   remains visible with active=0 until UP. Last match fields survive detachment. */
int32_t rm64_papa_read_contacts(const rm64_papa_session* session, uint32_t first,
                               rm64_papa_contact_state* out, uint32_t capacity, uint32_t* written);
/* The four original screen-space markers. An existing contact stays visible
   through detachment or pause until its physical UP. Hidden slots are zeroed. */
int32_t rm64_papa_contact_markers_get(const rm64_papa_session* session, rm64_papa_contact_markers* out);
/* Sampled world-space points of a currently active long note. Clip cursors
   are supplied by read_notes. Pass the note ID from that same snapshot. */
int32_t rm64_papa_read_path(const rm64_papa_session* session, int32_t note_id, uint32_t first,
                           rm64_papa_point* out, uint32_t capacity, uint32_t* written);
/* Authored body triangles for the same active path. X is right, Y is down,
   with offsets from the first point returned by read_path. Six vertices per
   interval. Apply the current frame's clip cursors separately. */
int32_t rm64_papa_read_ribbon(const rm64_papa_session* session, int32_t note_id, uint32_t first,
                             rm64_papa_ribbon_vertex* out, uint32_t capacity, uint32_t* written);
/* The second LongSlide body with the V coordinates of this frame.
   Uses the same origin and pagination as read_ribbon. Hold has no overlay. */
int32_t rm64_papa_read_slide_overlay(const rm64_papa_session* session, int32_t note_id, uint32_t first,
                                    rm64_papa_ribbon_vertex* out, uint32_t capacity, uint32_t* written);
/* Hold section-marker triangles. X is right, Y is down, with offsets from
   the note's original position. Only generated vertices are returned. A
   LongSlide has no Hold markers. A short page indicates the end of the data.
   Pass a non-null origin to copy the stable world-space anchor. */
int32_t rm64_papa_read_hold_markers(const rm64_papa_session* session, int32_t note_id, uint32_t first,
                                   rm64_papa_ribbon_vertex* out, uint32_t capacity, uint32_t* written,
                                   rm64_papa_point* origin);
/* Events remain available until the next successful control or step. after_sequence
   is exclusive, 0 for the first event. On success written can be less than capacity. */
int32_t rm64_papa_read_events(const rm64_papa_session* session, uint64_t after_sequence,
                             rm64_papa_event* out, uint32_t capacity, uint32_t* written);
int32_t rm64_papa_result_get(const rm64_papa_session* session, rm64_papa_result* out);
/* Returns tip counters for this round. After termination the counters are frozen. */
int32_t rm64_papa_role_feedback_get(const rm64_papa_session* session, rm64_papa_role_feedback* out);
/* Remaining round counters. For role 1017, slots 17/10 carry properties 19/20. */
int32_t rm64_papa_role_charges_get(const rm64_papa_session* session, rm64_papa_role_charges* out);
/* Populate an original local result view after natural completion. Rows use
   original display order. A configured timed score property is sampled here.
   Keep the returned rows for the open view until it is rebuilt. */
int32_t rm64_papa_role_result_tips_get(const rm64_papa_session* session, rm64_papa_role_result_tips* out);

#ifdef __cplusplus
}
#endif
#endif
