#include "rm64/classic/result.h"
#include "rm64/classic_session_abi.h"

#include <cstring>
#include <fstream>
#include <iostream>
#include <iterator>
#include <memory>
#include <stdexcept>
#include <string>
#include <string_view>
#include <vector>

namespace {

std::uint32_t bits(float value) {
    std::uint32_t result;
    std::memcpy(&result, &value, sizeof(result));
    return result;
}

void check(rm64_classic_status status, const char* operation) {
    if (status != RM64_CLASSIC_OK) throw std::runtime_error(std::string(operation) + ": " + std::to_string(status));
}

void compare_arithmetic(std::string_view mode) {
    if (mode == "rating") {
        std::int64_t score, maximum;
        while (std::cin >> score >> maximum) std::cout << rm64::classic::classic_rating(score, maximum) << '\n';
        return;
    }
    std::uint32_t quota;
    std::size_t rows;
    while (std::cin >> quota >> rows) {
        rm64::classic::ScoreState score{};
        for (auto& count : score.grades) {
            if (!(std::cin >> count)) throw std::runtime_error("missing grade count");
        }
        const auto result = rm64::classic::summarize_result(score, quota, rows);
        std::cout << bits(result.accuracy) << ' ' << result.quality << '\n';
    }
}

void round(const char* chart, std::uint32_t keys, std::uint32_t role, std::string_view mode) {
    std::ifstream file(chart, std::ios::binary);
    if (!file) throw std::runtime_error("cannot open chart");
    const std::vector<std::uint8_t> bytes((std::istreambuf_iterator<char>(file)), {});
    const auto media_clock = mode == "media-clock";
    const rm64_classic_round_config config{1, 0, keys, RM64_CLASSIC_EASY, role, RM64_CLASSIC_ST_MANUAL, 0,
        media_clock ? 1u : 0u};
    rm64_classic_session* handle = nullptr;
    check(rm64_classic_prepare(&config, bytes.data(), bytes.size(), &handle, nullptr), "prepare");
    const std::unique_ptr<rm64_classic_session, decltype(&rm64_classic_close)> owner(handle, &rm64_classic_close);
    rm64_classic_snapshot snapshot{};
    check(rm64_classic_get_snapshot(handle, &snapshot), "snapshot");
    const auto context = snapshot.context;
    if (media_clock) {
        constexpr std::int64_t host = 875123000;
        const auto print_clock = [&] {
            check(rm64_classic_get_snapshot(handle, &snapshot), "read media clock");
            std::cout << snapshot.context.round_id << ' ' << snapshot.context.timeline_generation << ' '
                      << snapshot.host_us << ' ' << snapshot.chart_us << ' ' << snapshot.phase << ' '
                      << snapshot.rate << '\n';
        };
        print_clock();
        check(rm64_classic_start(handle, context, host), "start");
        print_clock();
        check(rm64_classic_advance(handle, context, host + 400000), "advance 1x");
        print_clock();
        check(rm64_classic_set_rate(handle, context, host + 400000, RM64_CLASSIC_RATE_DOUBLE), "set 2x");
        print_clock();
        check(rm64_classic_advance(handle, context, host + 800000), "advance 2x");
        print_clock();
        check(rm64_classic_pause(handle, context, host + 800000), "pause");
        print_clock();
        check(rm64_classic_begin_reverse(handle, context, host + 1100000, RM64_CLASSIC_RATE_HALF), "begin reverse");
        print_clock();
        check(rm64_classic_advance(handle, context, host + 1500000), "advance reverse");
        print_clock();
        check(rm64_classic_end_reverse(handle, context, host + 1500000), "end reverse");
        print_clock();
        const auto new_context = snapshot.context;
        check(rm64_classic_resume(handle, new_context, host + 1800000), "resume");
        print_clock();
        check(rm64_classic_advance(handle, new_context, host + 1850000), "advance resumed");
        print_clock();
        check(rm64_classic_quit(handle, new_context), "quit");
        print_clock();
        return;
    }
    if (mode == "end") {
        std::cout << snapshot.final_note_end_us << '\n';
        return;
    }
    const bool host_round = mode == "host-round";
    if (!host_round) check(rm64_classic_start(handle, context, 0), "start");
    char command;
    while (std::cin >> command) {
        if (command == 'S') {
            std::int64_t host_us;
            if (!(std::cin >> host_us)) throw std::runtime_error("missing clock");
            check(rm64_classic_start(handle, context, host_us), "start");
        } else if (command == 'A') {
            std::int64_t at;
            if (!(std::cin >> at)) throw std::runtime_error("missing clock");
            check(rm64_classic_advance(handle, context, at), "advance");
        } else if (command == 'I') {
            rm64_classic_input input{};
            if (!(std::cin >> input.action >> input.contact_id >> input.lane >> input.host_us)) {
                throw std::runtime_error("missing input fields");
            }
            check(rm64_classic_submit_inputs(handle, context, &input, 1), "input");
        } else if (command == 'F') {
            check(rm64_classic_acknowledge_full_combo(handle, context), "full combo acknowledgement");
        } else {
            throw std::runtime_error("unknown probe command");
        }
    }
    rm64_classic_result result{};
    check(rm64_classic_get_result(handle, &result), "result");
    check(rm64_classic_get_snapshot(handle, &snapshot), "final snapshot");
    if (host_round) {
        rm64_classic_event events[64];
        rm64_classic_event_page page{};
        do {
            check(rm64_classic_read_events(handle, context, page.next_cursor, events, 64, &page), "events");
            for (std::uint32_t i = 0; i < page.written; ++i) {
                const auto& e = events[i];
                std::cout << "E " << e.sequence << ' ' << e.chart_us << ' ' << e.source_stamp_us << ' ' << e.note_id
                          << ' ' << e.carrier_flag << ' ' << e.source_ordinal << ' ' << e.phase << ' ' << e.raw_grade
                          << ' ' << e.secondary_grade << ' ' << e.final_grade << ' ' << e.raw_distance_ms << ' ' << e.lane
                          << ' ' << e.contact_id << ' ' << e.segment << ' ' << e.flags << '\n';
            }
        } while (page.next_cursor < page.latest_event);
        std::cout << "R ";
    }
    const auto& stats = result.final.stats;
    std::cout << result.context.round_id << ' ' << result.context.timeline_generation << ' ' << result.chart_us << ' '
              << result.keys << ' ' << result.role_id << ' ' << result.outcome << ' ' << result.eligible_for_local_record
              << ' ' << stats.score << ' ' << stats.maximum_score << ' ' << stats.quota << ' ' << stats.max_combo;
    for (const auto count : stats.grades) std::cout << ' ' << count;
    std::cout << ' ' << bits(result.final.accuracy) << ' ' << result.final.quality << ' ' << result.final.rating
              << ' ' << snapshot.ending << ' ' << snapshot.latest_event << '\n';
}

} // namespace

int main(int argc, char** argv) {
    try {
        const std::string_view mode = argc > 1 ? argv[1] : "";
        if (argc == 2 && (mode == "rating" || mode == "summary")) {
            compare_arithmetic(mode);
        } else if (argc == 5 && (mode == "round" || mode == "host-round" || mode == "end" || mode == "media-clock")) {
            round(argv[2], std::stoul(argv[3]), std::stoul(argv[4]), mode);
        } else {
            throw std::runtime_error("usage: session_probe (rating | summary | (round | host-round | media-clock | end) IMD KEYS ROLE)");
        }
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
