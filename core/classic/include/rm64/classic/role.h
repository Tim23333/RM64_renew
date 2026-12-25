#ifndef RM64_CLASSIC_ROLE_H
#define RM64_CLASSIC_ROLE_H

#include <array>
#include <cstdint>

namespace rm64::classic {

enum class RoleId { none = 0, kitty = 1002, dream_girl = 1017 };

struct RoleSkill {
    int id;
    int value;
};

struct RoleDefinition {
    int level;
    std::array<RoleSkill, 7> skills;
    [[nodiscard]] int value(int skill_id) const noexcept;
};

[[nodiscard]] constexpr bool classic_role_supported(std::uint32_t id) noexcept {
    return id == 0 || (id >= 1001 && id <= 1017);
}

[[nodiscard]] const RoleDefinition& classic_role_definition(RoleId id);

struct RoleProfile {
    int level;
    int window_property;
    int life_property;
    int damage_property;
    int heal_property;
    int revive_property;

    [[nodiscard]] int primary_bonus_ms() const noexcept { return window_property * 19 / 100; }
};

struct RoleState {
    int miss_to_great = 0;
    int preventive_miss_to_great = 0;
    int great_to_perfect = 0;
    int grade_protection = 0;
    int hold_repairs = 0;
    int hold_repair_snapshot = 0;
    int miss_changes = 0;
    int great_changes = 0;
};

struct AdjustedJudgement {
    int grade;
    bool role_changed = false;
    bool repaired = false;
    bool super_time = false;
    std::uint32_t consumed_skills = 0; // Bit indexed by the original property ID.
};

struct LocalItemUses {
    int miss_to_great = 0;
    int great_to_perfect = 0;
    bool life_refill = false;
};

class RoleRules final {
public:
    explicit RoleRules(RoleId id);
    [[nodiscard]] RoleProfile profile() const noexcept { return profile_; }
    [[nodiscard]] const RoleState& state() const noexcept { return state_; }
    [[nodiscard]] bool spend_hold_repair(bool judgement_follows = true) noexcept;
    [[nodiscard]] AdjustedJudgement adjust(int raw, int secondary, bool super_time_active) noexcept;
    [[nodiscard]] AdjustedJudgement adjust(int raw, int secondary, bool super_time_active,
                                           LocalItemUses& items) noexcept;

private:
    RoleId id_;
    RoleProfile profile_{};
    RoleState state_;
};

} // namespace rm64::classic

#endif
