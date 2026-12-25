#ifndef RM64_PAPA_MDE_H
#define RM64_PAPA_MDE_H

#include <array>
#include <cstdint>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace rm64::papa {

struct MdePoint {
    double x;
    double y;
};

enum class MdeNoteKind { Tap, Hold, Slide, LongSlide };
inline constexpr std::array<std::string_view, 8> mde_slide_directions{
    "Up", "Down", "Left", "Right", "UpLeft", "UpRight", "DownLeft", "DownRight",
};

struct MdeTail {
    std::optional<std::int32_t> end_grid; // Editor metadata.
    std::int32_t end_tick_ms;
    std::int32_t judgement_count;
    double length;
    bool circle;
    bool clockwise;
    std::optional<bool> head_follow;
    std::vector<MdePoint> points;
};

struct MdeNote {
    MdeNoteKind kind;
    std::int32_t id;
    std::optional<std::int32_t> grid; // Editor metadata.
    std::int32_t tick_ms;
    std::int32_t show_tick_ms;
    std::optional<std::int32_t> show_grid_length;
    MdePoint position;
    MdePoint start_position;
    std::optional<double> start_distance;
    std::optional<std::string> start_direction;
    bool draw_arrow;
    double arrow_rotation;
    bool draw_link;
    MdePoint link_position;
    std::int32_t link_note_id;
    bool in_curve;
    std::int32_t same_position_previous_id; // mSamePosPreNoteIdx indexes chart order.
    std::optional<std::string> slide_direction;
    std::optional<MdeTail> tail;
};

struct MdeTempo {
    std::optional<std::int32_t> grid;
    std::int32_t tick_ms;
    double bpm;
};

struct MdeCamera {
    std::optional<std::int32_t> id;
    std::optional<std::int32_t> grid;
    double tick_ms;
    MdePoint position;
    double size;
};

struct MdeCameraPose {
    MdePoint position;
    double size;
};

struct MdeChart {
    std::string song_name;
    std::optional<std::string> background_path;
    double length_seconds;
    double start_delay_seconds;
    double bpm;
    std::int32_t judgement_count;
    MdePoint canvas_size;
    std::vector<MdeTempo> tempo;
    std::vector<MdeNote> notes;
    std::vector<MdeCamera> camera;
};

// Reads the original top-level MDE note, tempo and camera lists into owned records.
// Throws std::runtime_error for invalid input or malformed recognized records.
MdeChart read_mde(std::string_view bytes);

// Samples the authored key interval in chart time. Empty tracks and times
// outside that interval have no authored pose. Keys are ordered by tick_ms.
std::optional<MdeCameraPose> sample_mde_camera(const MdeChart& chart, double chart_tick_ms);

// Projects a world point for a caller-selected camera pose into a full viewport.
// The mode's 960 by 640 camera transform is scaled to the viewport size.
MdePoint project_mde_point(MdePoint point, const MdeCameraPose& camera,
                           std::uint32_t viewport_width, std::uint32_t viewport_height);

} // namespace rm64::papa

#endif
