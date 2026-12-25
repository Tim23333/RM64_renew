#include "rm64/classic/imd_reader.h"
#include "rm64/classic/judgement.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <iostream>
#include <stdexcept>

namespace {

using namespace rm64::classic;
using Bytes = std::vector<std::uint8_t>;
constexpr ChartSelection selection{4, Difficulty::easy};
constexpr std::size_t first_note = 26;

void expect(bool condition, const char* message) {
    if (!condition) throw std::runtime_error(message);
}

void write(Bytes& bytes, std::size_t offset, std::uint64_t bits, std::size_t count) {
    for (std::size_t i = 0; i < count; ++i) bytes[offset + i] = static_cast<std::uint8_t>(bits >> (i * 8));
}

Bytes fixture() {
    Bytes bytes(first_note + 4 * 11);
    write(bytes, 0, 3000, 4);
    bytes[4] = 1;
    write(bytes, 12, 0x405e000000000000, 8); // 120 BPM
    bytes[20] = bytes[21] = 3;
    bytes[22] = 4;
    const std::array<std::array<int, 4>, 4> rows{{
        {0x62, 1200, 1, 300}, {0x21, 1500, 1, 1}, {0xa2, 1500, 2, 400}, {0, 950, 0, 0},
    }};
    for (std::size_t id = 0; id < rows.size(); ++id) {
        const auto at = first_note + id * 11;
        write(bytes, at, rows[id][0], 2);
        write(bytes, at + 2, rows[id][1], 4);
        write(bytes, at + 6, rows[id][2], 1);
        write(bytes, at + 7, rows[id][3], 4);
    }
    return bytes;
}

void bad(const Bytes& bytes, ImdErrorCode code, std::size_t at, ChartSelection selected = selection) {
    const auto result = readImd(bytes, selected);
    const auto* error = std::get_if<ImdError>(&result);
    expect(error && error->code == code && error->byte_offset == at, "unexpected malformed IMD error");
}

void check() {
    const auto bytes = fixture();
    const auto chart = std::get<ChartData>(readImd(bytes, selection));
    expect(chart.duration_us() == 3000000 && chart.tempos().at(0).bpm == 120, "duration or tempo");
    expect(chart.source_bytes() == bytes, "source bytes");
    expect(chart.time_order() == std::vector<NoteId>({3, 0, 1, 2}), "stable chronological order");
    const auto& notes = chart.notes();
    expect(notes[0].id == 0 && notes[0].hold_duration_us() == 300000 && notes[0].next == 1, "hold head");
    expect(notes[1].previous == 0 && notes[1].next == 2 && notes[1].slide_target() == 2, "slide middle");
    expect(notes[2].previous == 1 && !notes[2].next, "hold tail");
    const auto mirrored = chart.mirrored();
    expect(mirrored.source_bytes() == bytes && mirrored.notes()[1].param == -1 &&
           mirrored.notes()[1].lane == 2 && mirrored.notes()[1].slide_target() == 1 &&
           mirrored.notes()[1].next == 2 && mirrored.mirrored().notes()[1].lane == 1, "mirrored chain");

    auto legacy = bytes;
    legacy[first_note + 22] = 0xa3;
    legacy[first_note + 33] = 0x03;
    write(legacy, first_note + 33 + 7, 112, 4);
    const auto composite = std::get<ChartData>(readImd(legacy, selection));
    expect(composite.notes()[2].flag == 0xa3 && composite.notes()[2].hold_duration_us() == 400000 &&
           composite.notes()[3].flag == 3 && composite.notes()[3].hold_duration_us() == 112000 &&
           composite.mirrored().notes()[3].param == 112, "legacy composite Hold duration and flag");
    write(legacy, first_note + 33 + 7, 0xffffffff, 4);
    bad(legacy, ImdErrorCode::invalid_hold_duration, first_note + 33 + 7);
    legacy[first_note + 22] = 0xa0;
    bad(legacy, ImdErrorCode::unsupported_note_flag, first_note + 22);
    auto late = bytes;
    write(late, 0, 12000, 4);
    const auto one_tempo = std::get<ChartData>(readImd(late, selection));
    expect(classic_hold_step(one_tempo, 10000000) == 125000 &&
           classic_hold_step(one_tempo, 10001000) == 0, "last tempo extension is bounded");

    auto interleaved = bytes;
    std::rotate(interleaved.begin() + first_note + 11, interleaved.end() - 11, interleaved.end());
    write(interleaved, first_note + 11 + 2, 1300, 4);
    for (const auto duration : {270, 298, 300, 301, 330}) {
        write(interleaved, first_note + 7, duration, 4);
        const auto parsed = std::get<ChartData>(readImd(interleaved, selection));
        const auto& row = parsed.notes();
        expect(parsed.source_bytes() == interleaved && row[0].next == 2 && row[2].previous == 0 &&
               !row[1].previous && !row[1].next && row[2].next == 3 && row[3].previous == 2 &&
               row[0].param == duration && row[2].source_offset == first_note + 22,
               "interleaved tap preserves record identity and duration");
    }
    write(interleaved, first_note + 7, 331, 4);
    bad(interleaved, ImdErrorCode::invalid_link, first_note);
    write(interleaved, first_note + 7, 300, 4);
    interleaved[first_note + 22 + 6] = 0;
    bad(interleaved, ImdErrorCode::invalid_link, first_note);
    auto reversed = bytes;
    std::swap_ranges(reversed.begin() + first_note + 11, reversed.begin() + first_note + 22,
                     reversed.begin() + first_note + 22);
    reversed[first_note] = 0;
    reversed[first_note + 22] = 0x61;
    const auto reverse_chart = std::get<ChartData>(readImd(reversed, selection));
    expect(reverse_chart.notes()[2].next == 1 && reverse_chart.notes()[1].previous == 2 &&
           reverse_chart.time_order() == chart.time_order(), "same tick head resolves without reordering");
    auto ambiguous = bytes;
    ambiguous[first_note + 11] = 0x62;
    write(ambiguous, first_note + 11 + 2, 1200, 4);
    write(ambiguous, first_note + 11 + 7, 301, 4);
    ambiguous[first_note + 22 + 6] = 1;
    write(ambiguous, first_note + 22 + 2, 1502, 4);
    ambiguous[first_note + 33] = 0xa2;
    ambiguous[first_note + 33 + 6] = 1;
    write(ambiguous, first_note + 33 + 2, 1503, 4);
    bad(ambiguous, ImdErrorCode::invalid_link, first_note);

    bad(bytes, ImdErrorCode::invalid_selection, 0, {7, Difficulty::easy});
    bad(bytes, ImdErrorCode::invalid_selection, 0, {4, static_cast<Difficulty>(5)});
    for (int keys : {4, 5, 6}) {
        for (auto difficulty : {Difficulty::easy, Difficulty::normal, Difficulty::hard,
                                Difficulty::maximum, Difficulty::special}) {
            const auto slot = std::get<ChartData>(readImd(bytes, {keys, difficulty}));
            expect(slot.selection().keys == keys && slot.selection().difficulty == difficulty &&
                   slot.time_order() == chart.time_order(), "fifteen classic slots preserve authored IMD geometry");
        }
    }
    bad({}, ImdErrorCode::short_header, 0);
    auto broken = bytes;
    write(broken, 4, 0xffffffff, 4);
    bad(broken, ImdErrorCode::short_tempo_table, 4);
    broken = bytes;
    broken[20] = 0;
    bad(broken, ImdErrorCode::invalid_note_marker, 20);
    broken = bytes;
    broken.pop_back();
    bad(broken, ImdErrorCode::note_count_mismatch, 22);
    auto with_suffix = bytes;
    with_suffix.resize(bytes.size() + 11);
    const auto declared = std::get<ChartData>(readImd(with_suffix, selection));
    expect(declared.notes().size() == 4 && declared.source_bytes() == with_suffix, "declared note count");

    auto extra_tempos = bytes;
    extra_tempos.insert(extra_tempos.begin() + 20, 36, 0);
    extra_tempos[4] = 4;
    write(extra_tempos, 20, 2000, 4);
    write(extra_tempos, 24, 0x7ff0000000000000, 8); // +infinity
    write(extra_tempos, 32, 2500, 4);
    write(extra_tempos, 36, 0x406e000000000000, 8); // 240 BPM
    write(extra_tempos, 48, 0x405e000000000000, 8); // tick zero at the end
    const auto tempo_chart = std::get<ChartData>(readImd(extra_tempos, selection));
    expect(std::isinf(tempo_chart.tempos()[1].bpm) && tempo_chart.tempos().back().time_us == 0,
           "tempo payload/order");
    expect(classic_hold_step(tempo_chart, 1500000) == 125000 &&
           classic_hold_step(tempo_chart, 2200000) == 0 && classic_hold_step(tempo_chart, 2600000) == 0,
           "original tempo search and zero quarter");
    broken = bytes;
    write(broken, 12, 0x7ff8000000000000, 8);
    bad(broken, ImdErrorCode::invalid_tempo, 8);
    broken = bytes;
    broken[first_note + 1] = 1;
    bad(broken, ImdErrorCode::unsupported_note_flag, first_note);
    broken = bytes;
    broken[first_note + 6] = 4;
    bad(broken, ImdErrorCode::invalid_lane, first_note + 6);
    broken = bytes;
    write(broken, first_note + 7, 0x80000000, 4);
    bad(broken, ImdErrorCode::invalid_hold_duration, first_note + 7);
    broken = bytes;
    write(broken, first_note + 11 + 7, 0x80000000, 4);
    bad(broken, ImdErrorCode::invalid_slide_target, first_note + 11 + 7);
    broken = bytes;
    broken[first_note + 11] = 0x61;
    bad(broken, ImdErrorCode::invalid_link, first_note);
}

} // namespace

int main() {
    try {
        check();
    } catch (const std::runtime_error& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
    std::cout << "PASS_K02_B_IMD_READER\n";
}
