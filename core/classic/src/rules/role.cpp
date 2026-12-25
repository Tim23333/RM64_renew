#include "rm64/classic/role.h"

#include <stdexcept>

namespace rm64::classic {
namespace {

// Fixed personal APK, ARM32 seed at 0x529F00. 1012 also has P1=120
// through the native property getter; 1017 retains its own P19/P20 IDs.
constexpr RoleDefinition roles[] = {
    {50,  {{{1, 50},  {8, 7},   {4, 60}}}},
    {80,  {{{1, 80},  {8, 12},  {16, 60}, {5, 45}}}},
    {100, {{{1, 100}, {8, 15},  {9, 30},  {3, 150}, {14, 70}, {5, 150}}}},
    {100, {{{1, 100}, {13, 30}, {9, 15},  {2, 150}, {4, 60}}}},
    {80,  {{{1, 80},  {13, 15}, {9, 12},  {16, 60}, {3, 50},  {2, 50}}}},
    {80,  {{{1, 80},  {17, 30}, {16, 60}, {14, 50}, {2, 50},  {4, 50}}}},
    {100, {{{1, 100}, {10, 15}, {8, 20},  {9, 30},  {3, 150}, {2, 60}}}},
    {80,  {{{1, 80},  {13, 15}, {9, 12},  {16, 60}, {2, 90},  {5, 130}}}},
    {100, {{{1, 100}, {13, 20}, {8, 15},  {9, 15},  {2, 150}, {5, 150}}}},
    {90,  {{{1, 90},  {10, 5},  {13, 15}, {9, 12},  {3, 120}, {2, 100}}}},
    {100, {{{1, 100}, {10, 6},  {17, 40}, {16, 50}, {2, 150}, {4, 60}}}},
    {120, {{{1, 120}, {13, 25}, {8, 20},  {9, 15},  {16, 50}, {2, 170}, {4, 70}}}},
    {120, {{{1, 120}, {10, 20}, {8, 24},  {9, 35},  {3, 170}, {5, 170}}}},
    {50,  {{{1, 50},  {8, 7}}}},
    {120, {{{1, 120}, {10, 20}, {17, 45}, {9, 35},  {2, 170}}}},
    {120, {{{1, 120}, {10, 20}, {8, 24},  {14, 80}, {4, 70}}}},
    {999, {{{1, 999}, {19, 99999}, {20, 99999}}}}
};
constexpr RoleDefinition no_role{};
static_assert(std::size(roles) == 17);

int apply_great_item(int grade, LocalItemUses& items) noexcept {
    if (grade != 4 || items.great_to_perfect == 0) return grade;
    --items.great_to_perfect;
    return 2;
}

} // namespace

int RoleDefinition::value(int skill_id) const noexcept {
    for (const auto& skill : skills) if (skill.id == skill_id) return skill.value;
    return 0;
}

const RoleDefinition& classic_role_definition(RoleId id) {
    const auto number = static_cast<std::uint32_t>(id);
    if (!classic_role_supported(number)) throw std::invalid_argument("Classic role does not exist");
    return number == 0 ? no_role : roles[number - 1001];
}

RoleRules::RoleRules(RoleId id) : id_(id) {
    const auto& role = classic_role_definition(id);
    profile_ = {role.level, role.value(1), role.value(2), role.value(4), role.value(5), role.value(16)};
    state_.miss_to_great = role.value(8);
    state_.great_to_perfect = role.value(9);
    state_.preventive_miss_to_great = role.value(13);
    state_.grade_protection = role.value(id == RoleId::dream_girl ? 19 : 17);
    state_.hold_repairs = role.value(id == RoleId::dream_girl ? 20 : 10);
    state_.hold_repair_snapshot = state_.hold_repairs;
}

bool RoleRules::spend_hold_repair(bool judgement_follows) noexcept {
    if (state_.hold_repairs == 0) return false;
    --state_.hold_repairs;
    // A protected turn with no remaining units can consume a charge without scoring.
    if (!judgement_follows) state_.hold_repair_snapshot = state_.hold_repairs;
    return true;
}

AdjustedJudgement RoleRules::adjust(int raw, int secondary, bool super_time_active) noexcept {
    LocalItemUses items{};
    return adjust(raw, secondary, super_time_active, items);
}

AdjustedJudgement RoleRules::adjust(int raw, int secondary, bool super_time_active, LocalItemUses& items) noexcept {
    const bool repaired = state_.hold_repairs < state_.hold_repair_snapshot;
    state_.hold_repair_snapshot = state_.hold_repairs;
    if (raw >= 0 && raw < 5 && secondary == 5) ++state_.miss_changes;
    if (raw >= 0 && raw <= 3 && secondary > 3) ++state_.great_changes;
    int grade = raw;
    // 0x1A6B00 guards an already valid hit before the ItemManager (0x1D9980).
    // A Miss can spend both items in that call before the second ST gate.
    if (raw >= 0 && !(super_time_active && raw < 5)) {
        if (grade == 5 && items.miss_to_great > 0) {
            --items.miss_to_great;
            grade = 4;
        }
        grade = apply_great_item(grade, items);
    }
    if (repaired) return {id_ == RoleId::dream_girl ? 0 : grade, true, true, false,
                          1u << (id_ == RoleId::dream_girl ? 20 : 10)};
    if (grade < 0 || (super_time_active && grade < 5)) return {grade};

    if (id_ == RoleId::dream_girl) {
        if (grade > 0 && state_.grade_protection > 0) {
            --state_.grade_protection;
            if (grade == 5) ++state_.miss_changes;
            if (grade >= 4) ++state_.great_changes;
            return {0, true, false, false, 1u << 19};
        }
        return {grade};
    }

    std::uint32_t consumed = 0;
    // Stock Classic takes P8, then P17, then P13 on a Miss. A Miss
    // rescued to Great returns to the ItemManager at 0x1A6CB0 before P9.
    if (grade == 5) {
        if (state_.miss_to_great > 0) {
            --state_.miss_to_great;
            consumed |= 1u << 8;
        } else if (state_.grade_protection > 0) {
            --state_.grade_protection;
            ++state_.miss_changes;
            ++state_.great_changes;
            return {3, true, false, false, 1u << 17};
        } else if (state_.preventive_miss_to_great > 0) {
            --state_.preventive_miss_to_great;
            consumed |= 1u << 13;
        } else {
            return {grade};
        }
        ++state_.miss_changes;
        grade = 4;
        if (!super_time_active) grade = apply_great_item(grade, items);
    }
    if (grade == 4 && !super_time_active) {
        if (state_.great_to_perfect > 0) {
            --state_.great_to_perfect;
            consumed |= 1u << 9;
        } else if (state_.grade_protection > 0) {
            --state_.grade_protection;
            consumed |= 1u << 17;
        } else {
            return {grade, consumed != 0, false, false, consumed};
        }
        ++state_.great_changes;
        grade = 3;
    }
    return {grade, consumed != 0, false, false, consumed};
}

} // namespace rm64::classic
