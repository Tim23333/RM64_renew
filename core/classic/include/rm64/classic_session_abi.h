#ifndef RM64_CLASSIC_SESSION_ABI_H
#define RM64_CLASSIC_SESSION_ABI_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct rm64_classic_session rm64_classic_session;
typedef uint32_t rm64_classic_status;

enum {
    RM64_CLASSIC_OK = 0,
    RM64_CLASSIC_INVALID_ARGUMENT = 1,
    RM64_CLASSIC_INVALID_STATE = 2,
    RM64_CLASSIC_INVALID_IMD = 3,
    RM64_CLASSIC_UNSUPPORTED_CHART = 4,
    RM64_CLASSIC_STALE_CONTEXT = 5,
    RM64_CLASSIC_CLOCK_ORDER = 6,
    RM64_CLASSIC_NOT_READY = 7,
    RM64_CLASSIC_INTERNAL_ERROR = 8,
};

enum {
    RM64_CLASSIC_PREPARED = 1, RM64_CLASSIC_PLAYING = 2, RM64_CLASSIC_PAUSED = 3,
    RM64_CLASSIC_COMPLETED = 4, RM64_CLASSIC_FAILED = 5, RM64_CLASSIC_QUIT = 6, RM64_CLASSIC_REVERSING = 7,
};

enum { RM64_CLASSIC_OUTCOME_COMPLETE = 0, RM64_CLASSIC_OUTCOME_FAILED = 1, RM64_CLASSIC_OUTCOME_QUIT = 2 };
enum { RM64_CLASSIC_EASY = 0, RM64_CLASSIC_NORMAL = 1, RM64_CLASSIC_HARD = 2,
       RM64_CLASSIC_MAXIMUM = 3, RM64_CLASSIC_SPECIAL = 4 };
enum { RM64_CLASSIC_DOWN = 0, RM64_CLASSIC_MOVE = 1, RM64_CLASSIC_UP = 2, RM64_CLASSIC_CANCEL_ALL = 3 };
enum { RM64_CLASSIC_ST_OFF = 0, RM64_CLASSIC_ST_AUTO = 1, RM64_CLASSIC_ST_MANUAL = 2 };
enum { RM64_CLASSIC_RATE_HALF = 1, RM64_CLASSIC_RATE_NORMAL = 2, RM64_CLASSIC_RATE_DOUBLE = 4 };
enum { RM64_CLASSIC_ENDING_NONE = 0, RM64_CLASSIC_ENDING_PENDING = 1, RM64_CLASSIC_ENDING_ACKNOWLEDGED = 2 };
enum { RM64_CLASSIC_FAILURE_INTERNAL = 1, RM64_CLASSIC_FAILURE_MEDIA = 2, RM64_CLASSIC_FAILURE_HOST = 3 };
enum {
    RM64_CLASSIC_IMD_BAD_SELECTION = 1, RM64_CLASSIC_IMD_SHORT_HEADER = 2,
    RM64_CLASSIC_IMD_SHORT_TEMPO_TABLE = 3, RM64_CLASSIC_IMD_INVALID_TEMPO = 4,
    RM64_CLASSIC_IMD_INVALID_MARKER = 5, RM64_CLASSIC_IMD_NOTE_COUNT = 6,
    RM64_CLASSIC_IMD_UNSUPPORTED_FLAG = 7, RM64_CLASSIC_IMD_INVALID_LANE = 8,
    RM64_CLASSIC_IMD_INVALID_HOLD = 9, RM64_CLASSIC_IMD_INVALID_SLIDE = 10,
    RM64_CLASSIC_IMD_INVALID_LINK = 11,
};
enum { RM64_CLASSIC_TAP = 0, RM64_CLASSIC_SLIDE = 1, RM64_CLASSIC_HOLD = 2 };
enum { RM64_CLASSIC_SINGLE = 0, RM64_CLASSIC_HEAD = 1, RM64_CLASSIC_MIDDLE = 2, RM64_CLASSIC_TAIL = 3 };
enum { RM64_CLASSIC_HELD = 0, RM64_CLASSIC_FINISHED = 1, RM64_CLASSIC_WAITING = 2, RM64_CLASSIC_SLID = 3 };
enum {
    RM64_CLASSIC_EVENT_TAP = 0, RM64_CLASSIC_EVENT_HOLD = 1, RM64_CLASSIC_EVENT_SLIDE = 2,
    RM64_CLASSIC_EVENT_TIMEOUT = 3, RM64_CLASSIC_EVENT_RELEASE = 4, RM64_CLASSIC_EVENT_HOLD_SHIFT = 5,
    RM64_CLASSIC_EVENT_CHAIN_BREAK = 6, RM64_CLASSIC_EVENT_REPAIR = 7,
};
enum {
    RM64_CLASSIC_EVENT_HAS_CONTACT = 1, RM64_CLASSIC_EVENT_ROLE = 2,
    RM64_CLASSIC_EVENT_REPAIR_STARTED = 4, RM64_CLASSIC_EVENT_SUPER_TIME = 8,
    RM64_CLASSIC_EVENT_HAS_SOURCE = 16,
};

typedef struct rm64_classic_context {
    uint64_t round_id;
    uint64_t timeline_generation;
} rm64_classic_context;

typedef struct rm64_classic_round_config {
    uint64_t round_id;
    int64_t hold_offset_us;
    uint32_t keys;
    uint32_t difficulty;
    uint32_t role_id; /* 0 or a fixed personal roster ID (1001–1017) */
    uint32_t super_time_mode;
    uint32_t mirror; /* 0 or 1 */
    uint32_t practice; /* 0 for a record-eligible 1x round, 1 for a local practice round */
} rm64_classic_round_config;

typedef struct rm64_classic_prepare_error {
    uint64_t byte_offset;
    uint32_t imd_error; /* RM64_CLASSIC_IMD_* or zero when not a reader error. */
    uint32_t status;
} rm64_classic_prepare_error;

typedef struct rm64_classic_input {
    int64_t host_us;
    uint32_t contact_id;
    int32_t lane; /* -1 outside the board */
    uint32_t action;
} rm64_classic_input;

typedef struct rm64_classic_stats {
    int64_t score;
    int64_t life;
    int64_t maximum_score;
    uint32_t grades[6]; /* counts by final grade, P0 through P3, Great, Miss */
    uint32_t combo;
    uint32_t max_combo;
    uint32_t quota;
    uint32_t max_life;
} rm64_classic_stats;

typedef struct rm64_classic_snapshot {
    rm64_classic_context context;
    int64_t chart_us;
    int64_t duration_us;
    int64_t final_note_end_us;
    uint64_t latest_event;
    int64_t super_time_remaining_us;
    rm64_classic_stats stats;
    uint32_t phase;
    uint32_t ending;
    uint32_t note_count;
    uint32_t failure_reason;
    uint32_t role_id;
    uint32_t role_level;
    uint32_t miss_to_great;
    uint32_t grade_protection;
    uint32_t hold_repairs;
    uint32_t super_time_mode;
    uint32_t super_time_charge;
    uint32_t super_time_target;
    uint32_t super_time_ready;
    uint32_t super_time_starts;
    uint32_t super_time_protections;
    uint32_t keys;
    uint32_t difficulty;
    int64_t host_us;
    int64_t segment_start_us;
    uint64_t event_floor; /* entries at or before this sequence were reconstructed */
    uint32_t rate; /* numerator over 2, direction determined by phase */
    uint32_t practice;
} rm64_classic_snapshot;

typedef struct rm64_classic_event {
    rm64_classic_context context;
    uint64_t sequence;
    int64_t chart_us;
    int64_t source_stamp_us;
    uint32_t note_id;
    uint32_t carrier_flag;
    uint32_t source_ordinal; /* UINT32_MAX when absent */
    uint32_t phase;
    int32_t raw_grade;
    int32_t secondary_grade;
    int32_t final_grade;
    int32_t raw_distance_ms;
    int32_t lane;
    uint32_t contact_id;
    uint32_t segment;
    uint32_t flags;
} rm64_classic_event;

typedef struct rm64_classic_event_page {
    uint64_t next_cursor;
    uint64_t latest_event;
    uint32_t written;
} rm64_classic_event_page;

typedef struct rm64_classic_note {
    int64_t chart_us;
    int64_t hold_duration_us;
    uint32_t note_id;
    uint32_t original_flag;
    uint32_t kind;
    uint32_t chain;
    int32_t lane;
    int32_t slide_target;
    uint32_t state;
    uint32_t previous; /* UINT32_MAX when absent */
    uint32_t next;
} rm64_classic_note;

typedef struct rm64_classic_hold_effect {
    int64_t started_us; /* the chart timestamp when this Hold became working */
    uint32_t note_id;
    uint32_t lane;
} rm64_classic_hold_effect;

typedef struct rm64_classic_hold_effects {
    rm64_classic_hold_effect effects[6]; /* at most one per lane, in lane order */
    uint32_t count;
} rm64_classic_hold_effects;

typedef struct rm64_classic_result_stats {
    rm64_classic_stats stats;
    float accuracy; /* original grades P0..P3 and Great divided by judgement quota */
    float quality_ratio;
    uint32_t quality;
    uint32_t rating; /* D=1 through SSS=7 */
} rm64_classic_result_stats;

typedef struct rm64_classic_result {
    rm64_classic_context context;
    int64_t chart_us;
    int64_t score_adjustment;
    rm64_classic_result_stats base;
    rm64_classic_result_stats final;
    uint32_t outcome;
    uint32_t failure_reason;
    uint32_t eligible_for_local_record;
    uint32_t adjustment_rule; /* zero when no terminal skill changed the result */
    uint32_t keys;
    uint32_t difficulty;
    uint32_t role_id;
    uint32_t role_level;
} rm64_classic_result;

/* ABI 3, serialized commands, monotonic host microseconds. */
uint32_t rm64_classic_abi_version(void);
rm64_classic_status rm64_classic_prepare(const rm64_classic_round_config* config,
    const uint8_t* imd, uint64_t imd_size, rm64_classic_session** output, rm64_classic_prepare_error* error);
/* item_id 0 for none, 2 for one already-authorized life refill. Inventory is owned by the host. */
rm64_classic_status rm64_classic_prepare_with_item(const rm64_classic_round_config* config,
    const uint8_t* imd, uint64_t imd_size, uint32_t item_id, rm64_classic_session** output,
    rm64_classic_prepare_error* error);
/* Additive ABI 3. Replace the entire selection while PREPARED. The array is copied
 * during the call. Each of 1, 2, 6, 10 may appear once, in any order; count 0
 * clears the selection. A failed call leaves the prior selection in place.
 */
rm64_classic_status rm64_classic_configure_items(rm64_classic_session* session, rm64_classic_context context,
    const uint32_t* item_ids, uint32_t item_count);
/* NOT_READY until the configured life refill is consumed. Time is on the chart clock. */
rm64_classic_status rm64_classic_get_life_refill(const rm64_classic_session* session, int64_t* chart_us);
void rm64_classic_close(rm64_classic_session* session);

rm64_classic_status rm64_classic_start(rm64_classic_session* session, rm64_classic_context context, int64_t host_us);
/* Starts a non-practice round at -delay_us, with unchanged chart and media zero.
   delay_us is between 0 and 30000000 inclusive. */
rm64_classic_status rm64_classic_start_with_preroll(rm64_classic_session* session, rm64_classic_context context,
    int64_t host_us, int64_t delay_us);
rm64_classic_status rm64_classic_submit_inputs(rm64_classic_session* session, rm64_classic_context context,
    const rm64_classic_input* inputs, uint32_t count);
rm64_classic_status rm64_classic_advance(rm64_classic_session* session, rm64_classic_context context, int64_t host_us);
rm64_classic_status rm64_classic_pause(rm64_classic_session* session, rm64_classic_context context, int64_t host_us);
rm64_classic_status rm64_classic_resume(rm64_classic_session* session, rm64_classic_context context, int64_t host_us);
/* Additive ABI-3 API. Prepared (cold-read initialization) or paused only.
 * offset_ms is an absolute integer setting, -200..200. Positive delays notes.
 * Buttons step by 10 and clamp; imported non-grid values retain their exact value.
 * No seek/rebuild, no event replay, no generation change. Nonzero practice is unsupported.
 * All existing chart_us/source_stamp_us/started_us fields remain media timestamps.
 */
/* Ordinary play: preserve active chains at pause and rebind with current DOWN contacts. */
rm64_classic_status rm64_classic_pause_with_holds(rm64_classic_session* session, rm64_classic_context context,
    int64_t host_us);
rm64_classic_status rm64_classic_resume_with_holds(rm64_classic_session* session, rm64_classic_context context,
    int64_t host_us, const rm64_classic_input* contacts, uint32_t count);
rm64_classic_status rm64_classic_set_judge_offset(rm64_classic_session* session,
    rm64_classic_context context, int64_t host_us, int32_t offset_ms);
/* judge_us = media chart_us - offset_ms*1000; can be negative before the first note.
 * Use for note projection, never for audio/video transport or host input timestamps.
 */
rm64_classic_status rm64_classic_get_judge_clock(const rm64_classic_session* session,
    int64_t* judge_us, int32_t* offset_ms);
/* Seek and end_reverse rebuild the branch, increment generation, and leave the round paused. */
rm64_classic_status rm64_classic_set_rate(rm64_classic_session* session, rm64_classic_context context,
    int64_t host_us, uint32_t rate);
rm64_classic_status rm64_classic_seek(rm64_classic_session* session, rm64_classic_context context,
    int64_t host_us, int64_t target_chart_us);
rm64_classic_status rm64_classic_begin_reverse(rm64_classic_session* session, rm64_classic_context context,
    int64_t host_us, uint32_t rate);
rm64_classic_status rm64_classic_end_reverse(rm64_classic_session* session, rm64_classic_context context, int64_t host_us);
rm64_classic_status rm64_classic_request_super_time(rm64_classic_session* session, rm64_classic_context context);
rm64_classic_status rm64_classic_acknowledge_full_combo(rm64_classic_session* session, rm64_classic_context context);
rm64_classic_status rm64_classic_quit(rm64_classic_session* session, rm64_classic_context context);
rm64_classic_status rm64_classic_fail(rm64_classic_session* session, rm64_classic_context context, uint32_t reason);

rm64_classic_status rm64_classic_get_snapshot(const rm64_classic_session* session, rm64_classic_snapshot* output);

typedef struct rm64_classic_role_quotas {
    uint32_t miss_cancels;
    uint32_t great_cancels;
    uint32_t hold_repairs;
    uint32_t miss_preventions;
    uint32_t grade_protections;
} rm64_classic_role_quotas;

/* Per-event original property IDs, indexed by bit. Existing judgement flags stay unchanged. */
rm64_classic_status rm64_classic_get_event_skill_mask(const rm64_classic_session* session,
    rm64_classic_context context, uint64_t sequence, uint32_t* consumed);
rm64_classic_status rm64_classic_get_role_quotas(const rm64_classic_session* session,
    rm64_classic_role_quotas* output);
rm64_classic_status rm64_classic_read_events(const rm64_classic_session* session, rm64_classic_context context,
    uint64_t after_sequence,
    rm64_classic_event* output, uint32_t capacity, rm64_classic_event_page* page);
rm64_classic_status rm64_classic_read_notes(const rm64_classic_session* session, uint32_t first_note,
    rm64_classic_note* output, uint32_t capacity, uint32_t* written);
/* Read an overlapping render window in time order, including Holds that start before it.
 * Set *time_cursor to zero before the first page. A short page ends the query. */
rm64_classic_status rm64_classic_read_visible_notes(const rm64_classic_session* session,
    int64_t from_us, int64_t to_us, uint32_t* time_cursor, rm64_classic_note* output,
    uint32_t capacity, uint32_t* written);
/* Presentation flag for a terminal Hold (including standalone) whose last subdivision was committed. */
rm64_classic_status rm64_classic_get_natural_hold_tail_complete(const rm64_classic_session* session,
    uint32_t note_id, uint32_t* complete);
/* Contact-matched Tap with a final non-Miss grade. A late-pass timeout stays drawable. */
rm64_classic_status rm64_classic_get_tap_hit_hidden(const rm64_classic_session* session,
    uint32_t note_id, uint32_t* hidden);
/* Accepted turns hide their chain prefix, including the turn itself. Notes can still supply connector poses. */
rm64_classic_status rm64_classic_get_fold_prefix_hidden(const rm64_classic_session* session,
    uint32_t note_id, uint32_t* hidden);
/* Original gray art for a missed or broken Hold or Slide. Independent of the scored grade. */
rm64_classic_status rm64_classic_get_note_gray(const rm64_classic_session* session,
    uint32_t note_id, uint32_t* gray);
/* Static green keys for accepted nonterminal folds, separate from contacts and Hold effects. */
rm64_classic_status rm64_classic_get_fold_key_lane_mask(const rm64_classic_session* session,
    uint32_t* mask);
/* One bit per zero-based lane. Linked contacts use their last accepted chain member. */
rm64_classic_status rm64_classic_get_highlight_lane_mask(const rm64_classic_session* session,
    uint32_t* mask);
rm64_classic_status rm64_classic_get_hold_effects(const rm64_classic_session* session,
    rm64_classic_hold_effects* output);
rm64_classic_status rm64_classic_get_result(const rm64_classic_session* session, rm64_classic_result* output);
/* Frozen with the result, in Classic Perfect/Miss group counts. */
rm64_classic_status rm64_classic_get_result_role_contributions(const rm64_classic_session* session,
    uint32_t* perfect_added, uint32_t* miss_reduced);

#ifdef __cplusplus
}
#endif

#endif
