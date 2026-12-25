#include "rm64/papa_timeline.h"
#include "rm64/papa_note_match.h"

#include <cmath>

namespace rm64::papa {
namespace {

float multiply(float a, float b) {
    const volatile float product = a * b;
    return product;
}

float interpolate(float a, float b, float elapsed, float span) {
    return a + multiply(elapsed, b - a) / span;
}

MdeCameraPose gameplay_camera(const MdeChart& chart, float time, std::size_t& index) {
    const auto& keys = chart.camera;
    // 0x3A8F9C writes each default before checking for camera keys.
    if (keys.empty()) return {{1920.0, 1280.0}, papa_default_camera_size};
    if (time < static_cast<float>(keys.front().tick_ms)) {
        // 0x3A9044 blends from the authored canvas center before the first key.
        const auto& first = keys.front();
        const auto first_time = static_cast<float>(first.tick_ms);
        const auto x = multiply(static_cast<float>(chart.canvas_size.x), 0.5f);
        const auto y = multiply(static_cast<float>(chart.canvas_size.y), 0.5f);
        return {{interpolate(x, static_cast<float>(first.position.x), time, first_time),
                 interpolate(y, static_cast<float>(first.position.y), time, first_time)},
                interpolate(papa_default_camera_size, static_cast<float>(first.size), time, first_time)};
    }
    // 0x3A93AC advances from the saved index through adjacent source rows.
    while (index + 1 < keys.size() && time >= static_cast<float>(keys[index + 1].tick_ms)) ++index;
    const auto& current = keys[index];
    const auto x = static_cast<float>(current.position.x);
    const auto y = static_cast<float>(current.position.y);
    const auto size = static_cast<float>(current.size);
    if (index + 1 == keys.size()) return {{x, y}, size};
    const auto& next = keys[index + 1];

    // 0x3A9454 truncates the elapsed part, with the key span still binary32.
    const auto current_time = static_cast<float>(current.tick_ms);
    const auto elapsed = std::trunc(time - current_time);
    const auto span = static_cast<float>(next.tick_ms) - current_time;
    return {{interpolate(x, static_cast<float>(next.position.x), elapsed, span),
             interpolate(y, static_cast<float>(next.position.y), elapsed, span)},
            interpolate(size, static_cast<float>(next.size), elapsed, span)};
}

} // namespace

std::optional<PapaBackgroundTransform> project_papa_background(const MdeChart& chart, const MdeCameraPose& camera,
                                                              std::uint32_t frame_width, std::uint32_t frame_height) {
    if (chart.camera.empty()) return std::nullopt;
    // 0x3A8E84 supplies world x=0; the canvas width affects scale only.
    const auto anchor = project_note_for_touch({0.0, chart.canvas_size.y}, camera);
    const auto size = static_cast<float>(camera.size);
    const auto scale = [size](double canvas, std::uint32_t frame) {
        return (multiply(static_cast<float>(canvas), 320.0f) / size) / static_cast<float>(frame);
    };
    return PapaBackgroundTransform{logical_pixel_coordinate(anchor.x), logical_pixel_coordinate(anchor.y),
                                   scale(chart.canvas_size.x, frame_width), scale(chart.canvas_size.y, frame_height)};
}

PapaTimelinePose PapaTimelineCursor::advance(const MdeChart& chart, std::int32_t tick_ms) {
    const auto time = static_cast<float>(tick_ms);
    auto bpm = static_cast<float>(chart.bpm);
    auto origin = multiply(static_cast<float>(chart.start_delay_seconds), 1000.0f);
    if (!chart.tempo.empty()) {
        while (tempo_index_ + 1 < chart.tempo.size() && chart.tempo[tempo_index_ + 1].tick_ms <= tick_ms) ++tempo_index_;
        const auto& current = chart.tempo[tempo_index_];
        bpm = static_cast<float>(current.bpm);
        origin = static_cast<float>(current.tick_ms);
    }
    // 0x3A8794–0x3A8854 uses a pulse window of one eighth of a beat at either end.
    const auto seconds_per_beat = 60.0f / bpm;
    const auto seconds = (time - origin) / 1000.0f;
    const auto ordinal = std::trunc(seconds / seconds_per_beat);
    const auto remainder = seconds - multiply(ordinal, seconds_per_beat);
    const auto window = multiply(seconds_per_beat, 0.125f);
    const auto opposite = seconds_per_beat - remainder;
    const auto phase = remainder < window ? remainder : opposite;
    const auto scale = phase < window ? 1.2000000476837158f +
        multiply(phase, -0.20000004768371582f) / window : 1.0f;
    return {gameplay_camera(chart, time, camera_index_), bpm, origin, scale};
}

} // namespace rm64::papa
