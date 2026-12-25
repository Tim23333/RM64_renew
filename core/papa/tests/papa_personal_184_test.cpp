#include "rm64/papa_personal_184.h"
#include "rm64/papa_timing_judgement.h"

#include <array>
#include <cstdio>
#include <cstdlib>
#include <iostream>
#include <limits>
#include <string_view>

#define CHECK(e) do { if (!(e)) { std::fprintf(stderr, "%s:%d: %s\n", __FILE__, __LINE__, #e); std::exit(1); } } while (0)

namespace {

struct StartFixture {
    int32_t chart_ms = 120;
    int32_t calls = 0;
    int32_t resumes = 0;
};

int32_t update_start(void* ctx, int32_t delta_ms) {
    auto& f = *static_cast<StartFixture*>(ctx);
    CHECK(delta_ms == 16);
    if (++f.calls == 5) {
        ++f.resumes;
        return 1;
    }
    return f.resumes;
}

void opening_contract() {
    StartFixture f;
    for (int frame = 0; frame < 120; ++frame) {
        CHECK(rm64_papa_184_opening_step(1, 0, 16, update_start, &f) == RM64_PAPA_184_HELD);
    }
    CHECK(rm64_papa_184_opening_step(1, 1, 16, update_start, &f) == RM64_PAPA_184_HELD);
    for (int frame = 0; frame < 120; ++frame) {
        CHECK(rm64_papa_184_opening_step(0, 1, 16, update_start, &f) == RM64_PAPA_184_HELD);
    }
    CHECK(f.calls == 0 && f.resumes == 0 && f.chart_ms == 120);
    for (int frame = 0; frame < 5; ++frame) {
        CHECK(rm64_papa_184_opening_step(0, 0, 16, update_start, &f) == (frame == 4 ? 1 : 0));
    }
    CHECK(f.calls == 5 && f.resumes == 1);
    CHECK(rm64_papa_184_opening_step(0, 0, 16, nullptr, nullptr) == RM64_PAPA_184_INVALID);
}

void offset_contract() {
    constexpr auto clock_min = std::numeric_limits<int32_t>::min();
    constexpr auto clock_max = std::numeric_limits<int32_t>::max();
    CHECK(rm64_papa_184_enter_clock(-25, 0) == -25);
    CHECK(rm64_papa_184_enter_clock(-25, 35) == 10);
    CHECK(rm64_papa_184_enter_clock(-25, -35) == -60);
    CHECK(rm64_papa_184_enter_clock(-25, 3600000) == 3599975);
    CHECK(rm64_papa_184_enter_clock(-25, -3600000) == -3600025);
    CHECK(rm64_papa_184_enter_clock(-25, 3600001) == -25);
    CHECK(rm64_papa_184_enter_clock(-25, -3600001) == -25);
    CHECK(rm64_papa_184_enter_clock(clock_max - 1, 1) == clock_max);
    CHECK(rm64_papa_184_enter_clock(clock_min + 1, -1) == clock_min);
    CHECK(rm64_papa_184_enter_clock(clock_max, 1) == clock_max);
    CHECK(rm64_papa_184_enter_clock(clock_min, -1) == clock_min);
}

void timing_grade_contract() {
    using rm64::papa::grade_note_timing;
    struct Expected {
        int32_t offset_ms;
        int32_t raw;
        int32_t candidate;
    };
    constexpr Expected base[]{
        {-201, -1, -1}, {-200, 2, 2}, {-100, 1, 1}, {-10, 0, 0},
        {0, 0, 0}, {10, 0, 0}, {11, 1, 1}, {100, 1, 1}, {101, 2, 2},
        {200, 2, 2}, {201, 3, 3},
    };
    constexpr Expected property_80[]{
        {-216, -1, -1}, {-215, 2, -1}, {-200, 2, 2}, {-116, 2, 2}, {-115, 1, 2},
        {-26, 1, 1}, {-25, 0, 1}, {0, 0, 0}, {25, 0, 1}, {26, 1, 1},
        {115, 1, 2}, {116, 2, 2}, {215, 2, 3}, {216, 3, 3},
    };
    constexpr int32_t head_ms = 4749;
    for (const auto& item : base) {
        const auto grades = grade_note_timing(head_ms, head_ms + item.offset_ms, 0);
        CHECK(grades.raw_grade == item.raw && grades.candidate_grade == item.candidate);
        CHECK(grades.argument == 255);
    }
    for (const auto& item : property_80) {
        const auto grades = grade_note_timing(head_ms, head_ms + item.offset_ms, 80);
        CHECK(grades.raw_grade == item.raw && grades.candidate_grade == item.candidate);
        CHECK(grades.argument == 255);
    }
}

void role_expiry_grade_trace() {
    using namespace rm64::papa;
    struct Samples {
        std::array<std::uint32_t, 3> clock;
        std::size_t index = 0;
    };
    const auto sample = [](void* context) -> std::uint32_t {
        auto& samples = *static_cast<Samples*>(context);
        CHECK(samples.index < samples.clock.size());
        return samples.clock[samples.index++];
    };
    std::int32_t property, offset;
    std::uint32_t start, duration, first, second, third;
    while (std::cin >> property >> offset >> start >> duration >> first >> second >> third) {
        Samples samples{{first, second, third}};
        const PapaRoleTimingLifetime lifetime{start, duration, sample, &samples};
        const auto grade = grade_note_timing(4749, 4749 + offset, {property, &lifetime});
        std::cout << grade.raw_grade << '\t' << grade.candidate_grade << '\t' << samples.index << '\n';
    }
}

struct RoleFixture {
    int32_t grade;
    int32_t protection_seen = -1;
    int32_t calls = 0;
    bool base_consumes = false;
};

int32_t base_adjust(void* ctx, rm64_papa_184_role_state* state, rm64_papa_184_judgement_input input) {
    auto& f = *static_cast<RoleFixture*>(ctx);
    CHECK(input.raw_grade == 4 && input.candidate_grade == 3 && input.argument == 255);
    ++f.calls;
    f.protection_seen = state->protection_remaining;
    if (f.base_consumes) --state->protection_remaining;
    return f.grade;
}

rm64_papa_184_judgement_output adjust(uint32_t role, rm64_papa_184_role_state& state, RoleFixture& f) {
    rm64_papa_184_judgement_output out{};
    CHECK(rm64_papa_184_role_adjust(role, &state, {4, 3, 255}, base_adjust, &f, &out) == 1);
    CHECK(f.calls == 1);
    return out;
}

void role_contract() {
    {
        rm64_papa_184_role_state state{4, 11, 12};
        RoleFixture f{4};
        const auto out = adjust(1001, state, f);
        CHECK(out.grade == 4 && out.event_count == 0);
        CHECK(f.protection_seen == 4 && state.protection_remaining == 4 && state.previous_long_fill == 12);
    }
    {
        rm64_papa_184_role_state state{4, 11, 12};
        RoleFixture f{4};
        const auto out = adjust(RM64_PAPA_184_DREAM_ROLE, state, f);
        CHECK(out.grade == 0 && out.event_count == 0);
        CHECK(f.protection_seen == 0 && state.protection_remaining == 4 && state.previous_long_fill == 11);
    }
    for (const int32_t grade : {-1, 0, 1, 5, 6}) {
        rm64_papa_184_role_state state{4, 11, 11};
        RoleFixture f{grade};
        const auto out = adjust(RM64_PAPA_184_DREAM_ROLE, state, f);
        const bool converted = grade >= 1 && grade <= 5;
        CHECK(out.grade == (converted ? 0 : grade));
        CHECK(state.protection_remaining == (converted ? 3 : 4));
        CHECK(out.event_count == (converted ? 2u : 0u));
        if (converted) CHECK(out.events[0] == 21 && out.events[1] == 16);
        CHECK(f.protection_seen == 4 && state.previous_long_fill == 11);
    }
    {
        rm64_papa_184_role_state state{4, 11, 11};
        RoleFixture f{3, -1, 0, true};
        const auto out = adjust(RM64_PAPA_184_DREAM_ROLE, state, f);
        CHECK(out.grade == 0 && out.event_count == 0 && state.protection_remaining == 3);
    }
    {
        rm64_papa_184_role_state state{0, 11, 11};
        RoleFixture f{3};
        const auto out = adjust(RM64_PAPA_184_DREAM_ROLE, state, f);
        CHECK(out.grade == 3 && out.event_count == 0 && state.protection_remaining == 0);
    }
}

void summary_contract() {
    constexpr auto size = RM64_PAPA_184_SUMMARY_SIZE;
    const rm64_papa_184_finalized device{5, 4810, 375, 375, 0, 0, 0};
    std::array<uint8_t, size + 2> bytes;
    bytes.fill(0xa5);
    CHECK(rm64_papa_184_summary(nullptr, bytes.data() + 1, size) == 0);
    CHECK(rm64_papa_184_summary(&device, bytes.data() + 1, size - 1) == RM64_PAPA_184_INVALID);
    for (uint8_t value : bytes) CHECK(value == 0xa5);

    CHECK(rm64_papa_184_summary(&device, bytes.data() + 1, size) == 1);
    std::array<uint8_t, size> expected{};
    expected[2] = 5;
    expected[3] = expected[7] = 0xca;
    expected[4] = expected[8] = 0x12;
    expected[11] = expected[32] = 0x77;
    expected[12] = expected[33] = 1;
    CHECK(bytes.front() == 0xa5 && bytes.back() == 0xa5);
    for (size_t i = 0; i < expected.size(); ++i) CHECK(bytes[i + 1] == expected[i]);

    const rm64_papa_184_finalized width{3, -1, 0xabcd0021, 0x10003, 202, 33, 4};
    CHECK(rm64_papa_184_summary(&width, bytes.data() + 1, size) == 1);
    const auto* wire = bytes.data() + 1;
    for (int i = 3; i < 11; ++i) CHECK(wire[i] == 0xff);
    CHECK(wire[11] == 0x21 && wire[12] == 0 && wire[32] == 3 && wire[33] == 0);
    CHECK(wire[34] == 202 && wire[36] == 33 && wire[38] == 4);
}

void record_score_contract() {
    int32_t score = -1;
    CHECK(rm64_papa_184_record_score(RM64_PAPA_184_COMPLETED, 4500, 4810, &score) == 1);
    CHECK(score == 4810);
    CHECK(rm64_papa_184_record_score(RM64_PAPA_184_FAILED, 1236, 4810, &score) == 1);
    CHECK(score == 1236);
    CHECK(rm64_papa_184_record_score(RM64_PAPA_184_QUIT, 689, -1, &score) == 1);
    CHECK(score == 689);
    CHECK(rm64_papa_184_record_score(RM64_PAPA_184_COMPLETED, 0, -1, &score) == RM64_PAPA_184_INVALID);
    CHECK(rm64_papa_184_record_score(RM64_PAPA_184_FAILED, -1, 0, &score) == RM64_PAPA_184_INVALID);
    CHECK(score == 689);
    CHECK(rm64_papa_184_record_score(RM64_PAPA_184_FAILED, 0, -1, &score) == 1);
    CHECK(score == 0);
}

}

int main(int argc, char** argv) {
    if (argc == 2 && std::string_view(argv[1]) == "--role-expiry-grade-trace") {
        role_expiry_grade_trace();
        return 0;
    }
    opening_contract();
    offset_contract();
    timing_grade_contract();
    role_contract();
    summary_contract();
    record_score_contract();
    std::puts("PASS_PAPA_PERSONAL_184 opening_delegate enter_offset role_wrapper summary_bytes record_score");
}
