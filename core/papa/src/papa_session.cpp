#include "rm64/papa_session.h"

#include <algorithm>
#include <limits>
#include <stdexcept>
#include <utility>

namespace rm64::papa {
namespace {

constexpr std::int32_t enter_clock_ms = 120;
constexpr float continue_countdown_ms = 3000.0f;
constexpr std::uint8_t demonstration_exit_stage = 0x26;
constexpr std::uint32_t personal_timing_override_role = 1012;

std::int64_t no_miss_cue_limit(const std::vector<MdeNote>& notes) {
    // Stage+0x104 is its MDE owner +0x40, the maximum note virtual +0x4C value.
    std::int32_t last = 0;
    for (const auto& note : notes) {
        last = std::max(last, note.tail ? note.tail->end_tick_ms : note.tick_ms);
    }
    return static_cast<std::int64_t>(last) + 999;
}

std::int64_t finish_limit(const PapaSessionSetup& setup) {
    if (setup.demonstration_length_seconds) {
        const float length_ms = *setup.demonstration_length_seconds * 1000.0f;
        if (!(length_ms > 0.0f && length_ms < static_cast<float>(std::numeric_limits<std::int32_t>::max()))) {
            throw std::invalid_argument("Invalid PaPa demonstration length");
        }
        return static_cast<std::int32_t>(length_ms);
    }
    const auto duration = static_cast<std::int64_t>(setup.selected_song_seconds) * 1000 + 999;
    if (setup.selected_song_seconds <= 0 || duration >= std::numeric_limits<std::int32_t>::max()) {
        throw std::invalid_argument("Invalid PaPa selected song duration");
    }
    return duration;
}

bool dream(const PapaSessionRole& role) {
    return role.id == RM64_PAPA_184_DREAM_ROLE;
}

HoldCharges hold_charges(const PapaSessionRole& role) {
    return {
        dream(role) ? role.dream_long_fill_20 : role.long_fill_10,
        role.tail_fill_13,
        dream(role) ? role.dream_protection_19 : role.grade_protection_17,
    };
}

struct StockCall {
    PapaSessionRole& role;
    HoldCharges& charges;
    PapaRoleFeedback& feedback;
    PapaJudgementItems& items;
    PapaJudgementCues& cues;
};

bool consume(std::int32_t& remaining) {
    if (remaining <= 0) return false;
    --remaining;
    return true;
}

// Mode 2 branches of 0x1A69E4. Effect 101 and 102 charges belong to
// the item manager. They are checked separately from role counters.
std::int32_t stock_adjust(void* context, rm64_papa_184_role_state* state,
                          rm64_papa_184_judgement_input input) {
    auto& call = *static_cast<StockCall*>(context);
    auto& protection_17 = dream(call.role) ? state->protection_remaining : call.charges.property_17;
    auto grade = input.raw_grade;
    // The pre-adjustment dual-grade comparison updates the result tips even
    // if no stored protection is consumed (0x1A6A24–0x1A6A5C).
    const auto candidate = input.candidate_grade;
    if (grade != 3 && grade != -1 && grade != candidate) {
        if (candidate == 3) ++call.feedback.miss_reduced;
        if (grade >= 0 && grade <= 1 && (candidate == 2 || candidate == 3)) {
            ++call.feedback.perfect_added;
        }
    }
    const auto consume_item = [&](std::uint32_t id, std::int32_t& remaining) {
        if (!consume(remaining)) return false;
        call.cues.add(id, remaining);
        return true;
    };
    const auto notify_skill = [&](std::uint32_t code) {
        call.cues.add(code);
        call.cues.add(16);
    };

    // 0x1D9BAC attempts 102 after 101, or directly for a raw Great.
    if (grade == 3 && consume_item(101, call.items.miss_to_great)) grade = 2;
    if (grade == 2 && consume_item(102, call.items.great_to_perfect)) return 1;
    if (grade == 3) {
        if (consume(call.role.miss_protection_8)) {
            notify_skill(17);
            ++call.feedback.miss_reduced;
            grade = 2;
        } else if (consume(protection_17)) {
            notify_skill(21);
            ++call.feedback.miss_reduced;
            ++call.feedback.perfect_added;
            return 1;
        } else if (consume(call.charges.property_13)) {
            notify_skill(20);
            ++call.feedback.miss_reduced;
            grade = 2;
        } else {
            call.cues.add(16);
        }
    }
    if (grade == 2) {
        // 0x1A6A88 rechecks effect 102 after a role has recovered a Miss.
        if (consume_item(102, call.items.great_to_perfect)) return 1;
        if (consume(call.role.great_upgrade_9)) {
            notify_skill(18);
            ++call.feedback.perfect_added;
            return 1;
        }
        if (consume(protection_17)) {
            notify_skill(21);
            ++call.feedback.perfect_added;
            return 1;
        }
    }
    return grade;
}

} // namespace

PapaSession::PapaSession(std::vector<MdeNote> notes, PapaSessionSetup setup)
    : role_(setup.role), result_(setup.result),
      chart_note_count_(static_cast<std::int32_t>(notes.size())),
      no_miss_cue_limit_ms_(no_miss_cue_limit(notes)),
      notes_(std::move(notes), hold_charges(role_), setup.automatic_replay
          ? PapaNoteRound::Purpose::AutomaticReplay : PapaNoteRound::Purpose::Gameplay),
      clock_ms_(rm64_papa_184_enter_clock(enter_clock_ms, setup.saved_offset_ms)),
      saved_offset_ms_(clock_ms_ - enter_clock_ms),
      finish_limit_ms_(finish_limit(setup)), previous_dream_fill_(setup.role.dream_long_fill_20),
      demonstration_(setup.demonstration_length_seconds.has_value()) {}

PapaRoleCharges PapaSession::role_charges() const {
    const auto& hold = notes_.charges();
    return {role_.miss_protection_8, hold.property_13, hold.property_17,
            role_.great_upgrade_9, hold.property_10};
}

void PapaSession::submit(const NoteJudgement& event, HoldCharges& charges,
                         std::vector<PapaScoredJudgement>& out) {
    // 0x3963C8–0x3963D0 records raw hits before revival or any modifier.
    // 0x1CD780 uses ten inclusive upper bounds, with 0 and 10 sharing slot 0.
    if (event.grades.raw_grade != 3 && event.grades.raw_grade != -1) {
        const auto signed_offset = static_cast<std::int64_t>(event.timing_offset_ms);
        const auto distance = signed_offset < 0 ? -signed_offset : signed_offset;
        if (distance <= 100) {
            const auto bucket = std::max(distance - 1, std::int64_t{0}) / 10;
            ++hit_timing_buckets_[static_cast<std::size_t>(bucket)];
        }
    }
    PapaJudgementCues cues;
    const bool protected_after_revival = revival_protection_ms_ > 0;
    std::int32_t grade;
    if (protected_after_revival) {
        // 0x3963D4–0x39641C: the active timer bypasses role adjustment.
        grade = event.grades.raw_grade == 2 ? 1 : event.grades.raw_grade;
    } else {
        StockCall stock{role_, charges, role_feedback_, judgement_items_, cues};
        rm64_papa_184_role_state role_state{charges.property_17, charges.property_10, previous_dream_fill_};
        rm64_papa_184_judgement_output adjusted{};
        rm64_papa_184_role_adjust(role_.id, &role_state, event.grades, stock_adjust, &stock, &adjusted);
        if (dream(role_)) {
            charges.property_17 = role_state.protection_remaining;
            previous_dream_fill_ = role_state.previous_long_fill;
        }
        grade = adjusted.grade;
        for (std::uint32_t i = 0; i < adjusted.event_count; ++i) cues.add(adjusted.events[i]);
    }
    // 0x39643C–0x396450 runs the role adjustment first, then forces
    // AMAZING in the tutorial demonstration before the result submission.
    if (demonstration_) grade = 0;
    // 0x394630 queries the round's effect list only for a submitted MISS
    // outside paid revival protection. Effect 220 stays in the list.
    const bool runtime_immunity = grade == 3 && !protected_after_revival && runtime_miss_immunity_;
    // 0x394130 reserves the first free display slot before 0x3941C0 changes the combo.
    const auto slot = std::find_if(feedback_slots_.begin(), feedback_slots_.end(),
                                   [](const FeedbackSlot& entry) { return !entry.note; });
    if (slot != feedback_slots_.end()) *slot = {event, grade, result_.live().combo, false};
    result_.submit(grade, event.counts_for_chart(), protected_after_revival || runtime_immunity);
    out.push_back({event, grade, result_.live().score, result_.life(), runtime_immunity, role_feedback_, cues});
}

void PapaSession::score_judgement(void* context, const NoteJudgement& event, HoldCharges& charges) {
    auto& call = *static_cast<ScoringCall*>(context);
    call.session.submit(event, charges, call.out);
}

void PapaSession::record_note_sound(void* context, const PapaNoteSound& request) {
    auto& call = *static_cast<ScoringCall*>(context);
    call.cues->push_back({call.out.size(), request});
}

void PapaSession::record_role_notice(void* context, const PapaRoleNotice& request) {
    auto& call = *static_cast<ScoringCall*>(context);
    call.cues->push_back({call.out.size(), request});
}

bool PapaSession::role_revival_enabled() const {
    return !dream(role_) && role_.revive_cooldown_seconds_16 > 0;
}

PapaRoleReviveState PapaSession::role_revive_state() const {
    const bool enabled = role_revival_enabled();
    auto display = 0;
    if (enabled && last_revived_ms_) {
        // 0x1A6484 formats by subtracting whole elapsed seconds from the configured interval.
        const auto elapsed_seconds = (role_elapsed_ms_ - *last_revived_ms_) / 1000;
        display = static_cast<std::int32_t>(std::max<std::int64_t>(role_.revive_cooldown_seconds_16 - elapsed_seconds, 0));
    }
    return {role_elapsed_ms_, last_revived_ms_.value_or(-1), display, enabled};
}

bool PapaSession::revive() {
    if (!role_revival_enabled()) return false;
    const auto cooldown_ms = static_cast<std::int64_t>(role_.revive_cooldown_seconds_16) * 1000;
    if (last_revived_ms_ && role_elapsed_ms_ - *last_revived_ms_ < cooldown_ms) return false;
    last_revived_ms_ = role_elapsed_ms_;
    result_.restore_life();
    return true;
}

std::optional<std::array<PapaMusicAction, 2>> PapaSession::enter() {
    if (playback_ != Playback::Entering || ended()) return std::nullopt;
    refresh_hud(false); // 0x39B314 seeds the HUD without a progress write.
    playback_ = Playback::Gated;
    return std::array{PapaMusicAction::Play, PapaMusicAction::Pause};
}

std::optional<PapaMusicAction> PapaSession::pause(bool forced) {
    if (playback_ == Playback::Entering || ended()) return std::nullopt;
    // 0x394E98 admits the regular pause only when unpaused and the
    // remaining countdown is non-positive. The inactive route passes force=1.
    if (!forced && (playback_ == Playback::Paused || countdown_remaining_ms_ > 0.0f)) {
        return std::nullopt;
    }
    playback_ = Playback::Paused;
    return PapaMusicAction::Pause;
}

bool PapaSession::continue_after_pause() {
    if (playback_ != Playback::Paused || ended() || revival_pending_) return false;
    refresh_hud(true); // 0x39531C refreshes before unpausing or starting the countdown.
    playback_ = Playback::Gated;
    countdown_remaining_ms_ = continue_countdown_ms;
    music_resume_frames_ = 0;
    return true;
}

bool PapaSession::continue_on_foreground() {
    // 0x27D168–0x27D170 -> 0x27D244 requires the original tutorial flag.
    return demonstration_ && continue_after_pause();
}

bool PapaSession::role_intro_arrived() {
    if (playback_ == Playback::Entering || ended() || demonstration_) return false;
    role_intro_remaining_ms_ = 3000; // Original ordinary stage event 12, 0x394AFC.
    return true;
}

PapaOffsetEdit PapaSession::adjust_paused_offset(std::int32_t delta_ms,
                                               std::int32_t (*save)(void*, std::int32_t), void* context) {
    if (playback_ != Playback::Paused || ended()) return PapaOffsetEdit::NotPaused;
    if (delta_ms == 0 || delta_ms % 10 != 0 || delta_ms < -1000 || delta_ms > 1000) {
        return PapaOffsetEdit::OutOfRange;
    }
    const auto offset = static_cast<std::int64_t>(saved_offset_ms_) + delta_ms;
    const auto clock = static_cast<std::int64_t>(clock_ms_) + delta_ms;
    if (offset < -RM64_PAPA_184_OFFSET_LIMIT_MS || offset > RM64_PAPA_184_OFFSET_LIMIT_MS ||
        clock < std::numeric_limits<std::int32_t>::min() || clock > std::numeric_limits<std::int32_t>::max()) {
        return PapaOffsetEdit::OutOfRange;
    }
    // Personal libRMCatalogSearch writes only stage+0x28 after the save succeeds.
    if (!save(context, static_cast<std::int32_t>(offset))) return PapaOffsetEdit::NotSaved;
    saved_offset_ms_ = static_cast<std::int32_t>(offset);
    clock_ms_ = static_cast<std::int32_t>(clock);
    return PapaOffsetEdit::Applied;
}

void PapaSession::refresh_hud(bool has_progress) {
    hud_ = PapaHudState{clock_ms_, result_.live().score, result_.life(), result_.stars(),
                        result_.hud_star_points(), std::nullopt};
    if (has_progress) {
        const auto duration_ms = finish_limit_ms_ - (demonstration_ ? 0 : 999);
        const float progress = static_cast<float>(clock_ms_) / static_cast<float>(duration_ms);
        hud_->progress = std::min(progress, 1.0f); // 0x39AAD8 applies only the upper cap.
    }
}

bool PapaSession::configure_stars(PapaStarSetup setup) {
    if (playback_ != Playback::Entering) return false;
    result_.configure_stars(setup);
    return true;
}

bool PapaSession::configure_slide_uv_clock(std::optional<std::int32_t> previous) {
    if (playback_ != Playback::Entering) return false;
    notes_.set_slide_uv_clock(previous);
    return true;
}

bool PapaSession::configure_role_timing_lifetime(PapaRoleTimingLifetime lifetime) {
    if (playback_ != Playback::Entering) return false;
    role_timing_lifetime_ = lifetime;
    return true;
}

PapaTimingProperty PapaSession::timing_property() const {
    // The 1012 roster has no property 1. 0x529C20 returns 120 before the Character lookup.
    if (role_.id == personal_timing_override_role) return {120};
    return {role_.timing_property_1, &role_timing_lifetime_};
}

bool PapaSession::configure_role_score_property(std::int32_t property_18) {
    if (playback_ != Playback::Entering || demonstration_) return false;
    role_score_property_18_ = property_18;
    return true;
}

std::optional<std::int32_t> PapaSession::role_score_tip() const {
    const auto& frozen = result_.frozen();
    if (!frozen || frozen->outcome != RM64_PAPA_184_COMPLETED || role_score_property_18_ <= 0) {
        return std::nullopt;
    }
    // The result descriptor reads property 18 when the view is populated.
    // The 1012 lifetime exception applies to property 1 only.
    if (!role_timing_lifetime_.active()) return std::nullopt;
    const auto score = frozen->rollup->summary.finalized_score;
    if (score <= 0) return std::nullopt;
    // 0x1A7CA4–0x1A7CB8 uses an ARM32 low-word multiply and signed division.
    const auto property = static_cast<std::uint32_t>(role_score_property_18_);
    const auto signed_word = [](std::uint32_t word) {
        return static_cast<std::int64_t>(word) - ((word >> 31) * (std::int64_t{1} << 32));
    };
    const auto numerator = signed_word(property * static_cast<std::uint32_t>(score));
    return static_cast<std::int32_t>(numerator / signed_word(property + 100u));
}

bool PapaSession::configure_revival(PapaReviveSetup setup) {
    if (playback_ != Playback::Entering || demonstration_) return false;
    revival_ = setup;
    return true;
}

bool PapaSession::configure_judgement_items(PapaJudgementItems items) {
    if (playback_ != Playback::Entering || demonstration_) return false;
    judgement_items_ = items;
    return true;
}

std::optional<bool> PapaSession::replace_item_effects(const std::uint16_t* effects, std::size_t count) {
    if (playback_ == Playback::Entering || demonstration_ || ended()) return std::nullopt;

    // 0x1D8A18 clears the old counters before reading the new PaPa list.
    judgement_items_ = {};
    runtime_miss_immunity_ = false;
    item_luck_visible_ = false;
    bool star_boost = false;
    for (std::size_t i = 0; i < count; ++i) {
        // 0x1D8AFC–0x1D8BCC sets the badge slot for every effect 201–220.
        if (effects[i] >= 201 && effects[i] <= 220) item_luck_visible_ = true;
        switch (effects[i]) {
        case 101: judgement_items_.miss_to_great += 5; break;
        case 102: judgement_items_.great_to_perfect += 5; break;
        case 103: star_boost = true; break;
        case 123: judgement_items_.miss_to_great += 9; break;
        case 220: runtime_miss_immunity_ = true; break;
        }
    }
    // 0x3959E8–0x395A00 queries effect 103 once after list replacement.
    if (star_boost) result_.apply_star_gain_boost();
    return star_boost;
}

bool PapaSession::set_runtime_miss_immunity(bool enabled) {
    if (demonstration_ || ended()) return false;
    runtime_miss_immunity_ = enabled;
    return true;
}

bool PapaSession::resolve_revival(bool accepted) {
    if (!revival_pending_ || ended()) return false;
    revival_pending_ = false;
    if (!accepted) return result_.freeze(RM64_PAPA_184_FAILED, chart_note_count_);
    // 0x39564C–0x39567C runs the normal continue handler, restores life,
    // then copies the separately configured protection duration into +0x48.
    continue_after_pause();
    result_.restore_life();
    hud_->life = result_.life(); // 0x395694 writes the restored life separately.
    revival_protection_ms_ = revival_.protection_ms;
    return true;
}

void PapaSession::tick_revival_protection(std::int32_t delta_ms, PapaStageFrame& frame) {
    if (revival_protection_ms_ <= 0) return;
    if (revival_protection_ms_ == revival_.protection_ms) {
        frame.revive_protection = PapaReviveProtection::Start;
    } else if (delta_ms >= revival_protection_ms_) {
        frame.revive_protection = PapaReviveProtection::End;
    }
    // The first tick follows the native Start branch even for a long frame.
    revival_protection_ms_ = std::max(revival_protection_ms_ - delta_ms, 0);
}

bool PapaSession::input(ContactAction action, std::uint32_t id, PapaTouchPoint point,
                        std::vector<PapaScoredJudgement>& out, std::vector<PapaOrderedNoteCue>* cues) {
    // The original stage receiver admits Stage 33 touches separately from the
    // frame gate. UI surfaces decide which touches reach this receiver.
    // 0x12ECC0–0x12ECD0 consumes physical input before the tutorial FIFO.
    if (playback_ == Playback::Entering || ended() || demonstration_ || automatic_replay()) return false;
    ScoringCall call{*this, out, cues};
    return notes_.input(action, id, point, clock_ms_, timing_property(),
                        {&call, score_judgement, cues ? record_note_sound : nullptr,
                         cues ? record_role_notice : nullptr});
}

PapaStageFrame PapaSession::frame(std::int32_t delta_ms, const MdeCameraPose& camera,
                                 PapaStageGates gates, std::vector<PapaScoredJudgement>& out,
                                 std::vector<PapaOrderedNoteCue>* cues) {
    PapaStageFrame frame;
    const auto after = static_cast<std::int64_t>(clock_ms_) + delta_ms;
    if (delta_ms < 0 || after > std::numeric_limits<std::int32_t>::max() || ended() ||
        playback_ == Playback::Entering) return frame;

    // 0x399D38 checks the value at frame entry, before the role-mask/audio
    // gate. Crossing zero schedules the exit on the next Update call.
    if (role_intro_remaining_ms_) {
        if (*role_intro_remaining_ms_ > 0) {
            *role_intro_remaining_ms_ -= delta_ms;
        } else {
            role_intro_remaining_ms_.reset();
            frame.begin_role_intro_exit = true;
        }
    }
    if (playback_ == Playback::Paused ||
        gates.items_visible || gates.role_mask_visible) return frame;

    // 0x394F90 checks the visible countdown actor after the remaining
    // duration. The request to resume music is itself a held frame.
    if (countdown_remaining_ms_ > 0.0f) {
        frame.countdown_picture = countdown_remaining_ms_ > 2000.0f ? 2 :
                                  countdown_remaining_ms_ > 1000.0f ? 1 : 0;
        countdown_remaining_ms_ -= static_cast<float>(delta_ms);
        return frame;
    }
    if (gates.countdown_overlay_visible) {
        music_resume_frames_ = 0;
        countdown_remaining_ms_ = 0.0f;
        frame.withdraw_countdown = true;
        return frame;
    }
    if (music_resume_frames_ >= 0) {
        if (music_resume_frames_ == 0) frame.music = PapaMusicAction::Resume;
        --music_resume_frames_;
        return frame;
    }

    playback_ = Playback::Playing;
    role_elapsed_ms_ += delta_ms;
    if (gates.modal_visible) return frame;
    if (result_.life() <= 0 && revive()) frame.role_revival = PapaRoleRevival{clock_ms_, result_.life()};
    if (result_.life() <= 0) {
        const auto attempt = revival_attempt_++;
        const auto price = revival_.prices[std::min<std::size_t>(attempt, revival_.prices.size() - 1)];
        if (price > 0) {
            revival_pending_ = true;
            playback_ = Playback::Paused;
            frame.revive_offer = PapaReviveOffer{attempt, price};
            frame.music = PapaMusicAction::Pause;
        } else {
            result_.freeze(RM64_PAPA_184_FAILED, chart_note_count_);
        }
        return frame;
    }

    tick_revival_protection(delta_ms, frame);
    for (auto& slot : feedback_slots_) {
        if (slot.consumed) slot = {}; // 0x393F24 releases consumed slots before note dispatch.
    }
    ScoringCall call{*this, out, cues};
    const NoteJudgementSink sink{&call, score_judgement, cues ? record_note_sound : nullptr,
                                 cues ? record_role_notice : nullptr};
    const auto property = timing_property();
    notes_.frame(clock_ms_, camera, property, sink,
                 demonstration_ || automatic_replay() ? &frame.demonstration_events : nullptr);
    refresh_hud(true); // 0x399E24 follows judgement and precedes the stage clock write.
    // 0x3A8A9C uses the still-current camera and note actors. The stage
    // refreshes camera and note poses only after these feedback calls.
    for (auto& slot : feedback_slots_) {
        if (!slot.note) continue;
        const auto& note = *slot.note;
        const auto point = project_note_for_touch(notes_.feedback_anchor(note.note_index, clock_ms_), camera);
        frame.feedback[frame.feedback_count++] = {note.note_id, note.grades.raw_grade,
            slot.adjusted_grade, note.contact_id, slot.combo_before,
            logical_pixel_coordinate(point.x), logical_pixel_coordinate(point.y),
            notes_.hit_fx(note.note_index, slot.adjusted_grade)};
        slot.consumed = true;
    }
    clock_ms_ = static_cast<std::int32_t>(after);
    notes_.refresh_note_cues(clock_ms_);
    if (demonstration_) {
        if (clock_ms_ > finish_limit_ms_) {
            demonstration_finished_ = true;
            frame.music = PapaMusicAction::Stop;
            frame.demonstration_exit_stage = demonstration_exit_stage;
            frame.music_after_stop = PapaMusicAction::PlayTitleBgm;
        }
    } else {
        const bool no_miss = result_.live().miss == 0;
        if (no_miss && clock_ms_ > no_miss_cue_limit_ms_ && !no_miss_notice_started_) {
            no_miss_notice_started_ = true;
            frame.no_miss_notice = PapaNoMissNotice::Show;
            frame.music = PapaMusicAction::Stop;
            frame.music_after_stop = PapaMusicAction::PlayAllCombo;
        }
        // The stock Show call starts the four clips before querying them in the
        // same frame. Later frames get the presenter-owned animation state.
        const bool notice_pending = gates.no_miss_notice_animating || frame.no_miss_notice == PapaNoMissNotice::Show;
        if (clock_ms_ > finish_limit_ms_ && (!no_miss || !notice_pending)) {
            result_.freeze(RM64_PAPA_184_COMPLETED, chart_note_count_);
            if (no_miss) frame.no_miss_notice = PapaNoMissNotice::Hide;
        }
    }
    frame.gameplay_updated = true;
    return frame;
}

bool PapaSession::quit() {
    if (playback_ == Playback::Entering || demonstration_) return false;
    return result_.freeze(RM64_PAPA_184_QUIT, chart_note_count_);
}

PapaSessionPhase PapaSession::phase() const {
    if (ended()) return PapaSessionPhase::Finished;
    switch (playback_) {
        case Playback::Entering: return PapaSessionPhase::Entering;
        case Playback::Gated: return PapaSessionPhase::Gated;
        case Playback::Playing: return PapaSessionPhase::Playing;
        case Playback::Paused: return PapaSessionPhase::Paused;
    }
    std::terminate();
}

} // namespace rm64::papa
