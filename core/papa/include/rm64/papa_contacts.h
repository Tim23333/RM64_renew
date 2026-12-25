#ifndef RM64_PAPA_CONTACTS_H
#define RM64_PAPA_CONTACTS_H

#include <cstdint>

namespace rm64::papa {

enum class ContactAction { Down, Move, Up };

// Original touch records keep the low halfword and read it as signed.
inline std::int16_t touch_coordinate_halfword(std::int32_t value) {
    const auto low = static_cast<std::uint16_t>(value);
    return static_cast<std::int16_t>(low < 0x8000u ? low : static_cast<std::int32_t>(low) - 0x10000);
}

struct ContactSample {
    std::uint64_t time_us;
    double x;
    double y;
};

struct ContactEvent {
    ContactAction action;
    std::uint32_t id;
    ContactSample sample;
};

} // namespace rm64::papa

#endif
