#ifndef RM64_PAPA_NOTE_POSE_H
#define RM64_PAPA_NOTE_POSE_H

#include "rm64/papa_mde.h"

#include <array>

namespace rm64::papa {

struct PapaNotePose {
    MdePoint center;
    float draw;
    float approach_scale;
    float cue_factor;
};

struct PapaNoteLinkMesh {
    MdePoint origin;
    // Two triangles in native draw order. Offsets are relative to origin,
    // with positive Y pointing down. Scale and project with the stage camera.
    std::array<MdePoint, 6> offsets;
};

struct PapaNoteLinkProjection {
    std::int32_t x, y;
    float scale;
    std::uint8_t alpha;
};

struct PapaSpritePlacement {
    std::int32_t x, y;
    float scale;
};

struct PapaLongNoteLayout {
    PapaSpritePlacement head, body, outer_marker;
    std::uint8_t head_alpha;
};

struct PapaShortNoteLayout {
    PapaSpritePlacement head, approach, chart_arrow;
    std::uint32_t head_frame, approach_frame;
    std::uint8_t alpha;
    bool arrow_visible;
    float rotation_degrees, arrow_rotation_degrees;
};

// Samples the native note actor's position and presentation factors in note time.
PapaNotePose sample_papa_note_pose(const MdeNote& note, std::int64_t now, bool open,
                                  bool cue_replaced = false);
bool papa_note_replaces_previous_cue(const MdeNote& note, std::int64_t now);
PapaNoteLinkMesh make_papa_note_link_mesh(const MdeNote& note);
PapaNoteLinkProjection project_papa_note_link(const PapaNoteLinkMesh& mesh,
                                             const MdeCameraPose& camera, float draw_factor);
PapaLongNoteLayout project_papa_long_note(MdePoint origin, MdePoint path_head, MdePoint path_outer,
                                         const MdeCameraPose& camera, float beat_scale, float draw_factor);
PapaShortNoteLayout project_papa_short_note(const MdeNote& note, const PapaNotePose& pose,
                                           const MdeCameraPose& camera, float beat_scale);

} // namespace rm64::papa

#endif
