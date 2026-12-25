#include "rm64/papa_note_round.h"
#include "rm64/papa_timing_judgement.h"

#include <algorithm>
#include <array>
#include <stdexcept>
#include <utility>

namespace rm64::papa {
namespace {

std::int32_t signed_word(std::uint32_t bits) {
    return bits <= 0x7fffffff ? static_cast<std::int32_t>(bits)
                              : static_cast<std::int32_t>(static_cast<std::int64_t>(bits) - 0x100000000ll);
}

constexpr std::int64_t head_expiry_ms = 200;
constexpr std::int64_t note_update_ahead_ms = 50;
constexpr std::int64_t slide_confirm_ms = 40;

std::int32_t timing_offset(const MdeNote& note, std::int32_t stage_ms) {
    return static_cast<std::int32_t>(static_cast<std::int64_t>(stage_ms) - note.tick_ms);
}

std::uint32_t note_sound_id(const MdeNote& note) {
    switch (note.kind) {
    // Ordinary personal play enters from the MDE reader without the legacy begin reply
    // that would set the incoming-link flag consumed by the original selector 0x3BD034.
    case MdeNoteKind::Tap: return note.draw_link ? 23 : 22;
    case MdeNoteKind::Hold: return 24;
    case MdeNoteKind::LongSlide: return 25;
    case MdeNoteKind::Slide: return 26;
    }
    std::terminate();
}

std::int64_t active_end(const MdeNote& note) {
    if (note.tail) return note.tail->end_tick_ms;
    return note.tick_ms + head_expiry_ms;
}

PapaTouchPoint demonstration_point(MdePoint screen) {
    // 0x399AC4–0x399AE0 uses the same saturating conversion as sprite placement,
    // then stores only the low halfword in the synthesized touch.
    return {touch_coordinate_halfword(logical_pixel_coordinate(screen.x)),
            touch_coordinate_halfword(logical_pixel_coordinate(screen.y))};
}

std::uint32_t note_slide_direction(const MdeNote& note) {
    if (note.slide_direction) {
        const auto found = std::find(mde_slide_directions.begin(), mde_slide_directions.end(), *note.slide_direction);
        if (found != mde_slide_directions.end()) return static_cast<std::uint32_t>(found - mde_slide_directions.begin());
    }
    return 3; // Native Slide constructor initializes the field to Right.
}

} // namespace

PapaNoteRound::PapaNoteRound(std::vector<MdeNote> notes, HoldCharges charges, Purpose purpose)
    : charges_(charges), purpose_(purpose) {
    notes_.reserve(notes.size());
    for (auto& note : notes) {
        const bool hold = note.kind == MdeNoteKind::Hold;
        const bool long_slide = note.kind == MdeNoteKind::LongSlide;
        if ((hold || long_slide) && !sample_hold_segment(note, note.tick_ms)) {
            throw std::invalid_argument("PapaNoteRound requires valid Hold or LongSlide segments");
        }
        std::optional<PapaHoldPath> path;
        if (hold || long_slide) {
            path.emplace(note);
        }
        std::optional<PapaNoteLinkMesh> link_mesh;
        if (note.draw_link) link_mesh = make_papa_note_link_mesh(note);
        notes_.push_back(NoteState{std::move(note), {}, std::move(path), std::move(link_mesh)});
    }
}

MdePoint PapaNoteRound::NoteState::head_at(std::int32_t stage_clock_ms) const {
    // The prior post-input pass updated the current actor using stage+50.
    return path ? path->head_at(note, note_pose_clock(stage_clock_ms)) : note.position;
}

void PapaNoteRound::NoteState::hide_long_slide_link() {
    if (note.kind != MdeNoteKind::LongSlide) return;
    // 0x3B6840 hides the sprite and sets the lifetime +0x80 latch.
    link_projection_frozen = true;
    link_visible = false;
}

std::int64_t PapaNoteRound::note_pose_clock(std::int32_t stage_clock_ms) {
    return static_cast<std::int64_t>(stage_clock_ms) + note_update_ahead_ms;
}

void PapaNoteRound::refresh_note_cues(std::int32_t advanced_stage_clock_ms) {
    // 0x399E70 updates the actors after judgement. A paused offset write to
    // stage+0x28 changes the next judgement time but leaves these actors in place.
    actor_stage_clock_ = advanced_stage_clock_ms;
    const auto now = note_pose_clock(advanced_stage_clock_ms);
    for (auto index : active_notes_) {
        auto& actor = notes_[index];
        const auto& note = actor.note;
        if (note.kind == MdeNoteKind::LongSlide) {
            // 0x399E70 dispatches actors in queue order. 0x3BCCEC stores one shared
            // pose clock, even when there is nothing to scroll on the current mesh.
            const auto current = signed_word(static_cast<std::uint32_t>(now));
            const auto previous = slide_uv_clock_.value_or(note.show_tick_ms);
            const auto delta = static_cast<std::uint32_t>(current) - static_cast<std::uint32_t>(previous);
            slide_uv_clock_ = current;
            actor.path->advance_slide_overlay(signed_word(delta));
        }
        if (!papa_note_replaces_previous_cue(note, now)) continue;
        const auto previous = static_cast<std::size_t>(note.same_position_previous_id);
        if (previous < notes_.size()) notes_[previous].cue_replaced = true;
    }
}

void PapaNoteRound::refresh_link_projections(const MdeCameraPose& camera, std::int32_t stage_clock_ms) {
    const auto now = note_pose_clock(actor_stage_clock(stage_clock_ms));
    for (const auto index : active_notes_) {
        auto& entry = notes_[index];
        if (entry.note.kind != MdeNoteKind::LongSlide || !entry.link_mesh || entry.link_projection_frozen) continue;
        const auto pose = sample_papa_note_pose(entry.note, now, entry.state == State::Open);
        entry.link_projection = project_papa_note_link(*entry.link_mesh, camera, pose.draw);
    }
}

PapaNoteView PapaNoteRound::active_note_at(std::size_t active_index, std::int32_t stage_clock_ms) const {
    const auto& entry = notes_.at(active_notes_.at(active_index));
    const auto& note = entry.note;
    const auto now = note_pose_clock(stage_clock_ms);
    auto pose = sample_papa_note_pose(note, now, entry.state == State::Open, entry.cue_replaced);
    const auto* path = entry.path ? &*entry.path : nullptr;
    PapaPathClip clip{};
    if (path) {
        clip = path->clip_at(note, now);
        if (now > note.tick_ms && (note.kind == MdeNoteKind::LongSlide || note.tail->head_follow == true)) {
            pose.center = clip.head.position;
        }
    }
    std::optional<std::uint32_t> primary;
    if (!entry.slots.empty()) primary = entry.slots.front();
    return {note, pose, entry.state, entry.segment, primary, path, clip,
            entry.link_visible ? entry.link_mesh : std::nullopt,
            entry.link_projection_frozen ? std::optional{entry.link_projection} : std::nullopt};
}

const PapaHoldPath* PapaNoteRound::active_path(std::int32_t note_id) const {
    for (auto index : active_notes_) {
        const auto& entry = notes_[index];
        if (entry.note.id == note_id && entry.path) return &*entry.path;
    }
    return nullptr;
}

MdePoint PapaNoteRound::feedback_anchor(std::size_t note_index, std::int32_t stage_clock_ms) const {
    // The presentation slot keeps the note after it has left the active queue.
    return notes_.at(note_index).head_at(actor_stage_clock(stage_clock_ms));
}

PapaHitFx PapaNoteRound::hit_fx(std::size_t note_index, std::int32_t adjusted_grade) const {
    // 0x3A8BC0 suppresses adjusted Miss. 0x38C154 selects the SpriteConfig UID,
    // and 0x38C634 supplies the short Slide's direction transform on update.
    if (adjusted_grade == 3) return {};
    const auto& note = notes_.at(note_index).note;
    switch (note.kind) {
    case MdeNoteKind::Tap: return {adjusted_grade == 2 ? 17u : 58u, 1.25f, 0, 0};
    case MdeNoteKind::Hold: return {60, 1.25f, 0, 150};
    case MdeNoteKind::LongSlide: return {59, 1.25f, 0, 150};
    case MdeNoteKind::Slide: {
        constexpr std::array rotation{-45, 135, -135, 45, -90, 0, -180, 90};
        return {18, 1.4f, rotation[note_slide_direction(note)], 0};
    }
    }
    std::terminate();
}

PapaContactView PapaNoteRound::contact_at(std::size_t index) const {
    const auto& touch = touches_.at(index);
    std::optional<std::int32_t> matched;
    if (touch.note) matched = notes_[*touch.note].note.id;
    return {touch.id, touch.point, touch.down_clock_ms, touch.matched_clock_ms,
            touch.matched_point, touch.active, matched};
}

void PapaNoteRound::detach(Touch& touch, NoteState& note) {
    const auto slot = std::find(note.slots.begin(), note.slots.end(), touch.id);
    *slot = note.slots.back();
    note.slots.pop_back();
    if (note.slots.empty() && note.fill == Fill::None) note.state = State::Closed;
    touch.note.reset();
    touch.active = false;
}

void PapaNoteRound::publish_judgement(const NoteState& note, NoteJudgement event, NoteJudgementSink out) {
    event.note_index = static_cast<std::size_t>(&note - notes_.data());
    out(event, charges_);
}

void PapaNoteRound::detach_with_sound(Touch& touch, NoteState& note, std::int32_t now, NoteJudgementSink out) {
    detach(touch, note);
    // 0x396304 calls virtual +0x48 only after the last slot leaves and no fill is active.
    if (note.note.tail && note.slots.empty() && note.fill == Fill::None) {
        out.sound({PapaNoteSoundAction::Stop, now, note.note.id,
                   note_sound_id(note.note)});
    }
}

void PapaNoteRound::bind(Touch& touch, std::size_t index, std::int32_t now, NoteJudgementSink out) {
    auto& note = notes_[index];
    touch.note = index;
    touch.matched_clock_ms = now;
    touch.matched_point = touch.point;
    note.state = State::Held;
    note.slots.push_back(touch.id);
    if (note.slots.size() == 1) {
        note.hide_long_slide_link();
        out.sound({PapaNoteSoundAction::Play, now, note.note.id,
                   note_sound_id(note.note)});
    }
}

void PapaNoteRound::finish_slide(Touch& touch, NoteState& note, std::int32_t now,
                                 PapaTimingProperty property, NoteJudgementSink out) {
    const bool early = static_cast<std::int64_t>(now) - touch.matched_clock_ms < slide_confirm_ms;
    auto grades = rm64_papa_184_judgement_input{3, 3, 255};
    const auto direction = note.note.slide_direction
        ? std::string_view(*note.note.slide_direction) : std::string_view("Right");
    const bool direction_matched = !early && slide_direction_matches(direction, touch.matched_point, touch.point);
    if (direction_matched) {
        grades = grade_note_timing(note.note.tick_ms, touch.matched_clock_ms, property);
    }
    publish_judgement(note, {note.note.id, touch.id, now, 0,
         early ? NoteJudgementKind::EarlyUp : NoteJudgementKind::Slide, grades,
         direction_matched ? timing_offset(note.note, touch.matched_clock_ms) : 0}, out);
    detach_with_sound(touch, note, now, out);
}

void PapaNoteRound::break_hold(NoteState& note, std::optional<std::uint32_t> id,
                                std::int32_t now, NoteJudgementKind reason,
                                NoteJudgementSink out) {
    if (charges_.property_10 > 0) {
        --charges_.property_10;
        out.role_notice({now, note.note.id, note.segment, 19});
        out.role_notice({now, note.note.id, note.segment, 16});
        note.fill = Fill::Long;
        return;
    }
    publish_judgement(note, {note.note.id, id, now, note.segment, reason, {3, 3, 255}}, out);
}

bool PapaNoteRound::input(ContactAction action, std::uint32_t id, PapaTouchPoint point,
                            std::int32_t now, PapaTimingProperty property, NoteJudgementSink out) {
    if (action == ContactAction::Down) return add_touch(id, point, now);
    const auto touch = std::find_if(touches_.begin(), touches_.end(),
                                    [id](const Touch& item) { return item.id == id; });
    if (touch == touches_.end()) return false;
    if (action == ContactAction::Move) {
        touch->point = point;
        return true;
    }
    if (touch->note) {
        auto& note = notes_[*touch->note];
        if (note.note.kind == MdeNoteKind::Slide) {
            finish_slide(*touch, note, now, property, out);
        } else {
            if (note.slots.front() == id) {
                const auto release = sample_hold_release(note.note, now);
                if (release && release->zone == HoldReleaseZone::Early) {
                    break_hold(note, id, now, NoteJudgementKind::EarlyUp, out);
                } else if (release && release->zone == HoldReleaseZone::TailWindow &&
                           (charges_.property_13 > 0 || charges_.property_17 > 0)) {
                    note.fill = Fill::Tail;
                }
            }
            detach_with_sound(*touch, note, now, out);
        }
    }
    *touch = touches_.back();
    touches_.pop_back();
    return true;
}

bool PapaNoteRound::add_touch(std::uint32_t id, PapaTouchPoint point, std::int32_t now) {
    if (std::any_of(touches_.begin(), touches_.end(), [id](const Touch& touch) { return touch.id == id; })) {
        return false;
    }
    touches_.push_back({id, point, now, std::nullopt});
    return true;
}

void PapaNoteRound::advance_fill(NoteState& note, std::int32_t now,
                                  NoteJudgementSink out) {
    const auto position = sample_hold_segment(note.note, now);
    if (!position) return;
    const auto last = note.note.tail->judgement_count - 1;
    if (position->segment > 0 && position->segment <= last && position->segment > note.segment) {
        for (auto next = note.segment + 1; next <= position->segment; ++next) {
            if (note.fill == Fill::Tail) {
                if (charges_.property_17 <= 0 && charges_.property_13 <= 0) continue;
                const bool grade_protection = charges_.property_17 > 0;
                auto& charge = grade_protection ? charges_.property_17 : charges_.property_13;
                --charge;
                out.role_notice({now, note.note.id, next, grade_protection ? 21u : 20u});
                out.role_notice({now, note.note.id, next, 16});
            }
            publish_judgement(note, {note.note.id, {}, now, next, NoteJudgementKind::FillSegment, {1, 2, 255},
                 timing_offset(note.note, now)}, out);
        }
        note.segment = position->segment;
    }
    if (position->segment == last) {
        // 0x3970A0 reaches the stop request even when this segment was
        // already scored in a prior frame. The fill flag remains until retirement.
        note.state = State::Closed;
        out.sound({PapaNoteSoundAction::Stop, now, note.note.id,
                   note_sound_id(note.note)});
    }
}

void PapaNoteRound::release_demonstration_touch(NoteState& note, std::int32_t now,
                                                std::vector<PapaDemonstrationEvent>& trace) {
    // 0x3995C8 calls the record eraser, bypassing player's UP judgement.
    const auto id = *note.demonstration_id;
    const auto touch = std::find_if(touches_.begin(), touches_.end(),
        [id](const Touch& contact) { return contact.id == id; });
    if (touch != touches_.end()) {
        trace.emplace_back(PapaDemonstrationTouch{ContactAction::Up, note.note.id, id, touch->point});
        *touch = touches_.back();
        touches_.pop_back();
        // 0x399668 calls 0x3A0404 after erasing the simulated record.
        if (purpose_ == Purpose::Gameplay) {
            trace.emplace_back(PapaDemonstrationGuide{PapaDemonstrationGuideKind::Release,
                now, note.note.id, 200, note.note.draw_link, 0, 0, 0});
        }
    }
    note.demonstration_id.reset();
    --next_demonstration_id_;
}

void PapaNoteRound::update_demonstration(std::int32_t now, std::int32_t actor_clock, const MdeCameraPose& camera,
                                         std::vector<PapaDemonstrationEvent>& trace) {
    // Native 0x399D04 walks the active note list and dispatches 0x399800.
    const bool guides = purpose_ == Purpose::Gameplay;
    for (const auto index : active_notes_) {
        auto& note = notes_[index];
        if (note.demonstration_id) {
            const auto id = *note.demonstration_id;
            const auto touch = std::find_if(touches_.begin(), touches_.end(),
                [id](const Touch& item) { return item.id == id; });
            if (touch == touches_.end() || !touch->active) {
                release_demonstration_touch(note, now, trace);
            } else if (note.note.tail) {
                const auto screen = project_note_for_touch(note.head_at(actor_clock), camera);
                touch->point = demonstration_point(screen);
                trace.emplace_back(PapaDemonstrationTouch{ContactAction::Move, note.note.id, id, touch->point});
                if (guides) {
                    const auto guide_point = note.note.kind == MdeNoteKind::LongSlide ? screen : MdePoint{};
                    trace.emplace_back(PapaDemonstrationGuide{PapaDemonstrationGuideKind::Follow,
                        now, note.note.id, note.note.tail->end_tick_ms - now, note.note.draw_link, 0,
                        static_cast<float>(guide_point.x), static_cast<float>(guide_point.y)});
                }
            } else if (guides && note.note.kind == MdeNoteKind::Slide) {
                trace.emplace_back(PapaDemonstrationGuide{PapaDemonstrationGuideKind::Slide,
                    now, note.note.id, 100, note.note.draw_link, note_slide_direction(note.note), 0, 0});
            }
            continue;
        }
        const auto offset = static_cast<std::int64_t>(now) - note.note.tick_ms;
        if (note.state != State::Open) continue;
        if (guides && offset >= -210 && offset < -10) {
            const auto point = demonstration_point(project_note_for_touch(note.note.position, camera));
            trace.emplace_back(PapaDemonstrationGuide{PapaDemonstrationGuideKind::BeforeTouch,
                now, note.note.id, 200, note.note.draw_link, 0,
                static_cast<float>(point.x), static_cast<float>(point.y)});
            continue;
        }
        if (offset < -9 || offset > 9) continue;
        const auto point = demonstration_point(project_note_for_touch(note.note.position, camera));
        const auto id = next_demonstration_id_++;
        if (!add_touch(id, point, now)) continue;
        note.demonstration_id = id;
        trace.emplace_back(PapaDemonstrationTouch{ContactAction::Down, note.note.id, id, point});
    }
}

void PapaNoteRound::frame(std::int32_t now, const MdeCameraPose& camera,
                            PapaTimingProperty property, NoteJudgementSink out,
                            std::vector<PapaDemonstrationEvent>* demonstration) {
    // The automatic acceptance mode keeps ordinary timeouts and uses the
    // original demonstration producer before matching on this same queue.
    if (!demonstration || automatic_replay()) {
        for (auto index : active_notes_) {
            auto& note = notes_[index];
            if (note.state != State::Open || now <= note.note.tick_ms + head_expiry_ms) continue;
            note.state = State::Closed;
            note.hide_long_slide_link();
            if (!note.note.tail) {
                publish_judgement(note, {note.note.id, {}, now, 0, NoteJudgementKind::Timeout, {3, 3, 255}}, out);
                continue;
            }
            break_hold(note, {}, now, NoteJudgementKind::Timeout, out);
            if (note.fill == Fill::Long) note.segment = -1; // Includes the missed head.
        }
    }

    // 0x3960E4 remembers the first eligible note that fails its time window.
    // Continue scanning so a later row with an earlier show time can join now.
    bool cursor_saved = false;
    for (std::size_t i = admission_cursor_; i < notes_.size(); ++i) {
        auto& note = notes_[i];
        if (note.queued || note.note.show_tick_ms > note.note.tick_ms) continue;
        if (now < note.note.show_tick_ms || now > active_end(note.note)) {
            if (!cursor_saved) {
                admission_cursor_ = i;
                cursor_saved = true;
            }
            continue;
        }
        note.queued = true;
        // Actor activation reapplies mDrawLink even for a closed note. It does
        // not clear the +0x80 latch or refresh a frozen sprite transform.
        note.link_visible = note.link_mesh.has_value();
        active_notes_.push_back(i);
    }

    const auto expired = std::find_if(active_notes_.begin(), active_notes_.end(), [&](std::size_t index) {
        return now > active_end(notes_[index].note);
    });
    if (expired != active_notes_.end()) {
        auto& note = notes_[*expired];
        note.state = State::Closed;
        note.queued = false;
        if (note.note.tail) {
            out.sound({PapaNoteSoundAction::Stop, now, note.note.id,
                       note_sound_id(note.note)});
        }
        if (demonstration && note.demonstration_id) release_demonstration_touch(note, now, *demonstration);
        active_notes_.erase(expired);
    }

    const auto actor_clock = actor_stage_clock(now);
    if (demonstration) update_demonstration(now, actor_clock, camera, *demonstration);

    for (auto& touch : touches_) {
        if (touch.note) {
            auto& note = notes_[*touch.note];
            // 0x396EF4 calls virtual +0x30 before dispatch. 0x3B6748
            // requires stage >= mShowNoteTick even for a still-bound actor.
            if (now < note.note.show_tick_ms || note.state != State::Held ||
                note.fill != Fill::None || note.slots.front() != touch.id) continue;
            if (note.note.kind == MdeNoteKind::Slide) {
                if (static_cast<std::int64_t>(now) - touch.matched_clock_ms >= slide_confirm_ms) {
                    finish_slide(touch, note, now, property, out);
                }
                continue;
            }
            const auto head = note.head_at(actor_clock);
            if (const auto batch = hold_advance(note.note, head, camera, touch.point,
                                               touch.matched_clock_ms, now, note.segment, property)) {
                for (auto segment = note.segment + 1; segment <= batch->segment; ++segment) {
                    publish_judgement(note, {note.note.id, touch.id, now, segment, NoteJudgementKind::Segment,
                         batch->grades, timing_offset(note.note, touch.matched_clock_ms)}, out);
                }
                note.segment = batch->segment;
            } else if (const auto position = sample_hold_segment(note.note, now)) {
                const auto count = note.note.tail->judgement_count;
                const bool outside = !note_touch_inside(head, camera, touch.point);
                if (outside && position->segment < count - 3) {
                    break_hold(note, touch.id, now, NoteJudgementKind::Outside, out);
                    detach_with_sound(touch, note, now, out);
                } else if (!outside && position->segment >= count) {
                    detach_with_sound(touch, note, now, out);
                }
            }
            continue;
        }
        if (!touch.active) continue;
        for (auto index : active_notes_) {
            auto& note = notes_[index];
            if (now < note.note.show_tick_ms || note.state == State::Closed || note.fill != Fill::None) continue;
            if (note.note.kind == MdeNoteKind::Slide) {
                const auto age = static_cast<std::int64_t>(now) - touch.down_clock_ms;
                if (note.state == State::Open && age <= 49 &&
                    grade_note_timing(note.note.tick_ms, now, property).raw_grade != -1) {
                    bind(touch, index, now, out);
                    break;
                }
                continue;
            }
            const auto head = note.head_at(actor_clock);
            if (note.state == State::Held) {
                if (static_cast<std::int64_t>(now) - touch.down_clock_ms <= 49 &&
                    note_touch_inside(head, camera, touch.point)) {
                    bind(touch, index, now, out);
                    break;
                }
                continue;
            }
            const auto match = try_note_head(note.note, head, camera, touch.point, touch.down_clock_ms, now, property);
            if (!match) continue;
            bind(touch, index, match->matched_clock_ms, out);
            publish_judgement(note, {note.note.id, touch.id, now, 0, NoteJudgementKind::Head, match->grades,
                 timing_offset(note.note, match->matched_clock_ms)}, out);
            // Tap's submit is followed by 0x3962BC; the same physical
            // contact stays inactive through MOVE until its UP is removed.
            if (note.note.kind == MdeNoteKind::Tap) detach(touch, note);
            break;
        }
    }

    for (auto index : active_notes_) {
        auto& note = notes_[index];
        if (note.fill != Fill::None) advance_fill(note, now, out);
    }
}

} // namespace rm64::papa
