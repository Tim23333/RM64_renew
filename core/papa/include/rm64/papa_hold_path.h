#ifndef RM64_PAPA_HOLD_PATH_H
#define RM64_PAPA_HOLD_PATH_H

#include "rm64/papa_mde.h"

#include <cstdint>

namespace rm64::papa {

struct PapaPathCursor {
    MdePoint position;
    std::size_t sample_index;
};

struct PapaPathClip {
    PapaPathCursor head;
    PapaPathCursor outer;
    float head_fraction, outer_fraction;
};

struct PapaVertexRange {
    std::int64_t first, count;
};

struct PapaPathDrawRanges {
    PapaVertexRange body, secondary;
};

struct PapaRibbonVertex {
    float x, y, u, v;
};

// Sampled path for a Hold or LongSlide.
class PapaHoldPath {
public:
    explicit PapaHoldPath(const MdeNote& note);

    const std::vector<MdePoint>& points() const { return points_; }
    float length() const { return lengths_.back(); }
    const std::vector<PapaRibbonVertex>& ribbon() const { return ribbon_; }
    const std::vector<PapaRibbonVertex>& hold_markers() const { return hold_markers_; }
    const std::vector<PapaRibbonVertex>& slide_overlay() const { return slide_overlay_; }
    MdePoint hold_marker_origin() const { return hold_marker_origin_; }

    void advance_slide_overlay(std::int32_t delta_ms);

    // Uses the note update clock. The stage's post-input pass adds 50 ms.
    MdePoint head_at(const MdeNote& note, std::int64_t note_clock_ms) const;
    PapaPathClip clip_at(const MdeNote& note, std::int64_t note_clock_ms) const;
    PapaPathDrawRanges draw_ranges(const MdeNote& note, const PapaPathClip& clip) const;

private:
    PapaPathCursor cursor_at(float progress, MdePoint origin) const;

    std::vector<MdePoint> points_;
    std::vector<float> lengths_;
    std::vector<PapaRibbonVertex> ribbon_;
    std::vector<PapaRibbonVertex> hold_markers_;
    std::vector<PapaRibbonVertex> slide_overlay_;
    MdePoint hold_marker_origin_;
};

} // namespace rm64::papa

#endif
