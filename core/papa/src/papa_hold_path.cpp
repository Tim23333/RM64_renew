#include "rm64/papa_hold_path.h"

#include <algorithm>
#include <cmath>
#include <limits>
#include <stdexcept>

namespace rm64::papa {
namespace {

constexpr float pi = 3.1415927410125732f;
constexpr float two_pi = 6.2831854820251465f;
constexpr float circle_spacing = 20.0f;

// ARM32 calls each soft-float primitive separately.
float multiply(float a, float b) {
    const volatile float product = a * b;
    return product;
}

float distance(MdePoint a, MdePoint b) {
    const float x = static_cast<float>(b.x) - static_cast<float>(a.x);
    const float y = static_cast<float>(b.y) - static_cast<float>(a.y);
    return std::sqrt(multiply(x, x) + multiply(y, y));
}

float lerp(float a, float b, float t) {
    return a + multiply(b - a, t);
}

MdePoint lerp(MdePoint a, MdePoint b, float t) {
    return {lerp(static_cast<float>(a.x), static_cast<float>(b.x), t),
            lerp(static_cast<float>(a.y), static_cast<float>(b.y), t)};
}

struct FloatPoint {
    float x;
    float y;
};

FloatPoint as_float_point(MdePoint p) {
    return {static_cast<float>(p.x), static_cast<float>(p.y)};
}

FloatPoint operator-(FloatPoint a, FloatPoint b) {
    return {a.x - b.x, a.y - b.y};
}

FloatPoint operator+(FloatPoint a, FloatPoint b) {
    return {a.x + b.x, a.y + b.y};
}

float dot(FloatPoint a, FloatPoint b) {
    return multiply(a.x, b.x) + multiply(a.y, b.y);
}

float cross(FloatPoint a, FloatPoint b) {
    return multiply(a.x, b.y) - multiply(a.y, b.x);
}

float norm(FloatPoint a) {
    return std::sqrt(dot(a, a));
}

FloatPoint unit(FloatPoint point) {
    const auto magnitude = norm(point);
    if (magnitude == 0.0f) return {};
    const auto inverse = 1.0f / magnitude;
    return {multiply(point.x, inverse), multiply(point.y, inverse)};
}

FloatPoint ribbon_normal(const std::vector<MdePoint>& points, std::size_t i) {
    const auto at = [&](std::size_t index) { return as_float_point(points[index]); };
    FloatPoint direction;
    if (i == 0) {
        direction = at(1) - at(0);
    } else if (i + 1 == points.size()) {
        direction = at(i) - at(i - 1);
    } else {
        const auto previous = unit(at(i) - at(i - 1));
        const auto next = unit(at(i + 1) - at(i));
        direction = {previous.x + next.x, previous.y + next.y};
    }
    return unit({direction.y, 0.0f - direction.x});
}

std::vector<PapaRibbonVertex> build_ribbon(const std::vector<MdePoint>& points,
                                          const std::vector<float>& lengths, MdeNoteKind kind) {
    if (points.size() < 2) return {};
    const bool slide = kind == MdeNoteKind::LongSlide;
    const float width = slide ? 36.0f : 10.0f;
    const auto origin = as_float_point(points.front());
    const auto first = ribbon_normal(points, 0);
    PapaRibbonVertex left{multiply(first.x, width), -multiply(first.y, width), 0.0f, 0.0f};
    PapaRibbonVertex right{multiply(-first.x, width), -multiply(-first.y, width), 1.0f, 0.0f};

    std::vector<PapaRibbonVertex> vertices;
    vertices.reserve((points.size() - 1) * 6);
    for (std::size_t i = 1; i < points.size(); ++i) {
        const auto point = as_float_point(points[i]) - origin;
        const auto normal = ribbon_normal(points, i);
        const auto x = multiply(normal.x, width);
        const auto y = multiply(normal.y, width);
        const auto v = slide ? multiply(lengths[i], 1.0f / 64.0f) : 1.0f;
        const PapaRibbonVertex next_left{point.x + x, -(point.y + y), 0.0f, v};
        const PapaRibbonVertex next_right{point.x - x, -(point.y - y), 1.0f, v};
        vertices.insert(vertices.end(), {left, right, next_left, right, next_right, next_left});
        left = next_left;
        right = next_right;
        if (!slide) left.v = right.v = 0.0f;
    }
    return vertices;
}

void append_marker(std::vector<PapaRibbonVertex>& vertices, FloatPoint center, FloatPoint direction) {
    // 0x3B9DEC–0x3BA060 rotates a 28 by 28 quad and flips its Y coordinates.
    const auto normal = unit({direction.y, 0.0f - direction.x});
    const FloatPoint forward{multiply(direction.x, 14.0f), multiply(direction.y, 14.0f)};
    const FloatPoint side{multiply(normal.x, 14.0f), multiply(normal.y, 14.0f)};
    const auto back = center - forward;
    const auto front = center + forward;
    const auto a = back - side;
    const auto b = back + side;
    const auto c = front - side;
    const auto d = side + front;
    const PapaRibbonVertex left{a.x, -a.y, 0.0f, 0.0f};
    const PapaRibbonVertex right{b.x, -b.y, 1.0f, 0.0f};
    const PapaRibbonVertex next_left{c.x, -c.y, 0.0f, 1.0f};
    const PapaRibbonVertex next_right{d.x, -d.y, 1.0f, 1.0f};
    vertices.insert(vertices.end(), {left, right, next_left, right, next_right, next_left});
}

std::vector<PapaRibbonVertex> build_hold_markers(const std::vector<MdePoint>& points,
                                                const std::vector<float>& lengths, const MdeNote& note) {
    const auto count = note.tail->judgement_count;
    if (points.size() < 2 || count < 2) return {};
    const auto step = lengths.back() / static_cast<float>(count - 1);
    if (!(step > 0.0f)) return {};

    std::vector<PapaRibbonVertex> vertices;
    auto remaining = 0.0f;
    auto target = 0.0f;
    const auto origin = as_float_point(note.position);
    // 0x3B9D64–0x3BA1F4 compares two independently accumulated binary32 distances.
    for (std::size_t i = 1; i < points.size(); ++i) {
        const auto length = lengths[i] - lengths[i - 1];
        remaining += length;
        while (step <= remaining && vertices.size() / 6 < static_cast<std::size_t>(count)) {
            target += step;
            const auto fraction = (target - lengths[i - 1]) / length;
            const auto center = as_float_point(lerp(points[i - 1], points[i], fraction)) - origin;
            const auto direction = unit(as_float_point(points[i]) - as_float_point(points[i - 1]));
            append_marker(vertices, center, direction);
            remaining -= step;
        }
    }
    return vertices;
}

int sign(float value) {
    return (value > 0.0f) - (value < 0.0f);
}

std::int32_t sample_count(float density) {
    if (!(density < static_cast<float>(std::numeric_limits<std::int32_t>::max()))) {
        throw std::invalid_argument("Hold path sample count exceeds int32");
    }
    return static_cast<std::int32_t>(density);
}

void append_straight(std::vector<MdePoint>& points, MdePoint start, MdePoint end, float spacing) {
    const auto count = sample_count(distance(start, end) / spacing);
    for (std::int32_t i = 0; i < count; ++i) {
        points.push_back(lerp(start, end, static_cast<float>(i) / static_cast<float>(count)));
    }
}

void append_arc_samples(std::vector<MdePoint>& points, FloatPoint center, FloatPoint radial,
                        float angle, std::int32_t count, bool clockwise) {
    // The two native helpers advance the angle by repeated binary32 addition.
    const float step = count == 0 ? std::numeric_limits<float>::infinity()
                                  : angle / static_cast<float>(count);
    float cosine = 1.0f;
    float sine = clockwise ? -0.0f : 0.0f;
    float t = 0.0f;
    for (;;) {
        const float x = multiply(cosine, radial.x) - multiply(sine, radial.y);
        const float y = multiply(sine, radial.x) + multiply(cosine, radial.y);
        points.push_back({center.x + x, center.y + y});
        t += step;
        if (!(t < angle)) break;
        const float rotated = clockwise ? -t : t;
        // Round the transcendental result at the native float service boundary.
        cosine = static_cast<float>(std::cos(static_cast<double>(rotated)));
        sine = static_cast<float>(std::sin(static_cast<double>(rotated)));
    }
}

void append_circle(std::vector<MdePoint>& points, MdePoint first, MdePoint second, bool clockwise) {
    // 0x3B4EB4 treats the controls as opposite ends of a diameter.
    const auto a = as_float_point(first);
    const auto b = as_float_point(second);
    const FloatPoint center{multiply(a.x + b.x, 0.5f), multiply(a.y + b.y, 0.5f)};
    const auto radial = a - center;
    const float half_length = multiply(norm(radial), pi);
    const auto count = sample_count((half_length + half_length) / circle_spacing);
    append_arc_samples(points, center, radial, two_pi, count, clockwise);
    points.push_back({a.x, a.y});
}

void append_three_point_arc(std::vector<MdePoint>& points, MdePoint first, MdePoint second, MdePoint third) {
    // 0x3B5524, called by the three-control branch of 0x3B62CC.
    // The geometry chooses the winding without reading mIsCircleClockwise.
    const auto a = as_float_point(first);
    const auto b = as_float_point(second);
    const auto c = as_float_point(third);
    const auto ab = a - b;
    const auto cb = c - b;
    const float determinant = cross(ab, cb);
    if (determinant == 0.0f) return;

    const auto half_square_difference = [&](FloatPoint p) {
        const float dx = multiply(p.x, p.x) - multiply(b.x, b.x);
        return multiply((dx + multiply(p.y, p.y)) - multiply(b.y, b.y), 0.5f);
    };
    const float sa = half_square_difference(a);
    const float sc = half_square_difference(c);
    const FloatPoint center{
        (multiply(sa, cb.y) - multiply(sc, ab.y)) / determinant,
        (multiply(ab.x, sc) - multiply(cb.x, sa)) / determinant,
    };
    const auto ra = a - center;
    const auto rb = b - center;
    const auto rc = c - center;
    const float radius = norm(ra);
    const float cross_ab = cross(ra, rb);
    const float cross_bc = cross(rb, rc);
    const float cross_ac = cross(ra, rc);
    const float radial_cosine = dot(ra, rc) / multiply(radius, norm(rc));
    float angle = static_cast<float>(std::acos(static_cast<double>(radial_cosine)));
    bool clockwise;
    if (norm({ra.x + rc.x, ra.y + rc.y}) == 0.0f) {
        angle = pi;
        clockwise = cross_ab < 0.0f;
    } else if (norm({ra.x + rb.x, ra.y + rb.y}) == 0.0f) {
        angle = two_pi - angle;
        clockwise = cross_bc < 0.0f;
    } else if (norm({rb.x + rc.x, rb.y + rc.y}) == 0.0f) {
        angle = two_pi - angle;
        clockwise = cross_ab < 0.0f;
    } else {
        if (sign(cross_ab) != sign(cross_bc) || sign(cross_bc) != sign(cross_ac)) {
            angle = two_pi - angle;
        }
        if (std::abs(angle - pi) < 0.0001f) clockwise = !(cross_ab > 0.0f);
        else clockwise = angle < pi ? !(cross_ac > 0.0f) : cross_ac > 0.0f;
    }

    if (angle > 0.0f) {
        const auto count = sample_count(multiply(angle, radius) / circle_spacing);
        append_arc_samples(points, center, ra, angle, count, clockwise);
    }
    points.push_back({c.x, c.y});
}

float basis(const std::vector<float>& knots, std::size_t i, std::size_t order, float t) {
    if (order == 1) return knots[i] <= t && t < knots[i + 1] ? 1.0f : 0.0f;

    const float left = basis(knots, i, order - 1, t);
    const float right = basis(knots, i + 1, order - 1, t);
    const float start = knots[i];
    const float middle = knots[i + order - 1];
    const float end = knots[i + order];
    const float next = knots[i + 1];
    const float a = middle == start ? 0.0f : (t - start) / (middle - start);
    const float b = end == next ? 0.0f : (end - t) / (end - next);
    return multiply(a, left) + multiply(b, right);
}

std::vector<MdePoint> sampled_points(const MdeTail& tail, MdeNoteKind kind) {
    const auto& controls = tail.points;
    const auto count = controls.size();
    std::vector<MdePoint> points;
    if (tail.circle) {
        if (count == 2) {
            append_circle(points, controls[0], controls[1], tail.clockwise);
        } else {
            // 0x3B62CC shares one end between consecutive triples.
            std::size_t i = 0;
            for (; i + 2 < count; i += 2) {
                append_three_point_arc(points, controls[i], controls[i + 1], controls[i + 2]);
            }
            if (i + 1 < count) append_straight(points, controls[i], controls[i + 1], circle_spacing);
        }
        return points;
    }
    if (count == 2) {
        // Hold 0x3BA36C divides by 20, LongSlide 0x3BC340 by 5.
        const float spacing = kind == MdeNoteKind::LongSlide ? 5.0f : 20.0f;
        append_straight(points, controls[0], controls[1], spacing);
        return points;
    }

    // 0x3BE8F4–0x3BE95C builds the order-three knot vector. 0x3BE670
    // samples the half-open parameter interval using repeated binary32 addition.
    constexpr std::size_t order = 3;
    std::vector<float> knots(count + order, 0.0f);
    for (std::size_t i = order; i < count; ++i) knots[i] = static_cast<float>(i - 2);
    const float end = knots[count - 1] + 1.0f;
    std::fill(knots.begin() + count, knots.end(), end);
    const float step = 0.5f / static_cast<float>(count - 1);
    for (float t = 0.0f; t < end; t += step) {
        float x = 0.0f;
        float y = 0.0f;
        for (std::size_t i = 0; i < count; ++i) {
            const float weight = basis(knots, i, order, t);
            x += multiply(weight, static_cast<float>(controls[i].x));
            y += multiply(weight, static_cast<float>(controls[i].y));
        }
        points.push_back({x, y});
    }
    return points;
}

float head_progress(const MdeNote& note, std::int64_t now) {
    if (note.kind == MdeNoteKind::Hold && note.tail->head_follow != true) return 0.0f;
    if (now <= note.tick_ms) return 0.0f;
    if (now >= note.tail->end_tick_ms) return 1.0f;
    return static_cast<float>(now - note.tick_ms) /
           static_cast<float>(static_cast<std::int64_t>(note.tail->end_tick_ms) - note.tick_ms);
}

} // namespace

PapaHoldPath::PapaHoldPath(const MdeNote& note) : hold_marker_origin_(note.position) {
    if (!note.tail) throw std::invalid_argument("Hold path requires a tail");
    const auto& tail = *note.tail;
    // The constructor returns with an empty vector, but 0x3BAA58 / 0x3BAE9C
    // read a sample from it when the fixed-head Hold's outer end moves.
    if (tail.points.size() < 2) throw std::invalid_argument("Hold path requires controls");
    points_ = sampled_points(tail, note.kind);
    // At 0x3B9778 / 0x3BBBEC a constructed empty path would request 0xFFFFFF70 bytes.
    if (points_.empty()) throw std::invalid_argument("Hold path generates no samples");

    lengths_.reserve(points_.size());
    lengths_.push_back(0.0f);
    for (std::size_t i = 1; i < points_.size(); ++i) {
        lengths_.push_back(lengths_.back() + distance(points_[i - 1], points_[i]));
    }
    // Hold 0x3B9754 and LongSlide 0x3BBBC8 write six vertices per path interval.
    ribbon_ = build_ribbon(points_, lengths_, note.kind);
    if (note.kind == MdeNoteKind::Hold) hold_markers_ = build_hold_markers(points_, lengths_, note);
    else slide_overlay_ = ribbon_;
}

void PapaHoldPath::advance_slide_overlay(std::int32_t delta_ms) {
    // 0x3BCD00 uses binary32 0x3A83126F; the native loop rounds at every subtraction.
    const auto shift = multiply(static_cast<float>(delta_ms), 0.001f);
    for (auto& vertex : slide_overlay_) vertex.v -= shift;
}

PapaPathCursor PapaHoldPath::cursor_at(float progress, MdePoint origin) const {
    if (progress == 0.0f) return {origin, 0};
    if (progress == 1.0f) return {points_.back(), points_.size() - 1};
    const float travelled = progress * length();
    // 0x3BA9EC and the LongSlide equivalent advance while the sample is below the target.
    const auto sample = std::lower_bound(lengths_.begin(), lengths_.end(), travelled);
    const auto i = static_cast<std::size_t>(sample - lengths_.begin());
    if (i == 0) return {points_.front(), i};
    if (i == points_.size()) return {points_.back(), i};
    const float fraction = (travelled - lengths_[i - 1]) / (lengths_[i] - lengths_[i - 1]);
    return {lerp(points_[i - 1], points_[i], fraction), i};
}

MdePoint PapaHoldPath::head_at(const MdeNote& note, std::int64_t now) const {
    return cursor_at(head_progress(note, now), note.position).position;
}

PapaPathClip PapaHoldPath::clip_at(const MdeNote& note, std::int64_t now) const {
    const auto start = static_cast<std::int64_t>(note.tick_ms);
    const auto show = static_cast<std::int64_t>(note.show_tick_ms);
    const auto end = static_cast<std::int64_t>(note.tail->end_tick_ms);
    const float duration = static_cast<float>(end - start);
    float outer = 0.0f;
    if (note.kind == MdeNoteKind::LongSlide || note.tail->head_follow == true) {
        // Hold 0x3BAC40, LongSlide 0x3BCBD8.
        outer = now >= show + (end - start) ? 1.0f : static_cast<float>(now - show) / duration;
    } else if (now > show && now <= start) {
        // Fixed-head Hold shows the full path at the head tick and retracts it afterwards.
        outer = static_cast<float>(now - show) / static_cast<float>(start - show);
    } else if (now > start && now <= end && now > show) {
        outer = 1.0f - static_cast<float>(now - start) / duration;
    }
    const auto head = head_progress(note, now);
    return {cursor_at(head, note.position), cursor_at(outer, note.position), head, outer};
}

PapaPathDrawRanges PapaHoldPath::draw_ranges(const MdeNote& note, const PapaPathClip& clip) const {
    // 0x3BACF8–0x3BAD18 and 0x3BCC6C–0x3BCCC4 select whole path intervals.
    const auto start = static_cast<std::int64_t>(clip.head.sample_index);
    const auto end = static_cast<std::int64_t>(clip.outer.sample_index);
    const PapaVertexRange body{start * 6, (end - start) * 6};
    if (note.kind == MdeNoteKind::LongSlide) return {body, body};

    // Hold's marker draw counts are based on the reserved vertex count, including its unused suffix.
    // 0x3BAD1C–0x3BAD80 converts to float before multiplying and dividing by 6.
    const auto allocated = static_cast<float>(static_cast<std::int64_t>(note.tail->judgement_count) * 6);
    const auto marker_position = [allocated](float fraction) {
        return static_cast<std::int64_t>(multiply(fraction, allocated) / 6.0f);
    };
    const auto first = marker_position(clip.head_fraction);
    const auto last = marker_position(clip.outer_fraction) - 1;
    return {body, {first * 6, (last - first) * 6}};
}

} // namespace rm64::papa
