#ifndef RM64_CLASSIC_IMD_READER_H
#define RM64_CLASSIC_IMD_READER_H

#include "rm64/classic/chart_data.h"

#include <variant>

namespace rm64::classic {

enum class ImdErrorCode {
    invalid_selection,
    short_header,
    short_tempo_table,
    invalid_tempo,
    invalid_note_marker,
    note_count_mismatch,
    unsupported_note_flag,
    invalid_lane,
    invalid_hold_duration,
    invalid_slide_target,
    invalid_link,
};

struct ImdError {
    ImdErrorCode code;
    std::size_t byte_offset;
};

// Streaming downloads cannot resolve links until the complete chart is available.
// Carry only the aggregate counts between blocks. No file or session ownership.
struct ImdNoteScan {
    std::uint32_t heads = 0;
    std::uint32_t tails = 0;
    bool has_middle = false;

    [[nodiscard]] std::optional<ImdError> update(const std::uint8_t* records, std::size_t size, int keys);
    [[nodiscard]] bool balanced() const noexcept { return heads == tails && (!has_middle || heads != 0); }
};

using ImdResult = std::variant<ChartData, ImdError>;
[[nodiscard]] ImdResult readImd(const std::vector<std::uint8_t>& bytes, ChartSelection selection);

} // namespace rm64::classic

#endif
