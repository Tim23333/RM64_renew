#include "rm64/classic/imd_reader.h"

#include <cstring>
#include <fstream>
#include <iostream>
#include <iterator>
#include <string_view>

int main(int argc, char** argv) {
    using namespace rm64::classic;
    if (argc != 5 || std::string_view(argv[2]).size() != 1 || std::string_view(argv[3]).size() != 1 ||
        (std::string_view(argv[4]) != "0" && std::string_view(argv[4]) != "1")) {
        std::cerr << "usage: imd_probe FILE KEYS DIFFICULTY MIRROR\n";
        return 2;
    }
    std::ifstream file(argv[1], std::ios::binary);
    if (!file) {
        std::cerr << "cannot open IMD input\n";
        return 2;
    }
    const std::vector<std::uint8_t> bytes((std::istreambuf_iterator<char>(file)), {});
    auto chart = readImd(bytes, {argv[2][0] - '0', static_cast<Difficulty>(argv[3][0] - '0')});
    if (const auto* error = std::get_if<ImdError>(&chart)) {
        std::cerr << "IMD error " << static_cast<int>(error->code) << " at byte " << error->byte_offset << '\n';
        return 1;
    }
    auto& parsed = std::get<ChartData>(chart);
    if (std::string_view(argv[4]) == "1") parsed = parsed.mirrored();

    std::cout << "C\t" << parsed.selection().keys << '\t' << static_cast<int>(parsed.selection().difficulty)
              << '\t' << parsed.duration_us() << '\n';
    for (const auto& tempo : parsed.tempos()) {
        std::uint64_t bits;
        std::memcpy(&bits, &tempo.bpm, sizeof(bits));
        std::cout << "T\t" << tempo.time_us << '\t' << bits << '\n';
    }
    for (const auto& note : parsed.notes()) {
        std::cout << "N\t" << note.id << '\t' << note.source_offset << '\t' << note.flag
                  << '\t' << static_cast<int>(note.kind) << '\t' << static_cast<int>(note.chain)
                  << '\t' << note.time_us << '\t' << note.lane << '\t' << note.param
                  << '\t' << note.hold_duration_us() << '\t' << note.slide_target()
                  << '\t' << (note.previous ? static_cast<std::int64_t>(*note.previous) : -1)
                  << '\t' << (note.next ? static_cast<std::int64_t>(*note.next) : -1) << '\n';
    }
}
