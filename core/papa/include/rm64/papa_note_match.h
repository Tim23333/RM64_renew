#ifndef RM64_PAPA_NOTE_MATCH_H
#define RM64_PAPA_NOTE_MATCH_H

#include "rm64/papa_mde.h"
#include "rm64/papa_timing_judgement.h"

namespace rm64::papa {

struct PapaTouchPoint {
    std::int16_t x;
    std::int16_t y;
};

// ARM32 camera projection, before the integer touch conversion.
MdePoint project_note_for_touch(MdePoint head, const MdeCameraPose& camera);
std::int32_t logical_pixel_coordinate(double value);

struct NoteHeadMatch {
    std::int32_t matched_clock_ms;
    rm64_papa_184_judgement_input grades;
};

struct HoldSegmentAdvance {
    std::int32_t segment;
    std::int32_t new_judgements;
    rm64_papa_184_judgement_input grades;
};

// Strict 150-unit Tap/Hold/LongSlide hit circle in logical touch coordinates.
bool note_touch_inside(MdePoint head, const MdeCameraPose& camera, PapaTouchPoint touch);

// The original Slide virtual direction check compares the position at bind
// with the latest MOVE position, both in logical touch coordinates.
bool slide_direction_matches(std::string_view direction, PapaTouchPoint bound, PapaTouchPoint current);

// The caller supplies the note's current actor position and owns contact order,
// active-note order and expiry.
std::optional<NoteHeadMatch> try_note_head(const MdeNote& note, MdePoint head,
                                          const MdeCameraPose& camera,
                                          PapaTouchPoint touch,
                                          std::int32_t down_clock_ms,
                                          std::int32_t stage_clock_ms,
                                          PapaTimingProperty property);

// Positive continuation for an active Hold evaluated with its first bound
// contact. The segment cursor starts at zero. Advance it after committing all outputs.
std::optional<HoldSegmentAdvance> hold_advance(const MdeNote& note, MdePoint head,
                                              const MdeCameraPose& camera,
                                              PapaTouchPoint touch,
                                              std::int32_t matched_clock_ms,
                                              std::int32_t stage_clock_ms,
                                              std::int32_t previous_segment,
                                              PapaTimingProperty property);

} // namespace rm64::papa

#endif
