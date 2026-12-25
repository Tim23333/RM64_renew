#ifndef RM64_PAPA_NOTE_ROUND_H
#define RM64_PAPA_NOTE_ROUND_H

#include "rm64/papa_contacts.h"
#include "rm64/papa_note_match.h"
#include "rm64/papa_note_pose.h"
#include "rm64/papa_hold_release.h"
#include "rm64/papa_hold_path.h"

#include <cstddef>
#include <variant>

namespace rm64::papa {

enum class NoteJudgementKind { Head, Segment, EarlyUp, Outside, Timeout, FillSegment, Slide };

struct PapaDemonstrationTouch {
    ContactAction action;
    std::int32_t origin_note_id; // The note that created the simulated contact.
    std::uint32_t contact_id;
    PapaTouchPoint point;
};

enum class PapaDemonstrationGuideKind { BeforeTouch, Follow, Slide, Release };

struct PapaDemonstrationGuide {
    PapaDemonstrationGuideKind kind;
    std::int32_t stage_clock_ms, note_id, duration_ms;
    bool use_link_actor;
    std::uint32_t direction;
    float x, y;
};

using PapaDemonstrationEvent = std::variant<PapaDemonstrationTouch, PapaDemonstrationGuide>;

struct NoteJudgement {
    std::int32_t note_id;
    std::optional<std::uint32_t> contact_id;
    std::int32_t stage_clock_ms;
    std::int32_t segment; // Zero for head and timeout. Last emitted segment on a break.
    NoteJudgementKind kind;
    rm64_papa_184_judgement_input grades;
    std::int32_t timing_offset_ms = 0; // Signed submission argument in the original stage.
    std::size_t note_index = 0; // Internal chart entry. Distinct from the authored ID.

    bool counts_for_chart() const {
        return kind != NoteJudgementKind::Segment && kind != NoteJudgementKind::FillSegment;
    }
};

struct PapaHitFx {
    std::uint32_t resource_uid = 0;
    float scale = 0;
    std::int32_t rotation_degrees = 0;
    std::uint32_t repeat_after_ms = 0;
};

enum class PapaNoteSoundAction { Play, Stop };

struct PapaNoteSound {
    PapaNoteSoundAction action;
    std::int32_t stage_clock_ms, note_id;
    std::uint32_t sound_id;
};

struct PapaRoleNotice {
    std::int32_t stage_clock_ms, note_id, segment;
    std::uint32_t code;
};

struct HoldCharges {
    std::int32_t property_10; // config +0x28, permits long-note fill
    std::int32_t property_13; // config +0x1C, permits tail fill
    std::int32_t property_17; // config +0x20, used before property 13 at the tail
};

enum class PapaNoteState { Open, Held, Closed };

struct PapaNoteView {
    const MdeNote& note;
    PapaNotePose pose;
    PapaNoteState state;
    std::int32_t segment;
    std::optional<std::uint32_t> primary_contact;
    const PapaHoldPath* path;
    PapaPathClip clip;
    std::optional<PapaNoteLinkMesh> link_mesh;
    std::optional<PapaNoteLinkProjection> frozen_link_projection;
};

struct PapaContactView {
    std::uint32_t id;
    PapaTouchPoint point;
    std::int32_t down_clock_ms, last_match_clock_ms;
    PapaTouchPoint last_match_point;
    bool active;
    std::optional<std::int32_t> matched_note;
};

// Publish synchronously so the result policy sees the original charge values
// and can consume shared counters before the next event is processed.
class NoteJudgementSink {
public:
    using Publish = void (*)(void*, const NoteJudgement&, HoldCharges&);
    using PublishSound = void (*)(void*, const PapaNoteSound&);
    using PublishRoleNotice = void (*)(void*, const PapaRoleNotice&);

    NoteJudgementSink(void* context, Publish publish, PublishSound publish_sound = nullptr,
                      PublishRoleNotice publish_role_notice = nullptr)
        : context_(context), publish_(publish), publish_sound_(publish_sound),
          publish_role_notice_(publish_role_notice) {}
    NoteJudgementSink(std::vector<NoteJudgement>& events)
        : NoteJudgementSink(&events, [](void* context, const NoteJudgement& event, HoldCharges&) {
            static_cast<std::vector<NoteJudgement>*>(context)->push_back(event);
        }) {}

    void operator()(const NoteJudgement& event, HoldCharges& charges) const {
        publish_(context_, event, charges);
    }
    void sound(const PapaNoteSound& event) const {
        if (publish_sound_) publish_sound_(context_, event);
    }
    void role_notice(const PapaRoleNotice& event) const {
        if (publish_role_notice_) publish_role_notice_(context_, event);
    }

private:
    void* context_;
    Publish publish_;
    PublishSound publish_sound_;
    PublishRoleNotice publish_role_notice_;
};

// Native-order replay of Tap, Slide, Hold and LongSlide notes. Events are raw
// submissions, before role adjustment, scoring, or presentation.
class PapaNoteRound {
public:
    enum class Purpose { Gameplay, AutomaticReplay };
    explicit PapaNoteRound(std::vector<MdeNote> notes, HoldCharges charges, Purpose purpose = Purpose::Gameplay);
    bool automatic_replay() const { return purpose_ == Purpose::AutomaticReplay; }

    // Input and frame functions accept the original stage-clock domain.
    // A delayed Slide UP can grade using the effective property at release.
    bool input(ContactAction action, std::uint32_t id, PapaTouchPoint point,
               std::int32_t stage_clock_ms, PapaTimingProperty property,
               NoteJudgementSink out);
    void frame(std::int32_t stage_clock_ms, const MdeCameraPose& camera,
               PapaTimingProperty property, NoteJudgementSink out,
               std::vector<PapaDemonstrationEvent>* demonstration = nullptr);
    // Native actor updates run after feedback and after the stage clock advances.
    void refresh_note_cues(std::int32_t advanced_stage_clock_ms);
    void refresh_link_projections(const MdeCameraPose& camera, std::int32_t stage_clock_ms);
    std::int32_t actor_stage_clock(std::int32_t stage_clock_ms) const {
        return actor_stage_clock_.value_or(stage_clock_ms);
    }
    std::optional<std::int32_t> slide_uv_clock() const { return slide_uv_clock_; }
    void set_slide_uv_clock(std::optional<std::int32_t> previous) { slide_uv_clock_ = previous; }
    const HoldCharges& charges() const { return charges_; }
    std::size_t admission_cursor() const { return admission_cursor_; }
    std::size_t active_note_count() const { return active_notes_.size(); }
    PapaNoteView active_note_at(std::size_t active_index, std::int32_t stage_clock_ms) const;
    MdePoint feedback_anchor(std::size_t note_index, std::int32_t stage_clock_ms) const;
    PapaHitFx hit_fx(std::size_t note_index, std::int32_t adjusted_grade) const;
    std::size_t contact_count() const { return touches_.size(); }
    PapaContactView contact_at(std::size_t index) const;
    const PapaHoldPath* active_path(std::int32_t note_id) const;
    static std::int64_t note_pose_clock(std::int32_t stage_clock_ms);

private:
    using State = PapaNoteState;
    enum class Fill { None, Long, Tail };

    struct NoteState {
        MdeNote note;
        std::vector<std::uint32_t> slots;
        std::optional<PapaHoldPath> path;
        std::optional<PapaNoteLinkMesh> link_mesh;
        std::int32_t segment = 0;
        State state = State::Open;
        Fill fill = Fill::None;
        bool queued = false;
        bool cue_replaced = false;
        bool link_visible = false;
        bool link_projection_frozen = false;
        // The sprite constructor starts at (0,0) with unit scale and opaque white.
        PapaNoteLinkProjection link_projection{0, 0, 1.0f, 255};
        std::optional<std::uint32_t> demonstration_id = std::nullopt;

        MdePoint head_at(std::int32_t stage_clock_ms) const;
        void hide_long_slide_link();
    };

    struct Touch {
        std::uint32_t id;
        PapaTouchPoint point;
        std::int32_t down_clock_ms;
        std::optional<std::size_t> note;
        std::int32_t matched_clock_ms = 0;
        PapaTouchPoint matched_point{};
        bool active = true;
    };

    void detach(Touch& touch, NoteState& note);
    void publish_judgement(const NoteState& note, NoteJudgement event, NoteJudgementSink out);
    void detach_with_sound(Touch& touch, NoteState& note, std::int32_t now, NoteJudgementSink out);
    bool add_touch(std::uint32_t id, PapaTouchPoint point, std::int32_t now);
    void bind(Touch& touch, std::size_t index, std::int32_t now, NoteJudgementSink out);
    void finish_slide(Touch& touch, NoteState& note, std::int32_t now,
                      PapaTimingProperty property, NoteJudgementSink out);
    void break_hold(NoteState& note, std::optional<std::uint32_t> id, std::int32_t now,
                    NoteJudgementKind reason, NoteJudgementSink out);
    void advance_fill(NoteState& note, std::int32_t now, NoteJudgementSink out);
    void release_demonstration_touch(NoteState& note, std::int32_t now,
                                     std::vector<PapaDemonstrationEvent>& trace);
    void update_demonstration(std::int32_t now, std::int32_t actor_clock, const MdeCameraPose& camera,
                              std::vector<PapaDemonstrationEvent>& trace);

    HoldCharges charges_;
    Purpose purpose_;
    std::vector<NoteState> notes_;
    std::size_t admission_cursor_ = 0;
    std::vector<std::size_t> active_notes_;
    std::vector<Touch> touches_;
    std::optional<std::int32_t> actor_stage_clock_;
    std::optional<std::int32_t> slide_uv_clock_;
    std::uint32_t next_demonstration_id_ = 0;
};

} // namespace rm64::papa

#endif
