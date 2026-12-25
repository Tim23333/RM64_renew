#include "rm64/classic/result.h"
#include "rm64/classic_session_abi.h"

#include <cstdio>

extern "C" int rm64_classic_test_c_connector(void);

namespace {

int skill_calls;

rm64::classic::ResultAdjustment terminal_skill(const rm64::classic::ResultStats& base,
                                              const rm64::classic::RoleState& role) noexcept {
    ++skill_calls;
    return {base.score.score + role.grade_protection, 1};
}

} // namespace

int main() {
    using namespace rm64::classic;
    if (rm64_classic_abi_version() != 3u || !rm64_classic_test_c_connector()) {
        std::fputs("FAIL: C/C++ ABI version connector\n", stderr);
        return 1;
    }
    ResultLatch first;
    ResultLatch second;
    ScoreState score{};
    score.score = 100;
    score.grades[4] = 1;
    RoleState role{};
    role.grade_protection = 10;
    role.great_changes = 13;
    role.miss_changes = 7;
    if (first.read() || !first.freeze(Outcome::complete, 0, 1234, score, 1, 1, role, terminal_skill)) {
        std::fputs("FAIL: first natural result freeze\n", stderr);
        return 2;
    }
    score.score = 200;
    role.great_changes = 14;
    role.miss_changes = 9;
    if (first.freeze(Outcome::complete, 0, 2345, score, 1, 1, role, terminal_skill) || skill_calls != 1 ||
        first.read()->base.score.score != 100 || first.read()->final.score.score != 210 ||
        first.read()->base.rating != 1 || first.read()->final.rating != 7 || first.read()->chart_us != 1234 ||
        first.read()->final.accuracy != 1.f || first.read()->final.quality != 6 ||
        first.read()->role_perfect_added != 13 || first.read()->role_miss_reduced != 7 || second.read()) {
        std::fputs("FAIL: one terminal skill call, frozen result and independent ownership\n", stderr);
        return 3;
    }
    if (!second.freeze(Outcome::quit, 0, 456, score, 1, 1, role, terminal_skill) ||
        second.read()->base.score.score != 200 || second.read()->final.score.score != 200 || skill_calls != 1) {
        std::fputs("FAIL: quit did not bypass the terminal skill\n", stderr);
        return 4;
    }
    std::puts("PASS: ABI 3 C/C++ connector and one-shot terminal skill");
    return 0;
}
