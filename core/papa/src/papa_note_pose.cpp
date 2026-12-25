#include "rm64/papa_note_pose.h"
#include "rm64/papa_note_match.h"

#include <algorithm>
#include <cmath>

namespace rm64::papa {
namespace {

constexpr float cue_start_ms = 300.0f;
constexpr float cue_ramp_ms = 34.0f;

// The original soft-float calls round each operation before the next call.
float multiply(float a, float b) {
    const volatile float value = a * b;
    return value;
}

float curve_bend(float progress) {
    constexpr float pi = 3.1415927410125732f;
    if (progress < 0.75f) {
        const float radians = multiply(0.75f - progress, pi) / 0.75f;
        return multiply(static_cast<float>(std::sin(static_cast<double>(radians))), 0.1f);
    }
    const float radians = multiply(multiply(progress - 0.75f, pi), 4.0f);
    return multiply(-static_cast<float>(std::sin(static_cast<double>(radians))), 0.02f);
}

PapaSpritePlacement place_sprite(MdePoint world, const MdeCameraPose& camera, float scale) {
    const auto screen = project_note_for_touch(world, camera);
    return {logical_pixel_coordinate(screen.x), logical_pixel_coordinate(screen.y), scale};
}

} // namespace

bool papa_note_replaces_previous_cue(const MdeNote& note, std::int64_t now) {
    return note.show_tick_ms <= note.tick_ms && note.same_position_previous_id >= 0 &&
           static_cast<float>(now) > static_cast<float>(note.show_tick_ms) + cue_start_ms;
}

PapaNoteLinkMesh make_papa_note_link_mesh(const MdeNote& note) {
    constexpr float half_width = 5.0f;
    const float origin_x = static_cast<float>(note.position.x);
    const float origin_y = static_cast<float>(note.position.y);
    const float x = static_cast<float>(note.link_position.x) - origin_x;
    const float y = static_cast<float>(note.link_position.y) - origin_y;
    const float perpendicular_y = 0.0f - x;
    const float length = std::sqrt(multiply(y, y) + multiply(perpendicular_y, perpendicular_y));
    float nx = 0.0f;
    float ny = 0.0f;
    if (length != 0.0f) {
        const float inverse = 1.0f / length;
        nx = multiply(multiply(y, inverse), half_width);
        ny = multiply(multiply(perpendicular_y, inverse), half_width);
    }
    const MdePoint start_left{-nx, ny};
    const MdePoint start_right{nx, -ny};
    const MdePoint end_left{x - nx, -(y - ny)};
    const MdePoint end_right{x + nx, -(y + ny)};
    return {{origin_x, origin_y}, {start_left, start_right, end_left, start_right, end_right, end_left}};
}

PapaNoteLinkProjection project_papa_note_link(const PapaNoteLinkMesh& mesh,
                                             const MdeCameraPose& camera, float draw_factor) {
    // 0x3B720C uses authored mPos, not the current moving note center.
    const auto anchor = project_note_for_touch(mesh.origin, camera);
    return {logical_pixel_coordinate(anchor.x), logical_pixel_coordinate(anchor.y),
            320.0f / static_cast<float>(camera.size), static_cast<std::uint8_t>(draw_factor * 255.0f)};
}

PapaLongNoteLayout project_papa_long_note(MdePoint origin, MdePoint path_head, MdePoint path_outer,
                                         const MdeCameraPose& camera, float beat_scale, float draw_factor) {
    // The Hold and LongSlide draw methods overwrite the common head transform.
    // The body and second layer share an anchor at mPos and use camera scale alone.
    const float scale = 320.0f / static_cast<float>(camera.size);
    return {place_sprite(path_head, camera, beat_scale * scale), place_sprite(origin, camera, scale),
            place_sprite(path_outer, camera, scale),
            static_cast<std::uint8_t>(draw_factor * 255.0f)};
}

PapaShortNoteLayout project_papa_short_note(const MdeNote& note, const PapaNotePose& pose,
                                           const MdeCameraPose& camera, float beat_scale) {
    const float scale = 320.0f / static_cast<float>(camera.size);
    const bool slide = note.kind == MdeNoteKind::Slide;
    const bool arrow_visible = !slide && note.draw_arrow;
    float rotation = 0.0f;
    if (slide) {
        // 0x3BD644 rotates both sprites around the authored head; the
        // generic chart arrow is hidden by the same method.
        constexpr std::array directions_degrees{0.0f, 180.0f, -90.0f, 90.0f, -45.0f, 45.0f, -135.0f, 135.0f};
        const std::string_view direction = note.slide_direction ? std::string_view(*note.slide_direction) : "Right";
        const auto first = mde_slide_directions.begin();
        const auto match = std::find(first, mde_slide_directions.end(), direction);
        rotation = directions_degrees[match == mde_slide_directions.end() ? 3 : match - first];
    }
    return {place_sprite(note.position, camera, beat_scale * scale),
            place_sprite(pose.center, camera, pose.approach_scale * scale),
            arrow_visible ? place_sprite(note.position, camera, scale) : PapaSpritePlacement{},
            slide ? 14u : 6u, slide ? 15u : 7u, static_cast<std::uint8_t>(pose.draw * 255.0f), arrow_visible, rotation,
            arrow_visible ? -static_cast<float>(note.arrow_rotation) : 0.0f};
}

PapaNotePose sample_papa_note_pose(const MdeNote& note, std::int64_t now, bool open, bool cue_replaced) {
    const auto show = static_cast<std::int64_t>(note.show_tick_ms);
    const auto head = static_cast<std::int64_t>(note.tick_ms);
    if (now <= show) return {note.start_position, 0.0f, 0.2f, 0.0f};

    // The two long-note updates override +0x04 after the common actor update.
    const bool draw = note.tail ? now <= note.tail->end_tick_ms || open : open;
    const auto cue_end = note.tail ? note.tail->end_tick_ms : head;
    float cue = 0.0f;
    const float time = static_cast<float>(now);
    const float start = static_cast<float>(show) + cue_start_ms;
    if (!cue_replaced && time > start) {
        cue = time <= start + cue_ramp_ms
            ? (static_cast<float>(now - show) - cue_start_ms) / cue_ramp_ms
            : static_cast<float>(now <= cue_end);
    }
    if (now >= head) return {note.position, static_cast<float>(draw), 1.0f, cue};

    const float approach_time = static_cast<float>(head - show);
    const float elapsed = static_cast<float>(now - show);
    const float p = elapsed / approach_time;
    const float dx = static_cast<float>(note.position.x) - static_cast<float>(note.start_position.x);
    const float dy = static_cast<float>(note.position.y) - static_cast<float>(note.start_position.y);
    float x = static_cast<float>(note.start_position.x) + multiply(p, dx);
    float y = static_cast<float>(note.start_position.y) + multiply(p, dy);
    if (note.in_curve) {
        const float length = std::sqrt(multiply(dx, dx) + multiply(dy, dy));
        if (length != 0.0f) {
            const float inv = 1.0f / length;
            const float bend = curve_bend(p);
            x += multiply(multiply(bend, multiply(dy, inv)), length);
            y += multiply(multiply(bend, multiply(-dx, inv)), length);
        }
    }

    const auto knee = static_cast<std::int64_t>(static_cast<float>(show) + multiply(approach_time, 0.8f));
    constexpr float up = -0.3999999761581421f;
    constexpr float down = -0.40000003576278687f;
    const float scale = now >= knee
        ? 1.0f + multiply(static_cast<float>(head - now), up) / static_cast<float>(head - knee)
        : 0.6f + multiply(static_cast<float>(knee - now), down) / static_cast<float>(knee - show);
    return {{x, y}, static_cast<float>(draw), scale, cue};
}

} // namespace rm64::papa
