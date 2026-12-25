#ifndef RM64_CLASSIC_CHART_DATA_H
#define RM64_CLASSIC_CHART_DATA_H

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <optional>
#include <utility>
#include <vector>

namespace rm64::classic {

using ChartTime = std::int64_t; // microseconds from the chart origin
using NoteId = std::uint32_t;  // original IMD record ordinal

enum class Difficulty { easy, normal, hard, maximum, special };
enum class NoteKind { tap, slide, hold };
enum class ChainPosition { single, head, middle, tail };

struct ChartSelection {
    int keys;
    Difficulty difficulty;
};

struct TempoPoint {
    ChartTime time_us;
    double bpm;
};

struct ChartNote {
    NoteId id;
    std::size_t source_offset;
    std::uint16_t flag;
    NoteKind kind;
    ChainPosition chain;
    ChartTime time_us;
    int lane;
    std::int32_t param;
    std::optional<NoteId> previous;
    std::optional<NoteId> next;

    [[nodiscard]] ChartTime hold_duration_us() const noexcept {
        return kind == NoteKind::hold ? static_cast<ChartTime>(param) * 1000 : 0;
    }
    [[nodiscard]] int slide_target() const noexcept {
        return kind == NoteKind::slide ? lane + param : -1;
    }
};

class ChartData final {
public:
    [[nodiscard]] ChartSelection selection() const noexcept { return selection_; }
    [[nodiscard]] ChartTime duration_us() const noexcept { return duration_us_; }
    [[nodiscard]] const std::vector<std::uint8_t>& source_bytes() const noexcept { return source_bytes_; }
    [[nodiscard]] const std::vector<TempoPoint>& tempos() const noexcept { return tempos_; }
    [[nodiscard]] bool tempos_ordered() const noexcept { return tempos_ordered_; }
    [[nodiscard]] const std::vector<ChartNote>& notes() const noexcept { return notes_; }
    // Scheduling uses time order. Link IDs always address the original file order.
    [[nodiscard]] const std::vector<NoteId>& time_order() const noexcept { return time_order_; }
    // Practice includes or excludes an entire gesture based on its first note.
    template<class Visitor>
    void visit_gestures(Visitor visit) const {
        for (const auto& root : notes_) {
            if (root.previous) continue;
            for (auto id = std::optional<NoteId>(root.id); id; id = notes_[*id].next) {
                visit(root.time_us, notes_[*id]);
            }
        }
    }
    [[nodiscard]] ChartData mirrored() const;

private:
    friend class ImdReader;
    ChartData(ChartSelection selection, ChartTime duration_us, std::vector<std::uint8_t> source_bytes,
              std::vector<TempoPoint> tempos, std::vector<ChartNote> notes, std::vector<NoteId> time_order)
        : selection_(selection), duration_us_(duration_us), source_bytes_(std::move(source_bytes)),
          tempos_(std::move(tempos)),
          tempos_ordered_(std::is_sorted(tempos_.begin(), tempos_.end(), [](const auto& a, const auto& b) {
              return a.time_us < b.time_us;
          })), notes_(std::move(notes)), time_order_(std::move(time_order)) {}

    ChartSelection selection_;
    ChartTime duration_us_;
    std::vector<std::uint8_t> source_bytes_;
    std::vector<TempoPoint> tempos_;
    bool tempos_ordered_;
    std::vector<ChartNote> notes_;
    std::vector<NoteId> time_order_;
};

} // namespace rm64::classic

#endif
