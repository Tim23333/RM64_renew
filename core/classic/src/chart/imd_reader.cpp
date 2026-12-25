#include "rm64/classic/imd_reader.h"

#include <algorithm>
#include <cstring>
#include <limits>
#include <map>
#include <numeric>

namespace rm64::classic {
namespace {

constexpr std::size_t header_bytes = 8;
constexpr std::size_t tempo_bytes = 12;
constexpr std::size_t note_header_bytes = 6;
constexpr std::size_t note_bytes = 11;

std::uint64_t little_endian(const std::uint8_t* bytes, std::size_t position, std::size_t size) {
    std::uint64_t value = 0;
    for (std::size_t index = 0; index < size; ++index) {
        value |= static_cast<std::uint64_t>(bytes[position + index]) << (8 * index);
    }
    return value;
}

ChartTime time_us(const std::uint8_t* bytes, std::size_t position) {
    return static_cast<ChartTime>(little_endian(bytes, position, 4)) * 1000;
}

double tempo_bpm(const std::uint8_t* bytes, std::size_t position) {
    const auto bits = little_endian(bytes, position, 8);
    static_assert(sizeof(double) == sizeof(bits) && std::numeric_limits<double>::is_iec559);
    double bpm;
    std::memcpy(&bpm, &bits, sizeof(bpm));
    return bpm;
}

std::int32_t signed_param(const std::uint8_t* bytes, std::size_t position) {
    const auto bits = little_endian(bytes, position, 4);
    return static_cast<std::int32_t>(static_cast<std::int64_t>(bits) - static_cast<std::int64_t>((bits >> 31) << 32));
}

// Most IMDs store each gesture contiguously. Keep those links even when the
// author's timing differs from the literal end of a Hold.
std::optional<std::size_t> link_in_file_order(std::vector<ChartNote>& notes) {
    std::optional<NoteId> pending;
    for (auto& note : notes) {
        const bool continuation = note.chain == ChainPosition::middle || note.chain == ChainPosition::tail;
        if (continuation != pending.has_value()) {
            return pending ? notes[*pending].source_offset : note.source_offset;
        }
        if (pending) {
            notes[*pending].next = note.id;
            note.previous = pending;
            pending.reset();
        }
        if (note.chain == ChainPosition::head || note.chain == ChainPosition::middle) pending = note.id;
    }
    if (pending) return notes[*pending].source_offset;
    return std::nullopt;
}

// Interleaved files can put another gesture or a tap between two members.
// Only reached members expose an endpoint, so a cycle cannot be formed.
bool link_interleaved(std::vector<ChartNote>& notes, const std::vector<NoteId>& order) {
    constexpr ChartTime hold_slack_us = 30000;
    using Endpoint = std::pair<int, ChartTime>;
    std::map<Endpoint, NoteId> open;
    auto add = [&](const ChartNote& note) {
        const int lane = note.kind == NoteKind::slide ? note.slide_target() : note.lane;
        return open.emplace(Endpoint{lane, note.time_us + note.hold_duration_us()}, note.id).second;
    };
    for (std::size_t first = 0; first < order.size();) {
        // Same-tick tails may be written before their Slide heads.
        auto end = first;
        while (end < order.size() && notes[order[end]].time_us == notes[order[first]].time_us) {
            auto& note = notes[order[end++]];
            note.previous.reset();
            note.next.reset();
            if (note.chain == ChainPosition::head && !add(note)) return false;
        }
        for (auto i = first; i < end; ++i) {
            auto& note = notes[order[i]];
            if (note.chain == ChainPosition::single || note.chain == ChainPosition::head) continue;
            auto match = open.find({note.lane, note.time_us});
            if (match == open.end()) {
                // Legacy Hold durations can differ from the authored turn by up to 30 ms.
                const auto limit = open.upper_bound({note.lane, note.time_us + hold_slack_us});
                for (auto it = open.lower_bound({note.lane, note.time_us - hold_slack_us}); it != limit; ++it) {
                    if (notes[it->second].kind != NoteKind::hold) continue;
                    if (match != open.end()) return false;
                    match = it;
                }
                if (match == open.end()) return false;
            }
            note.previous = match->second;
            notes[match->second].next = note.id;
            open.erase(match);
            if (note.chain == ChainPosition::middle && !add(note)) return false;
        }
        first = end;
    }
    return open.empty();
}

std::variant<ChartNote, ImdError> decode_note(const std::uint8_t* bytes, NoteId id,
                                             std::size_t offset, int keys) {
    const auto flag = static_cast<std::uint16_t>(little_endian(bytes, offset, 2));
    // The legacy quota and Hold paths test bit 1 before bit 0. Preserve
    // the original composite flag in the ABI, but interpret its duration.
    const auto type = (flag == 0x03 || flag == 0xa3) ? 2 : flag & 0x1f;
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

    return ChartNote{id, offset, flag, kind, chain, time_us(bytes, offset + 2), lane, param, {}, {}};
}

} // namespace

std::optional<ImdError> ImdNoteScan::update(const std::uint8_t* records, std::size_t size, int keys) {
    if (keys < 4 || keys > 6) return ImdError{ImdErrorCode::invalid_selection, 0};
    if ((!records && size) || size % note_bytes != 0) return ImdError{ImdErrorCode::note_count_mismatch, 0};
    for (std::size_t offset = 0; offset < size; offset += note_bytes) {
        const auto note = decode_note(records, static_cast<NoteId>(offset / note_bytes), offset, keys);
        if (const auto* error = std::get_if<ImdError>(&note)) return *error;
        switch (std::get<ChartNote>(note).chain) {
        case ChainPosition::head: ++heads; break;
        case ChainPosition::tail: ++tails; break;
        case ChainPosition::middle: has_middle = true; break;
        case ChainPosition::single: break;
        }
    }
    return std::nullopt;
}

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
        const auto tempo_count = little_endian(bytes.data(), 4, 4);
        if (tempo_count > (bytes.size() - header_bytes) / tempo_bytes) {
            return ImdError{ImdErrorCode::short_tempo_table, 4};
        }
        const auto marker = header_bytes + static_cast<std::size_t>(tempo_count) * tempo_bytes;
        if (bytes.size() - marker < note_header_bytes || little_endian(bytes.data(), marker, 2) != 0x0303) {
            return ImdError{ImdErrorCode::invalid_note_marker, marker};
        }
        const auto count = little_endian(bytes.data(), marker + 2, 4);
        const auto remaining = bytes.size() - marker - note_header_bytes;
        // 0x260360..0x26045C reads the declared count. The original file can have a suffix.
        if (count > remaining / note_bytes) {
            return ImdError{ImdErrorCode::note_count_mismatch, marker + 2};
        }

        std::vector<TempoPoint> tempos;
        tempos.reserve(static_cast<std::size_t>(tempo_count));
        for (auto position = header_bytes; position < marker; position += tempo_bytes) {
            const TempoPoint tempo{time_us(bytes.data(), position), tempo_bpm(bytes.data(), position + 4)};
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
            auto note = decode_note(bytes.data(), id, offset, selection.keys);
            if (const auto* error = std::get_if<ImdError>(&note)) {
                return *error;
            }
            notes.push_back(std::get<ChartNote>(note));
        }
        std::vector<NoteId> order(notes.size());
        std::iota(order.begin(), order.end(), NoteId{0});
        std::stable_sort(order.begin(), order.end(), [&notes](NoteId left, NoteId right) {
            return notes[left].time_us < notes[right].time_us;
        });
        if (auto error = link_in_file_order(notes); error && !link_interleaved(notes, order)) {
            return ImdError{ImdErrorCode::invalid_link, *error};
        }
        return ChartData(selection, time_us(bytes.data(), 0), bytes, std::move(tempos), std::move(notes), std::move(order));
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
