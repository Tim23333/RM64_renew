#include "rm64/papa_mde.h"

#include "tinyxml2.h"

#include <algorithm>
#include <charconv>
#include <cmath>
#include <limits>
#include <locale>
#include <sstream>
#include <stdexcept>
#include <type_traits>
#include <utility>

namespace rm64::papa {
namespace {

using tinyxml2::XMLElement;

[[noreturn]] void fail(std::string detail) {
    throw std::runtime_error("MDE: " + detail);
}

std::string decode_base64(std::string_view bytes) {
    constexpr std::string_view alphabet =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    constexpr std::string_view whitespace = " \t\r\n";
    const auto first_pad = bytes.find('=');
    if (first_pad != bytes.npos) {
        // The original decoder (0x49BE04) stops at the first padding byte.
        bytes.remove_suffix(bytes.size() - bytes.find_last_not_of(whitespace) - 1);
        const auto padding = bytes.substr(first_pad);
        if ((padding != "=" && padding != "==") || bytes.size() % 4 != 0) {
            fail("invalid Base64 padding");
        }
        bytes = bytes.substr(0, first_pad);
    } else if (bytes.size() % 4 == 1 && whitespace.find(bytes.back()) != whitespace.npos) {
        // One trailing byte cannot emit data after a complete quartet.
        // With a partial quartet the native decoder produces different bytes,
        // so leave that form to the ordinary Base64 validation below.
        bytes.remove_suffix(1);
    }
    if (bytes.empty() || bytes.size() % 4 == 1) {
        fail("invalid Base64 length");
    }

    std::string data;
    data.reserve(bytes.size() / 4 * 3 + 2);
    unsigned int bits = 0;
    unsigned int pending = 0;
    for (const auto character : bytes) {
        const auto value = alphabet.find(character);
        if (value == alphabet.npos) {
            fail("invalid Base64 character");
        }
        bits = (bits << 6) | static_cast<unsigned int>(value);
        pending += 6;
        if (pending >= 8) {
            pending -= 8;
            data.push_back(static_cast<char>((bits >> pending) & 0xff));
        }
    }

    const auto last_text = data.find_last_not_of('\0');
    if (last_text == data.npos) {
        fail("empty XML payload");
    }
    data.resize(last_text + 1);
    if (data.find('\0') != data.npos) {
        fail("embedded NUL in XML");
    }
    return data;
}

const XMLElement& required(const XMLElement& parent, const char* field) {
    const auto* child = parent.FirstChildElement(field);
    if (!child) {
        fail(std::string(parent.Name()) + " missing " + field);
    }
    return *child;
}

std::string_view trim_xml_whitespace(std::string_view text) {
    constexpr std::string_view whitespace = " \t\n\r";
    const auto start = text.find_first_not_of(whitespace);
    if (start == text.npos) return {};
    return text.substr(start, text.find_last_not_of(whitespace) - start + 1);
}

template <typename T>
T value(const XMLElement& element) {
    const char* text = element.GetText();
    std::string_view raw = text ? text : "";
    if constexpr (std::is_same_v<T, std::string>) {
        return std::string(raw);
    } else {
        raw = trim_xml_whitespace(raw);
        if (raw.empty()) {
            fail(std::string(element.Name()) + " is empty");
        }
        if constexpr (std::is_same_v<T, bool>) {
            if (raw == "true" || raw == "True" || raw == "TRUE" || raw == "1" || raw == "0x1") {
                return true;
            }
            if (raw == "false" || raw == "False" || raw == "FALSE" || raw == "0" || raw == "0x0") {
                return false;
            }
        } else if constexpr (std::is_integral_v<T>) {
            // The original numeric reader calls atoi (0x67AB8).
            if (raw.size() > 1 && raw.front() == '+' && raw[1] != '-') raw.remove_prefix(1);
            T parsed{};
            const auto end = raw.data() + raw.size();
            const auto result = std::from_chars(raw.data(), end, parsed);
            if (result.ec == std::errc{} && result.ptr == end) {
                return parsed;
            }
        } else {
            std::istringstream stream{std::string(raw)};
            stream.imbue(std::locale::classic());
            T parsed{};
            if ((stream >> parsed) && stream.eof() && std::abs(parsed) <= std::numeric_limits<float>::max()) {
                // 0x67B0C -> 0x67B18 converts the decimal to a stored binary32 word.
                return static_cast<float>(parsed);
            }
        }
        fail(std::string(element.Name()) + " has an invalid value");
    }
}

template <typename T>
T value(const XMLElement& parent, const char* field) {
    return value<T>(required(parent, field));
}

template <typename T>
std::optional<T> optional_value(const XMLElement& parent, const char* field) {
    const auto* element = parent.FirstChildElement(field);
    return element ? std::optional{value<T>(*element)} : std::nullopt;
}

MdePoint read_point(const XMLElement& node) {
    return {value<double>(node, "x"), value<double>(node, "y")};
}

std::optional<MdeNoteKind> read_kind(const XMLElement& node) {
    const char* type = node.Attribute("xsi:type");
    if (!type) {
        fail("CNoteBase missing xsi:type");
    }
    const std::string_view name(type);
    if (name == "CNoteSingle") {
        return MdeNoteKind::Tap;
    }
    if (name == "CNoteLong") {
        return MdeNoteKind::Hold;
    }
    if (name == "CNoteSlide") {
        return MdeNoteKind::Slide;
    }
    if (name == "CNoteLongSlide") {
        return MdeNoteKind::LongSlide;
    }
    // The original note factory returns no object for an unknown class.
    return std::nullopt;
}

MdeTail read_tail(const XMLElement& node) {
    // The Hold and LongSlide constructors clear the circle flag at 0x3B93EC / 0x3BB868.
    const bool circle = optional_value<bool>(node, "mIsCircleTail").value_or(false);
    const auto clockwise = optional_value<bool>(node, "mIsCircleClockwise");
    MdeTail tail{
        optional_value<std::int32_t>(node, "mEndGrid"),
        value<std::int32_t>(node, "mEndTick"),
        value<std::int32_t>(node, "mJudgeCnt"),
        value<double>(node, "mTailLength"),
        circle,
        clockwise.value_or(false),
        optional_value<bool>(node, "mIsHeadFollowType"),
        {},
    };
    if (const auto* points = node.FirstChildElement("mPoints")) {
        for (auto* child = points->FirstChildElement("Vector2"); child; child = child->NextSiblingElement("Vector2")) {
            tail.points.push_back(read_point(*child));
        }
    }
    // 0x3B6304–0x3B6318 uses the serialized direction only for the two-control circle.
    if (tail.circle && tail.points.size() == 2 && !clockwise) {
        fail("CNoteBase missing mIsCircleClockwise");
    }
    return tail;
}

MdeNote read_note(const XMLElement& node, MdeNoteKind kind) {
    MdeNote note{
        kind,
        value<std::int32_t>(node, "mIdx"),
        optional_value<std::int32_t>(node, "mGrid"),
        value<std::int32_t>(node, "mTick"),
        value<std::int32_t>(node, "mShowNoteTick"),
        optional_value<std::int32_t>(node, "mShowNoteGridLength"),
        read_point(required(node, "mPos")),
        read_point(required(node, "mStartPos")),
        optional_value<double>(node, "mStartDistance"),
        optional_value<std::string>(node, "mStartDirection"),
        value<bool>(node, "mDrawArrow"),
        value<double>(node, "mArrowRota"),
        value<bool>(node, "mDrawLink"),
        read_point(required(node, "mLinkPos")),
        value<std::int32_t>(node, "mLinkNoteIdx"),
        optional_value<bool>(node, "mNoteInCurve").value_or(true), // Base constructor 0x3B7A30.
        optional_value<std::int32_t>(node, "mSamePosPreNoteIdx").value_or(-1), // 0x3B7A24.
        std::nullopt,
        std::nullopt,
    };
    if (note.kind == MdeNoteKind::Slide) {
        const auto text = optional_value<std::string>(node, "mSlideDirection").value_or("");
        const auto direction = trim_xml_whitespace(text);
        const auto match = std::find(mde_slide_directions.begin(), mde_slide_directions.end(), direction);
        // The original XML reader trims text before 0x3BDB18 compares the direction token.
        note.slide_direction = match == mde_slide_directions.end() ? "Right" : std::string(*match);
    }
    if (note.kind == MdeNoteKind::Hold || note.kind == MdeNoteKind::LongSlide) {
        note.tail = read_tail(node);
    }
    return note;
}

template <typename T, typename Read>
void read_list(const XMLElement& root, const char* name, const char* tag, std::vector<T>& out, Read read) {
    const auto* list = root.FirstChildElement(name);
    if (!list) return;
    for (auto* entry = list->FirstChildElement(tag); entry; entry = entry->NextSiblingElement(tag)) {
        out.push_back(read(*entry));
    }
}

} // namespace

MdeChart read_mde(std::string_view bytes) {
    const std::string xml = decode_base64(bytes);
    tinyxml2::XMLDocument document;
    if (document.Parse(xml.data(), xml.size()) != tinyxml2::XML_SUCCESS) {
        fail(document.ErrorStr());
    }
    const auto* root = document.RootElement();
    if (!root || std::string_view(root->Name()) != "CTimeStream" || root->NextSiblingElement()) {
        fail("expected a CTimeStream note document");
    }
    // The original owner reads the top-level lists by name.
    MdePoint canvas_size{3840, 2560}; // Original MDE cold clear at 0x3B3DA8.
    if (const auto* canvas = root->FirstChildElement("mCanvasSize")) {
        canvas_size.x = optional_value<double>(*canvas, "x").value_or(canvas_size.x);
        canvas_size.y = optional_value<double>(*canvas, "y").value_or(canvas_size.y);
    }
    MdeChart chart{
        optional_value<std::string>(*root, "mSongName").value_or(""),
        optional_value<std::string>(*root, "mBGImagePath"),
        optional_value<double>(*root, "mLength").value_or(0),
        optional_value<double>(*root, "mStartDelay").value_or(0),
        optional_value<double>(*root, "mBPM").value_or(100),
        value<std::int32_t>(*root, "mJudgeCnt"),
        canvas_size,
        {},
        {},
        {},
    };
    if (const auto* notes = root->FirstChildElement("mNotes")) {
        for (auto* entry = notes->FirstChildElement("CNoteBase"); entry; entry = entry->NextSiblingElement("CNoteBase")) {
            if (const auto kind = read_kind(*entry)) chart.notes.push_back(read_note(*entry, *kind));
        }
    }
    read_list(*root, "mBPMList", "CBPMData", chart.tempo, [](const XMLElement& entry) {
        return MdeTempo{optional_value<std::int32_t>(entry, "mGrid"), value<std::int32_t>(entry, "mTick"),
                        value<double>(entry, "mBPM")};
    });
    read_list(*root, "mCamList", "CNoteCamData", chart.camera, [](const XMLElement& entry) {
        return MdeCamera{optional_value<std::int32_t>(entry, "mIdx"), optional_value<std::int32_t>(entry, "mGrid"),
                         value<double>(entry, "mTick"), read_point(required(entry, "mPos")),
                         value<double>(entry, "mSize")};
    });
    return chart;
}

std::optional<MdeCameraPose> sample_mde_camera(const MdeChart& chart, double chart_tick_ms) {
    const auto& keys = chart.camera;
    if (keys.empty() || !(keys.front().tick_ms <= chart_tick_ms)) {
        return std::nullopt;
    }
    auto next = keys.begin() + 1;
    while (next != keys.end() && next->tick_ms <= chart_tick_ms) ++next;
    const auto& previous = *(next - 1);
    if (previous.tick_ms == chart_tick_ms) {
        return MdeCameraPose{previous.position, previous.size};
    }
    if (next == keys.end()) return std::nullopt;
    const double fraction = (chart_tick_ms - previous.tick_ms) /
                            (static_cast<double>(next->tick_ms) - previous.tick_ms);
    return MdeCameraPose{
        {
            previous.position.x + fraction * (next->position.x - previous.position.x),
            previous.position.y + fraction * (next->position.y - previous.position.y),
        },
        previous.size + fraction * (next->size - previous.size),
    };
}

MdePoint project_mde_point(MdePoint point, const MdeCameraPose& camera,
                           std::uint32_t viewport_width, std::uint32_t viewport_height) {
    if (viewport_width == 0 || viewport_height == 0 || !std::isfinite(camera.size) || camera.size <= 0) {
        throw std::invalid_argument("MDE projection requires a positive viewport and camera size");
    }
    constexpr double width = 960.0;
    constexpr double height = 640.0;
    const double scale = (height / 2) / camera.size;
    const double x = width / 2 + (point.x - camera.position.x) * scale;
    const double y = height / 2 - (point.y - camera.position.y) * scale;
    return {x * viewport_width / width, y * viewport_height / height};
}

} // namespace rm64::papa
