#ifndef RM64_PAPA_TIMELINE_H
#define RM64_PAPA_TIMELINE_H

#include "rm64/papa_mde.h"

#include <cstddef>

namespace rm64::papa {

inline constexpr float papa_default_camera_size = 320.0f;

struct PapaTimelinePose {
    MdeCameraPose camera;
    float bpm;
    float beat_origin_ms;
    float beat_scale;
};

struct PapaBackgroundTransform {
    std::int32_t x, y;
    float scale_x, scale_y;
};

// Applies the authored camera's placement to an already loaded background frame.
std::optional<PapaBackgroundTransform> project_papa_background(const MdeChart& chart, const MdeCameraPose& camera,
                                                              std::uint32_t frame_width, std::uint32_t frame_height);

// One cursor pair per round, initialized against the same chart at tick zero.
class PapaTimelineCursor {
public:
    PapaTimelinePose advance(const MdeChart& chart, std::int32_t tick_ms);

private:
    std::size_t camera_index_ = 0;
    std::size_t tempo_index_ = 0;
};

} // namespace rm64::papa

#endif
