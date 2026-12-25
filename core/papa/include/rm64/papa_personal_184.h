#ifndef RM64_PAPA_PERSONAL_184_H
#define RM64_PAPA_PERSONAL_184_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

enum {
    RM64_PAPA_184_INVALID = -1,
    RM64_PAPA_184_HELD = 0,
    RM64_PAPA_184_SUMMARY_SIZE = 40,
    RM64_PAPA_184_DREAM_ROLE = 1017,
    RM64_PAPA_184_OFFSET_LIMIT_MS = 3600000
};

/* Called by the round update after the independent intro animation update. */
typedef int32_t (*rm64_papa_184_start_update)(void* context, int32_t delta_ms);
int32_t rm64_papa_184_opening_step(uint8_t items_visible, uint8_t role_mask_visible,
                                   int32_t delta_ms, rm64_papa_184_start_update start_update,
                                   void* context);

/* Apply once to the clock returned by PaPa Stage Enter, in milliseconds. */
int32_t rm64_papa_184_enter_clock(int32_t entered_clock_ms, int32_t saved_offset_ms);

typedef struct {
    int32_t protection_remaining;
    int32_t long_fill_remaining;
    int32_t previous_long_fill;
} rm64_papa_184_role_state;

typedef struct {
    int32_t raw_grade;
    int32_t candidate_grade;
    uint32_t argument;
} rm64_papa_184_judgement_input;

typedef int32_t (*rm64_papa_184_base_adjust)(void* context, rm64_papa_184_role_state* state,
                                             rm64_papa_184_judgement_input input);

typedef struct {
    int32_t grade;
    uint32_t event_count;
    uint32_t events[2];
} rm64_papa_184_judgement_output;

/* Applies the personal role wrapper around the caller's existing base adjustment. */
int32_t rm64_papa_184_role_adjust(uint32_t role_id, rm64_papa_184_role_state* state,
                                  rm64_papa_184_judgement_input input,
                                  rm64_papa_184_base_adjust base_adjust, void* context,
                                  rm64_papa_184_judgement_output* out);

typedef struct {
    uint8_t stars;
    int32_t finalized_score;
    uint32_t max_combo;
    uint32_t amazing, perfect, great, miss;
} rm64_papa_184_finalized;

/* Returns 1 if a response was written, 0 if no finalized result was supplied. */
int32_t rm64_papa_184_summary(const rm64_papa_184_finalized* finalized,
                              uint8_t* response, size_t capacity);

enum rm64_papa_184_outcome {
    RM64_PAPA_184_COMPLETED = 0,
    RM64_PAPA_184_FAILED = 1,
    RM64_PAPA_184_QUIT = 2,
};

/* Select the score used by local records after the caller determines the outcome.
   Returns 1 on success or RM64_PAPA_184_INVALID without writing out_score. */
int32_t rm64_papa_184_record_score(enum rm64_papa_184_outcome outcome,
                                   int32_t live_score, int32_t finalized_score,
                                   int32_t* out_score);

#ifdef __cplusplus
}
#endif
#endif
