#include "rm64/classic/imd_reader.h"
#include "rm64/classic/play_session.h"

#include <fstream>
#include <iostream>
#include <iterator>
#include <stdexcept>
#include <string>
#include <string_view>

namespace {

using namespace rm64::classic;

template<typename T>
std::int64_t display(const std::optional<T>& item) {
    return item ? static_cast<std::int64_t>(*item) : -1;
}

int run_windows(int primary_bonus_ms = 0) {
    ChartTime note, observed;
    while (std::cin >> note >> observed) {
        const auto result = classify_classic_window(note, observed, primary_bonus_ms);
        std::cout << result.raw << ' ' << result.distance_ms << '\n';
    }
    return std::cin.eof() ? 0 : 2;
}

void print_events(PlaySession& session, bool adjusted = false) {
    for (const auto& event : session.take_events()) {
        const auto& item = event.raw;
        std::cout << "E " << item.note << ' ' << static_cast<int>(item.phase) << ' ' << item.primary.raw
                  << ' ' << item.secondary << ' ' << item.primary.distance_ms << ' ' << item.lane
                  << ' ' << item.carrier_flag << ' ' << item.stage_us << ' ' << display(item.contact)
                  << ' ' << display(item.reported_stamp_us) << ' ' << display(item.reported_ordinal)
                  << ' ' << item.segment;
        if (adjusted) {
            std::cout << ' ' << event.adjusted.grade << ' ' << event.adjusted.role_changed
                      << ' ' << event.adjusted.repaired << ' ' << event.adjusted.super_time;
        }
        std::cout << '\n';
    }
    std::cout << "Z\n";
}

void print_state(const PlaySession& session) {
    const auto& score = session.score();
    const auto& role = session.role_state();
    const auto& st = session.super_time();
    std::cout << "V " << session.quota() << ' ' << classic_max_score(session.quota()) << ' ' << score.score
              << ' ' << score.combo << ' ' << score.max_combo << ' ' << score.life << ' ' << score.max_life;
    for (const auto count : score.grades) std::cout << ' ' << count;
    std::cout << ' ' << role.miss_to_great << ' ' << role.grade_protection << ' ' << role.hold_repairs
              << ' ' << st.target << ' ' << st.charge << ' ' << st.remaining_us << ' ' << st.starts
              << ' ' << st.protections << '\n';
}

int run_role(RoleId id, bool full = false) {
    RoleRules rule(id);
    int raw, secondary;
    bool active, repair;
    while (std::cin >> raw >> secondary >> active >> repair) {
        if (repair && !rule.spend_hold_repair()) throw std::runtime_error("no repair available in probe");
        SuperTime st(SuperTimeMode::manual, 4);
        if (active) {
            st.observe(0, false);
            if (!st.request_manual()) throw std::runtime_error("probe ST did not start");
        }
        auto adjusted = rule.adjust(raw, secondary, st.active());
        st.apply_protection(raw, adjusted);
        const auto& s = rule.state();
        const auto shared_slot_30 = id == RoleId::dream_girl ? s.hold_repair_snapshot : rule.profile().revive_property;
        std::cout << adjusted.grade << ' ' << s.miss_to_great << ' ' << s.grade_protection << ' '
                  << s.hold_repairs << ' ' << shared_slot_30 << ' ' << s.miss_changes
                  << ' ' << s.great_changes << ' ' << adjusted.super_time;
        if (full) std::cout << ' ' << s.preventive_miss_to_great << ' ' << s.great_to_perfect;
        std::cout << '\n';
    }
    return std::cin.eof() ? 0 : 2;
}

int run_scoring(RoleId role) {
    Scoring score(RoleRules(role).profile());
    int grade;
    bool active;
    while (std::cin >> grade >> active) {
        score.commit(grade, active);
        const auto& s = score.state();
        std::cout << s.score << ' ' << s.combo << ' ' << s.max_combo << ' ' << s.life << ' '
                  << s.max_life << ' ' << s.heal_total << ' ' << s.damage_total << ' ' << s.grades[5] << '\n';
    }
    return std::cin.eof() ? 0 : 2;
}

int run_super_time(SuperTimeMode mode, std::uint32_t quota, int threshold, ChartTime duration) {
    SuperTime rule(mode, quota, threshold, duration);
    char action;
    while (std::cin >> action) {
        bool started = false;
        if (action == 'R') {
            int raw;
            bool protection;
            if (!(std::cin >> raw >> protection)) return 2;
            rule.observe(raw, protection);
        } else if (action == 'A') {
            ChartTime delta;
            if (!(std::cin >> delta)) return 2;
            rule.advance(delta);
        } else if (action == 'M') {
            started = rule.request_manual();
        } else if (action == 'T') {
            rule.try_automatic();
        } else {
            return 2;
        }
        const auto& s = rule.state();
        std::cout << s.target << ' ' << s.charge << ' ' << s.remaining_us << ' ' << s.starts << ' '
                  << s.protections << ' ' << rule.ready() << ' ' << started << '\n';
    }
    return std::cin.eof() ? 0 : 2;
}

void run_session(const char* path, int keys, ChartTime offset, RoundRules rules) {
    std::ifstream file(path, std::ios::binary);
    if (!file) throw std::runtime_error("cannot open IMD fixture");
    const std::vector<std::uint8_t> bytes((std::istreambuf_iterator<char>(file)), {});
    auto parsed = readImd(bytes, {keys, Difficulty::easy});
    if (const auto* error = std::get_if<ImdError>(&parsed)) {
        throw std::runtime_error("IMD fixture rejected at " + std::to_string(error->byte_offset));
    }
    PlaySession session(std::get<ChartData>(std::move(parsed)), offset, rules);
    char command;
    while (std::cin >> command) {
        switch (command) {
        case 'A': {
            ChartTime stage;
            if (!(std::cin >> stage) || !session.advance(stage)) throw std::runtime_error("invalid Stage sample");
            break;
        }
        case 'I': {
            int action;
            ContactEdge edge;
            if (!(std::cin >> action >> edge.id >> edge.lane >> edge.stamp_us) || action < 0 || action > 3) {
                throw std::runtime_error("invalid input edge");
            }
            edge.action = static_cast<ContactAction>(action);
            if (!session.submit_input(edge)) throw std::runtime_error("input edge rejected");
            break;
        }
        case 'P': print_events(session); break;
        case 'D': print_events(session, true); break;
        case 'V': print_state(session); break;
        case 'S': {
            NoteId id;
            if (!(std::cin >> id)) throw std::runtime_error("missing note ID");
            std::cout << "S " << id << ' ' << static_cast<int>(session.note_state(id)) << '\n';
            break;
        }
        case 'C': {
            ContactId id;
            if (!(std::cin >> id)) throw std::runtime_error("missing contact ID");
            const auto item = session.contact(id);
            std::cout << "C " << id << ' ' << (item ? display(item->matched) : -1) << ' '
                      << (item ? display(item->working) : -1) << ' ' << (item ? item->segment : 0)
                      << ' ' << (item ? item->lane : -1) << '\n';
            break;
        }
        default: throw std::runtime_error("unknown probe command");
        }
    }
}

} // namespace

int main(int argc, char** argv) {
    try {
        if (argc == 2 && std::string_view(argv[1]) == "windows") return run_windows();
        if (argc == 3 && std::string_view(argv[1]) == "role-windows") {
            return run_windows(RoleRules(static_cast<RoleId>(std::stoi(argv[2]))).profile().primary_bonus_ms());
        }
        if (argc == 3 && std::string_view(argv[1]) == "maximum") {
            std::cout << classic_max_score(std::stoul(argv[2])) << '\n';
            return 0;
        }
        if (argc == 3 && std::string_view(argv[1]) == "role") return run_role(static_cast<RoleId>(std::stoi(argv[2])));
        if (argc == 3 && std::string_view(argv[1]) == "role-full")
            return run_role(static_cast<RoleId>(std::stoi(argv[2])), true);
        if (argc == 3 && std::string_view(argv[1]) == "role-profile") {
            const auto& definition = classic_role_definition(static_cast<RoleId>(std::stoi(argv[2])));
            std::cout << definition.level;
            for (const auto& skill : definition.skills) {
                if (skill.id) std::cout << ' ' << skill.id << ' ' << skill.value;
            }
            std::cout << '\n';
            return 0;
        }
        if (argc == 3 && std::string_view(argv[1]) == "score") return run_scoring(static_cast<RoleId>(std::stoi(argv[2])));
        if (argc == 6 && std::string_view(argv[1]) == "st") {
            return run_super_time(static_cast<SuperTimeMode>(std::stoi(argv[2])), std::stoul(argv[3]),
                                  std::stoi(argv[4]), std::stoll(argv[5]));
        }
        if (argc != 4 && argc != 6) {
            throw std::runtime_error("usage: judgement_probe IMD KEYS HOLD_OFFSET_US [ROLE ST_MODE]");
        }
        RoundRules rules;
        if (argc == 6) rules = {static_cast<RoleId>(std::stoi(argv[4])), static_cast<SuperTimeMode>(std::stoi(argv[5]))};
        run_session(argv[1], std::stoi(argv[2]), std::stoll(argv[3]), rules);
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 2;
    }
}
