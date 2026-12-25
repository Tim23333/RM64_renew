#include "rm64/classic/imd_reader.h"

#include <algorithm>
#include <cstring>
#include <limits>
#include <numeric>

namespace rm64::classic {
namespace {

constexpr std::size_t header_bytes = 8;
constexpr std::size_t tempo_bytes = 12;
constexpr std::size_t note_header_bytes = 6;
constexpr std::size_t note_bytes = 11;

std::uint64_t little_endian(const std::vector<std::uint8_t>& bytes, std::size_t position, std::size_t size) {
    std::uint64_t value = 0;
    for (std::size_t index = 0; index < size; ++index) {
        value |= static_cast<std::uint64_t>(bytes[position + index]) << (8 * index);
    }
    return value;
}

ChartTime time_us(const std::vector<std::uint8_t>& bytes, std::size_t position) {
    return static_cast<ChartTime>(little_endian(bytes, position, 4)) * 1000;
}

double tempo_bpm(const std::vector<std::uint8_t>& bytes, std::size_t position) {
    const auto bits = little_endian(bytes, position, 8);
    static_assert(sizeof(double) == sizeof(bits) && std::numeric_limits<double>::is_iec559);
    double bpm;
    std::memcpy(&bpm, &bits, sizeof(bpm));
    return bpm;
}

std::int32_t signed_param(const std::vector<std::uint8_t>& bytes, std::size_t position) {
    const auto bits = little_endian(bytes, position, 4);
    return static_cast<std::int32_t>(static_cast<std::int64_t>(bits) - static_cast<std::int64_t>((bits >> 31) << 32));
}

} // namespace

class ImdReader {
public:
    static ImdResult read(const std::vector<std::uint8_t>& bytes, ChartSelection selection) {
        if (selection.keys < 4 || selection.keys > 6 ||
            selection.difficulty < Difficulty::easy || selection.difficulty > Difficulty::special) {
            return ImdError{ImdErrorCode::invalid_selection, 0};
        }
        if (bytes.size() < header_bytes) {
            return ImdError{ImdErrorCode::short_header, bytes.size()};
        }
        const auto tempo_count = little_endian(bytes, 4, 4);
        if (tempo_count > (bytes.size() - header_bytes) / tempo_bytes) {
            return ImdError{ImdErrorCode::short_tempo_table, 4};
        }
        const auto marker = header_bytes + static_cast<std::size_t>(tempo_count) * tempo_bytes;
        if (bytes.size() - marker < note_header_bytes || little_endian(bytes, marker, 2) != 0x0303) {
            return ImdError{ImdErrorCode::invalid_note_marker, marker};
        }
        const auto count = little_endian(bytes, marker + 2, 4);
        const auto remaining = bytes.size() - marker - note_header_bytes;
        // 0x260360..0x26045C reads the declared count. The original file can have a suffix.
        if (count > remaining / note_bytes) {
            return ImdError{ImdErrorCode::note_count_mismatch, marker + 2};
        }

        std::vector<TempoPoint> tempos;
        tempos.reserve(static_cast<std::size_t>(tempo_count));
        for (auto position = header_bytes; position < marker; position += tempo_bytes) {
            const TempoPoint tempo{time_us(bytes, position), tempo_bpm(bytes, position + 4)};
            // Some library files encode +infinity and append out-of-order tempo rows.
            if (!(tempo.bpm > 0.0)) {
                return ImdError{ImdErrorCode::invalid_tempo, position};
            }
            tempos.push_back(tempo);
        }

        std::vector<ChartNote> notes;
        notes.reserve(static_cast<std::size_t>(count));
        for (NoteId id = 0; id < count; ++id) {
            const auto offset = marker + note_header_bytes + static_cast<std::size_t>(id) * note_bytes;
            auto note = decode_note(bytes, id, offset, selection.keys, count);
            if (const auto* error = std::get_if<ImdError>(&note)) {
                return *error;
            }
            notes.push_back(std::get<ChartNote>(note));
        }
        for (const auto& note : notes) {
            if (note.next && notes[*note.next].previous != note.id) {
                return ImdError{ImdErrorCode::invalid_link, note.source_offset};
            }
            if (note.previous && notes[*note.previous].next != note.id) {
                return ImdError{ImdErrorCode::invalid_link, note.source_offset};
            }
        }

        std::vector<NoteId> order(notes.size());
        std::iota(order.begin(), order.end(), NoteId{0});
        std::stable_sort(order.begin(), order.end(), [&notes](NoteId left, NoteId right) {
            return notes[left].time_us < notes[right].time_us;
        });
        return ChartData(selection, time_us(bytes, 0), bytes, std::move(tempos), std::move(notes), std::move(order));
    }

private:
    static std::variant<ChartNote, ImdError> decode_note(const std::vector<std::uint8_t>& bytes, NoteId id,
                                                       std::size_t offset, int keys, std::uint64_t count) {
        const auto flag = static_cast<std::uint16_t>(little_endian(bytes, offset, 2));
        const auto type = flag & 0x1f;
        ChainPosition chain;
        switch (flag & ~0x1f) {
        case 0: chain = ChainPosition::single; break;
        case 0x20: chain = ChainPosition::middle; break;
        case 0x60: chain = ChainPosition::head; break;
        case 0xa0: chain = ChainPosition::tail; break;
        default: return ImdError{ImdErrorCode::unsupported_note_flag, offset};
        }
        if (type > 2 || (type == 0 && chain != ChainPosition::single)) {
            return ImdError{ImdErrorCode::unsupported_note_flag, offset};
        }
        const auto kind = static_cast<NoteKind>(type);
        const int lane = bytes[offset + 6];
        if (lane >= keys) {
            return ImdError{ImdErrorCode::invalid_lane, offset + 6};
        }
        const auto param = signed_param(bytes, offset + 7);
        if (kind == NoteKind::hold && param < 0) {
            return ImdError{ImdErrorCode::invalid_hold_duration, offset + 7};
        }
        if (kind == NoteKind::slide && (param < -lane || param >= keys - lane)) {
            return ImdError{ImdErrorCode::invalid_slide_target, offset + 7};
        }

        std::optional<NoteId> previous;
        std::optional<NoteId> next;
        if (chain == ChainPosition::middle || chain == ChainPosition::tail) {
            if (id == 0) return ImdError{ImdErrorCode::invalid_link, offset};
            previous = id - 1;
        }
        if (chain == ChainPosition::head || chain == ChainPosition::middle) {
            if (static_cast<std::uint64_t>(id) + 1 == count) return ImdError{ImdErrorCode::invalid_link, offset};
            next = id + 1;
        }
        return ChartNote{id, offset, flag, kind, chain, time_us(bytes, offset + 2), lane, param, previous, next};
    }
};

ImdResult readImd(const std::vector<std::uint8_t>& bytes, ChartSelection selection) {
    return ImdReader::read(bytes, selection);
}

ChartData ChartData::mirrored() const {
    auto result = *this;
    for (auto& note : result.notes_) {
        note.lane = selection_.keys - 1 - note.lane;
        if (note.kind == NoteKind::slide) {
            note.param = -note.param;
        }
    }
    return result;
}

} // namespace rm64::classic
