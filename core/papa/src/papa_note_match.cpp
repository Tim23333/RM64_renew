#include "rm64/papa_note_match.h"

#include "rm64/papa_hold_release.h"
#include "rm64/papa_timing_judgement.h"

#include <algorithm>
#include <cmath>
#include <limits>

namespace rm64::papa {

MdePoint project_note_for_touch(MdePoint head, const MdeCameraPose& camera) {
    const float size = static_cast<float>(camera.size);
    const float world_x = static_cast<float>(head.x) - static_cast<float>(camera.position.x);
    const float world_y = static_cast<float>(head.y) - static_cast<float>(camera.position.y);
    const float screen_x = world_x * 320.0f / size + 480.0f;
    const float screen_y = 640.0f - (world_y * 320.0f / size + 320.0f);
    return {screen_x, screen_y};
}

std::int32_t logical_pixel_coordinate(double value) {
    if (std::isnan(value)) return 0;
    return static_cast<std::int32_t>(std::clamp(value,
        static_cast<double>(std::numeric_limits<std::int32_t>::min()),
        static_cast<double>(std::numeric_limits<std::int32_t>::max())));
}

bool note_touch_inside(MdePoint head, const MdeCameraPose& camera, PapaTouchPoint touch) {
    if (!(static_cast<float>(camera.size) > 0)) return false;
    const auto screen = project_note_for_touch(head, camera);
    const float dx = touch.x - static_cast<float>(screen.x);
    const float dy = touch.y - static_cast<float>(screen.y);
    // The two multiplies are separate calls in the original. Keep both
    // binary32 roundings on hosts where an optimizer could fuse a multiply-add.
    const volatile float squared_x = dx * dx;
    const volatile float squared_y = dy * dy;
    return std::sqrt(squared_x + squared_y) < 150.0f;
}

bool slide_direction_matches(std::string_view direction, PapaTouchPoint bound, PapaTouchPoint current) {
    const auto dx = static_cast<float>(current.x - bound.x);
    const auto dy = static_cast<float>(current.y - bound.y);
    const volatile float squared_x = dx * dx;
    const volatile float squared_y = dy * dy;
    if (std::sqrt(squared_x + squared_y) < 30.0f) return true;

    // Match ARM32 0x3BD358 in comparison order. The cardinal cones
    // and adjacent diagonal ranges have different open boundaries.
    const volatile float scaled = std::atan2(dy, dx) * 180.0f;
    const float angle = scaled / 3.1415927410125732f;
    if (angle > -30.0f && angle < 30.0f) return direction == "Right";
    if (angle > -120.0f && angle < -60.0f) return direction == "Up";
    if (angle > 150.0f || angle < -150.0f) return direction == "Left";
    if (angle > 60.0f && angle < 120.0f) return direction == "Down";
    if (angle > 0.0f && angle < 90.0f) return direction == "DownRight";
    if (angle > -90.0f && angle < 0.0f) return direction == "UpRight";
    if (angle > 90.0f && angle < 180.0f) return direction == "DownLeft";
    if (angle > -180.0f && angle < -90.0f) return direction == "UpLeft";
    return false;
}

std::optional<NoteHeadMatch> try_note_head(const MdeNote& note, MdePoint head,
                                          const MdeCameraPose& camera,
                                          PapaTouchPoint touch,
                                          std::int32_t down_clock_ms,
                                          std::int32_t stage_clock_ms,
                                          PapaTimingProperty property) {
    const auto touch_age_ms = static_cast<std::int64_t>(stage_clock_ms) - down_clock_ms;
    if (note.kind == MdeNoteKind::Slide ||
        stage_clock_ms < note.show_tick_ms || touch_age_ms > 49 ||
        !note_touch_inside(head, camera, touch)) {
        return std::nullopt;
    }
    const auto grades = grade_note_timing(note.tick_ms, stage_clock_ms, property);
    if (grades.raw_grade == -1) return std::nullopt;
    return NoteHeadMatch{stage_clock_ms, grades};
}

std::optional<HoldSegmentAdvance> hold_advance(const MdeNote& note, MdePoint head,
                                              const MdeCameraPose& camera,
                                              PapaTouchPoint touch,
                                              std::int32_t matched_clock_ms,
                                              std::int32_t stage_clock_ms,
                                              std::int32_t previous_segment,
                                              PapaTimingProperty property) {
    if (!note_touch_inside(head, camera, touch)) {
        return std::nullopt;
    }
    const auto position = sample_hold_segment(note, stage_clock_ms);
    if (!position || position->segment <= 0 || position->segment <= previous_segment ||
        position->segment >= note.tail->judgement_count) {
        return std::nullopt;
    }
    return HoldSegmentAdvance{
        position->segment,
        position->segment - previous_segment,
        grade_note_timing(note.tick_ms, matched_clock_ms, property),
    };
}

} // namespace rm64::papa
