#include "rm64/papa_note_round.h"
#include "rm64/papa_note_match.h"
#include "rm64/papa_note_pose.h"
#include "rm64/papa_hold_release.h"
#include "rm64/papa_live_score.h"
#include "rm64/papa_mde.h"
#include "rm64/papa_result_ledger.h"
#include "rm64/papa_session.h"
#include "rm64/papa_session_abi.h"
#include "rm64/papa_timeline.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iterator>
#include <stdexcept>

#define CHECK(e) do { if (!(e)) { std::fprintf(stderr, "%s:%d: %s\n", __FILE__, __LINE__, #e); std::exit(1); } } while (0)

namespace {

using namespace rm64::papa;

// Note's selected PaPa Normal row for 最炫民族风. Original catalog
// projection converts the snapshot's unknown (0) rating into 1.
constexpr rm64_papa_star_setup normal_184_stars{1, 3, 72, 18};
constexpr PapaStarSetup normal_184_native_stars{normal_184_stars.selected_chart_level,
    normal_184_stars.bonus_max_level, normal_184_stars.bonus_points, normal_184_stars.miss_loss};

std::string encode(std::string_view data) {
    constexpr std::string_view alphabet =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    std::string result;
    unsigned bits = 0;
    int count = 0;
    for (unsigned char ch : data) {
        bits = (bits << 8) | ch;
        count += 8;
        while (count >= 6) {
            count -= 6;
            result.push_back(alphabet[(bits >> count) & 63]);
        }
    }
    if (count > 0) {
        result.push_back(alphabet[(bits << (6 - count)) & 63]);
    }
    while (result.size() % 4 != 0) {
        result.push_back('=');
    }
    return result;
}

void rejects(std::string_view input, std::string_view reason) {
    try {
        read_mde(input);
    } catch (const std::runtime_error& error) {
        CHECK(std::string_view(error.what()).find(reason) != std::string_view::npos);
        return;
    }
    CHECK(false);
}

void reader_contract() {
    const std::string xml = R"(<CTimeStream xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:type="CNoteStream">
<mLength> 1.25 </mLength><mStartDelay>0.025</mStartDelay><mSongName>Local &amp; Test</mSongName>
<mJudgeCnt>+0</mJudgeCnt><mBPM>120</mBPM><mChildStreams/>
<mCanvasSize><x>1920</x><y>1280</y></mCanvasSize>
<mDefaultCamSize>320</mDefaultCamSize><mFixCamSize>false</mFixCamSize><mShowBG>true</mShowBG>
<mNotes/><mCamList/><mBPMList>
<CBPMData><mGrid>48</mGrid><mBPM>1.8e2</mBPM><mTick>+1000</mTick></CBPMData>
</mBPMList></CTimeStream>)";
    const MdeChart chart = read_mde(encode(xml + std::string(31, '\0')));
    CHECK(chart.song_name == "Local & Test");
    CHECK(!chart.background_path);
    CHECK(chart.length_seconds == 1.25 && chart.start_delay_seconds == 0.025f);
    CHECK(chart.notes.empty() && chart.camera.empty());
    CHECK(chart.tempo.size() == 1);
    CHECK(chart.tempo[0].grid == 48 && chart.tempo[0].tick_ms == 1000 && chart.tempo[0].bpm == 180);
    CHECK(!sample_mde_camera(chart, 0));
    for (const std::size_t padding : {1u, 2u}) {
        // Vary only the XML's existing trailing zero fill to obtain either Base64 tail.
        const auto zeros = (3 + ((3 - padding) - xml.size() % 3)) % 3;
        const auto padded = encode(xml + std::string(zeros, '\0'));
        CHECK(padded.size() - padded.find('=') == padding);
        CHECK(read_mde(padded + "\r\n").tempo[0].tick_ms == 1000);
        CHECK(read_mde(padded + " \t\r\n").tempo[0].tick_ms == 1000);
        CHECK(read_mde(std::string_view(padded).substr(0, padded.size() - padding)).song_name == "Local & Test");
        rejects(padded.substr(0, padded.size() - padding) + "\n", "Base64 character");
    }
    const auto complete_quartets = encode(xml + std::string((3 - xml.size() % 3) % 3, '\0'));
    CHECK(complete_quartets.find('=') == std::string::npos);
    CHECK(read_mde(complete_quartets + "\n").song_name == "Local & Test");
    CHECK(read_mde(complete_quartets + "\t").song_name == "Local & Test");
    rejects(complete_quartets + "\r\n", "Base64 character");
    const MdeCameraPose camera{{50, 90}, 300};
    const auto top = project_mde_point({50, 390}, camera, 1920, 1280);
    CHECK(std::hypot(top.x - 960, top.y) < 1e-9);
    const auto bottom = project_mde_point({50, -210}, camera, 1920, 1280);
    CHECK(std::hypot(bottom.x - 960, bottom.y - 1280) < 1e-9);
    rejects("AA=A", "Base64 padding");
    rejects("AAA:", "Base64 character");
    rejects("AAAAA", "Base64 length");
    rejects("AA\nA", "Base64 character");
    rejects(encode("<CTimeStream>"), "XML");
    rejects(encode("<CTimeStream/>"), "missing mJudgeCnt");
    rejects(encode("<CTimeStream><mJudgeCnt>+-1</mJudgeCnt></CTimeStream>"), "mJudgeCnt has an invalid value");
    rejects(encode(xml + std::string("\0!", 2)), "embedded NUL");
    std::string malformed = xml;
    malformed.replace(malformed.find("1.25"), 4, "1.25ms");
    rejects(encode(malformed), "mLength has an invalid value");

    std::string extended = xml;
    extended.replace(extended.find("CNoteStream"), std::strlen("CNoteStream"), "EditorRootMetadata");
    extended.replace(extended.find("<mChildStreams/>"), std::strlen("<mChildStreams/>"),
        "<mChildStreams><CTimeStream><mNotes><CNoteBase xsi:type=\"CNoteSingle\"/>"
        "</mNotes></CTimeStream></mChildStreams>");
    extended.replace(extended.find("<mNotes/><mCamList/>"), std::strlen("<mNotes/><mCamList/>"),
        "<mNotes><EditorNoteMetadata/><CNoteBase xsi:type=\"UnknownEditorClass\"/></mNotes>"
        "<mCamList><EditorCameraMetadata/></mCamList>");
    extended.insert(extended.find("<CBPMData>"), "<EditorTempoMetadata/>");
    const auto with_metadata = read_mde(encode(extended));
    CHECK(with_metadata.notes.empty() && with_metadata.camera.empty());
    CHECK(with_metadata.tempo.size() == 1 && with_metadata.tempo[0].tick_ms == 1000);

    std::string no_lists = xml;
    const auto lists = no_lists.find("<mNotes/>");
    no_lists.erase(lists, no_lists.find("</CTimeStream>") - lists);
    const auto empty = read_mde(encode(no_lists));
    CHECK(empty.notes.empty() && empty.tempo.empty() && empty.camera.empty());

    const auto defaults = read_mde(encode("<CTimeStream><mJudgeCnt>1</mJudgeCnt></CTimeStream>"));
    CHECK(defaults.song_name.empty() && defaults.length_seconds == 0 && defaults.start_delay_seconds == 0);
    CHECK(defaults.bpm == 100 && defaults.canvas_size.x == 3840 && defaults.canvas_size.y == 2560);
    const auto partial = read_mde(encode("<CTimeStream><mJudgeCnt>1</mJudgeCnt><mCanvasSize><y>1280</y>"
                                         "</mCanvasSize><mDefaultCamSize>editor</mDefaultCamSize></CTimeStream>"));
    CHECK(partial.canvas_size.x == 3840 && partial.canvas_size.y == 1280);

    const auto without_timeline_metadata = read_mde(encode(R"(<CTimeStream><mJudgeCnt>0</mJudgeCnt>
<mBPMList><CBPMData><mTick>1000</mTick><mBPM>180</mBPM></CBPMData></mBPMList>
<mCamList><CNoteCamData><mTick>1000</mTick><mPos><x>300</x><y>400</y></mPos><mSize>200</mSize>
</CNoteCamData></mCamList></CTimeStream>)"));
    CHECK(!without_timeline_metadata.tempo.at(0).grid);
    const auto& camera_key = without_timeline_metadata.camera.at(0);
    CHECK(!camera_key.id && !camera_key.grid);
    PapaTimelineCursor timeline;
    const auto pose = timeline.advance(without_timeline_metadata, 1000);
    CHECK(pose.bpm == 180 && pose.beat_origin_ms == 1000);
    CHECK(pose.camera.position.x == 300 && pose.camera.position.y == 400 && pose.camera.size == 200);

    const auto slide = read_mde(encode(R"(<CTimeStream>
<mJudgeCnt>1</mJudgeCnt><mNotes><CNoteBase xsi:type="CNoteSlide">
<mIdx>0</mIdx><mTick>1000</mTick><mShowNoteTick>800</mShowNoteTick>
<mPos><x>40</x><y>70</y></mPos><mStartPos><x>40</x><y>70</y></mStartPos>
<mDrawArrow>false</mDrawArrow><mArrowRota>0</mArrowRota><mDrawLink>false</mDrawLink>
<mLinkPos><x>0</x><y>0</y></mLinkPos><mLinkNoteIdx>-1</mLinkNoteIdx>
<mSlideDirection>
    Left
</mSlideDirection></CNoteBase></mNotes></CTimeStream>)"));
    CHECK(slide.notes.at(0).slide_direction == "Left");
    PapaNoteRound slide_round(slide.notes, {});
    const MdeCameraPose slide_camera{{0, 0}, 320};
    std::vector<NoteJudgement> slide_events;
    CHECK(slide_round.input(ContactAction::Down, 4, {-500, 1300}, 1000, 0, slide_events));
    slide_round.frame(1000, slide_camera, 0, slide_events);
    CHECK(slide_round.input(ContactAction::Move, 4, {-550, 1300}, 1010, 0, slide_events));
    slide_round.frame(1040, slide_camera, 0, slide_events);
    CHECK(slide_events.size() == 1 && slide_events[0].kind == NoteJudgementKind::Slide &&
          slide_events[0].grades.raw_grade == 0);

    std::string missing_note_field = xml;
    missing_note_field.replace(missing_note_field.find("<mNotes/>"), std::strlen("<mNotes/>"),
        "<mNotes><CNoteBase xsi:type=\"CNoteSingle\"/></mNotes>");
    rejects(encode(missing_note_field), "missing mIdx");

    const std::string implicit_hold = R"(<CTimeStream xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
<mJudgeCnt>7</mJudgeCnt><mNotes><CNoteBase xsi:type="CNoteLong">
<mIdx>0</mIdx><mTick>1000</mTick><mShowNoteTick>800</mShowNoteTick>
<mPos><x>40</x><y>70</y></mPos><mStartPos><x>40</x><y>70</y></mStartPos>
<mDrawArrow>false</mDrawArrow><mArrowRota>0</mArrowRota><mDrawLink>false</mDrawLink>
<mLinkPos><x>0</x><y>0</y></mLinkPos><mLinkNoteIdx>-1</mLinkNoteIdx>
<mEndTick>1600</mEndTick><mJudgeCnt>7</mJudgeCnt><mTailLength>20</mTailLength>
<mIsHeadFollowType>false</mIsHeadFollowType>
</CNoteBase></mNotes></CTimeStream>)";
    const auto strip_defaults = encode(implicit_hold);
    const auto hold_chart = read_mde(strip_defaults);
    CHECK(hold_chart.notes.size() == 1);
    const auto& hold = hold_chart.notes[0];
    CHECK(hold.in_curve && hold.same_position_previous_id == -1);
    CHECK(hold.tail && hold.tail->points.empty() && !hold.tail->circle && !hold.tail->clockwise);
    rm64_papa_setup setup{1, RM64_PAPA_ORDINARY, 2, 0, {}, {10000, 38, 950, 0, 0}};
    rm64_papa_session* session = nullptr;
    CHECK(rm64_papa_create(&setup, strip_defaults.data(), strip_defaults.size(), &session) == RM64_PAPA_INVALID);
    CHECK(!session);
    auto short_hold = implicit_hold;
    short_hold.insert(short_hold.find("</CNoteBase>"), "<mPoints/>");
    const auto no_controls = encode(short_hold);
    CHECK(rm64_papa_create(&setup, no_controls.data(), no_controls.size(), &session) == RM64_PAPA_INVALID && !session);
    short_hold.replace(short_hold.find("<mPoints/>"), std::strlen("<mPoints/>"),
                       "<mPoints><Vector2><x>40</x><y>70</y></Vector2></mPoints>");
    const auto one_control = encode(short_hold);
    CHECK(rm64_papa_create(&setup, one_control.data(), one_control.size(), &session) == RM64_PAPA_INVALID && !session);

    auto circle_without_direction = implicit_hold;
    circle_without_direction.insert(circle_without_direction.find("</CNoteBase>"),
        "<mIsCircleTail>true</mIsCircleTail><mPoints><Vector2><x>40</x><y>70</y></Vector2>"
        "<Vector2><x>70</x><y>100</y></Vector2></mPoints>");
    rejects(encode(circle_without_direction), "missing mIsCircleClockwise");

    circle_without_direction.insert(circle_without_direction.find("</mPoints>"),
        "<Vector2><x>100</x><y>70</y></Vector2>");
    const auto three_point_arc = read_mde(encode(circle_without_direction));
    const auto& arc = three_point_arc.notes.at(0);
    CHECK(arc.tail && arc.tail->circle && arc.tail->points.size() == 3);
    const PapaHoldPath implicit_arc(arc);
    circle_without_direction.insert(circle_without_direction.find("</CNoteBase>"),
        "<mIsCircleClockwise>true</mIsCircleClockwise>");
    const auto arc_with_flag = read_mde(encode(circle_without_direction));
    const PapaHoldPath flagged_arc(arc_with_flag.notes.at(0));
    CHECK(implicit_arc.points().size() == flagged_arc.points().size());
    for (std::size_t i = 0; i < flagged_arc.points().size(); ++i) {
        CHECK(implicit_arc.points()[i].x == flagged_arc.points()[i].x &&
              implicit_arc.points()[i].y == flagged_arc.points()[i].y);
    }
    auto uninitialized_draw_link = implicit_hold;
    uninitialized_draw_link.erase(uninitialized_draw_link.find("<mDrawLink>"), std::strlen("<mDrawLink>false</mDrawLink>"));
    rejects(encode(uninitialized_draw_link), "missing mDrawLink");
    auto uninitialized_show_tick = implicit_hold;
    uninitialized_show_tick.erase(uninitialized_show_tick.find("<mShowNoteTick>"), std::strlen("<mShowNoteTick>800</mShowNoteTick>"));
    rejects(encode(uninitialized_show_tick), "missing mShowNoteTick");
}

std::string fixture_bytes(const char* path) {
    std::ifstream stream(path, std::ios::binary);
    CHECK(stream.is_open());
    return std::string(std::istreambuf_iterator<char>{stream}, {});
}

MdeChart read_fixture(const char* path) {
    return read_mde(fixture_bytes(path));
}

std::array<unsigned, 4> count_types(const MdeChart& chart) {
    std::array<unsigned, 4> result{};
    for (const auto& note : chart.notes) {
        ++result[static_cast<unsigned>(note.kind)];
    }
    return result;
}

void original_projection(const MdeChart& chart) {
    const auto open_camera = sample_mde_camera(chart, 4749);
    CHECK(open_camera && open_camera->size == chart.camera[2].size);
    const auto upper = project_mde_point(chart.notes[0].position, *open_camera, 1386, 640);
    const auto lower = project_mde_point(chart.notes[1].position, *open_camera, 1386, 640);
    // Measured centers from the original video immediately before the first flash.
    CHECK(std::hypot(upper.x - 511.5, upper.y - 262.0) <= 2.2);
    CHECK(std::hypot(lower.x - 882.5, lower.y - 455.5) <= 2.2);

    CHECK(chart.camera[7].tick_ms == 9473);
    const auto next_camera = sample_mde_camera(chart, 9473);
    CHECK(next_camera);
    const auto next_upper = project_mde_point(chart.notes[2].position, *next_camera, 1386, 640);
    const auto next_lower = project_mde_point(chart.notes[3].position, *next_camera, 1386, 640);
    CHECK(std::hypot(next_upper.x - 310.5, next_upper.y - 199.5) <= 4.5);
    CHECK(std::hypot(next_lower.x - 313.0, next_lower.y - 567.5) <= 4.5);

    const auto physical_upper = project_mde_point(chart.notes[0].position, *open_camera, 2772, 1280);
    CHECK(std::hypot(physical_upper.x - 2 * upper.x, physical_upper.y - 2 * upper.y) < 1e-9);
}

void original_camera_motion(const MdeChart& chart) {
    const auto midpoint = sample_mde_camera(chart, 4808);
    CHECK(midpoint && midpoint->size == 291.7f);
    CHECK(midpoint->position.x == (static_cast<double>(836.26355f) + 835.1154f) * 0.5);
    CHECK(!sample_mde_camera(chart, chart.camera.front().tick_ms - 1));
    CHECK(!sample_mde_camera(chart, chart.camera.back().tick_ms + 1));

    struct Observation {
        double elapsed_audio_ms;
        double upper_x;
        double lower_x;
    };
    constexpr Observation holdout[]{
        {4795.255, 509, 894},
        {6152.0, 564, 885},
        {7201.566, 573, 890},
        {8300.2, 565, 903},
    };
    // The phase is fitted from separate calibration frames and is test data.
    constexpr double capture_phase_ms = 74;
    double error_squared = 0;
    for (const auto& frame : holdout) {
        const auto camera = sample_mde_camera(chart, frame.elapsed_audio_ms + capture_phase_ms);
        CHECK(camera);
        const auto upper = project_mde_point(chart.notes[0].position, *camera, 1386, 640);
        const auto lower = project_mde_point(chart.notes[1].position, *camera, 1386, 640);
        const double a = upper.x - frame.upper_x;
        const double b = lower.x - frame.lower_x;
        error_squared += a * a + b * b;
    }
    CHECK(std::sqrt(error_squared / 8) < 1.6);
}

void original_hold_release_positions(const MdeNote& note) {
    struct ExpectedRelease {
        std::int32_t stage_clock_ms;
        std::int32_t segment;
        HoldReleaseZone zone;
    };
    constexpr ExpectedRelease cases[]{
        {4633, 0, HoldReleaseZone::Early},
        {4749, 1, HoldReleaseZone::Early},
        {5249, 7, HoldReleaseZone::Early},
        {8258, 45, HoldReleaseZone::Early},
        {8259, 46, HoldReleaseZone::TailWindow},
        {8414, 47, HoldReleaseZone::TailWindow},
        {8415, 48, HoldReleaseZone::DetachOnly},
        {8528, 49, HoldReleaseZone::DetachOnly},
    };
    for (const auto& expected : cases) {
        const auto position = sample_hold_release(note, expected.stage_clock_ms);
        CHECK(position && position->step_ms == 78);
        CHECK(position->segment == expected.segment && position->zone == expected.zone);
    }
}

void hold_release_contract() {
    MdeNote note{};
    note.kind = MdeNoteKind::Hold;
    note.tick_ms = 4749;
    note.tail.emplace();
    note.tail->end_tick_ms = 8528;
    note.tail->judgement_count = 49;
    original_hold_release_positions(note);
    note.kind = MdeNoteKind::LongSlide;
    original_hold_release_positions(note);
    note.tail->judgement_count = 1;
    CHECK(!sample_hold_release(note, 4749));
    note.tail->judgement_count = 49;
    note.tail->end_tick_ms = note.tick_ms + 47;
    CHECK(!sample_hold_release(note, 4749));
    note.kind = MdeNoteKind::Tap;
    CHECK(!sample_hold_release(note, 4749));
}

void fixed_head_geometry_contract() {
    const MdeCameraPose camera{{0, 0}, 320};
    CHECK(note_touch_inside({0, 0}, camera, {629, 320}));
    CHECK(!note_touch_inside({0, 0}, camera, {630, 320}));
    CHECK(!note_touch_inside({0, 0}, camera, {631, 320}));
    CHECK(note_touch_inside({0, 0}, camera, {480, 171}));
    CHECK(!note_touch_inside({0, 0}, camera, {480, 170}));
    CHECK(!note_touch_inside({0, 0}, camera, {570, 440}));
    CHECK(note_touch_inside({0, 0}, camera, {569, 440}));
    CHECK(note_touch_inside({80, 40}, {{0, 0}, 160}, {640, 240}));
}

void original_fixed_head_holds(const MdeChart& chart) {
    // Original Note capture physical points (1020,520) and (1762,909),
    // normalized to the legacy touch grid and truncated.
    constexpr PapaTouchPoint upper_touch{353, 260};
    constexpr PapaTouchPoint lower_touch{610, 454};
    const auto& upper = chart.notes[0];
    const auto& lower = chart.notes[1];
    const auto head_camera = sample_mde_camera(chart, upper.tick_ms);
    CHECK(head_camera);
    CHECK(note_touch_inside(upper.position, *head_camera, upper_touch));
    CHECK(note_touch_inside(lower.position, *head_camera, lower_touch));
    CHECK(!note_touch_inside(upper.position, *head_camera, lower_touch));
    CHECK(!note_touch_inside(lower.position, *head_camera, upper_touch));

    // Original first-pair boundary oracle uses this fractional camera.
    // Truncating the display anchor before hit testing rejects the lower edge at x=762.
    const MdeCameraPose boundary_camera{{836.26355, 645.6537}, 298.7};
    CHECK(note_touch_inside(upper.position, boundary_camera, {206, 262}));
    CHECK(!note_touch_inside(upper.position, boundary_camera, {205, 262}));
    CHECK(note_touch_inside(lower.position, boundary_camera, {762, 455}));
    CHECK(!note_touch_inside(lower.position, boundary_camera, {763, 455}));

    constexpr int32_t property = 80;
    const auto upper_match = try_note_head(upper, upper.position, *head_camera, upper_touch, 4700, 4749, property);
    CHECK(upper_match && upper_match->matched_clock_ms == 4749);
    CHECK(upper_match->grades.raw_grade == 0 && upper_match->grades.candidate_grade == 0);
    CHECK(!try_note_head(upper, upper.position, *head_camera, upper_touch, 4699, 4749, property));
    CHECK(!try_note_head(upper, upper.position, *head_camera, lower_touch, 4700, 4749, property));
    CHECK(!try_note_head(upper, upper.position, *head_camera, upper_touch, 4510, 4510, property));
    auto not_shown = upper;
    not_shown.show_tick_ms = 4750;
    CHECK(!try_note_head(not_shown, not_shown.position, *head_camera, upper_touch, 4749, 4749, property));

    // Explicit stage-clock test vectors, independent of the device audio clock.
    const auto late_match = try_note_head(lower, lower.position, *head_camera, lower_touch, 4909, 4909, property);
    CHECK(late_match && late_match->grades.raw_grade == 2 && late_match->grades.candidate_grade == 2);
    const auto middle_camera = sample_mde_camera(chart, 5997);
    CHECK(middle_camera);
    const auto catch_up = hold_advance(lower, lower.position, *middle_camera, lower_touch,
                                                 late_match->matched_clock_ms, 5997, 0, property);
    CHECK(catch_up && catch_up->segment == 17 && catch_up->new_judgements == 17);
    CHECK(catch_up->grades.raw_grade == 2 && catch_up->grades.candidate_grade == 2);
    CHECK(!hold_advance(lower, lower.position, *middle_camera, lower_touch, 4909, 5997, 17, property));
    CHECK(!hold_advance(lower, lower.position, *middle_camera, upper_touch, 4909, 5997, 0, property));

    for (std::size_t i = 0; i < 2; ++i) {
        const auto& note = chart.notes[i];
        const auto touch = i == 0 ? upper_touch : lower_touch;
        int32_t previous = 0;
        int32_t judgements = 1; // Head output.
        for (int32_t segment = 1; segment <= 48; ++segment) {
            const auto clock = note.tick_ms + (segment - 1) * 78;
            const auto camera = sample_mde_camera(chart, clock);
            CHECK(camera);
            const auto batch = hold_advance(note, note.position, *camera, touch, 4749, clock,
                                                      previous, property);
            CHECK(batch && batch->segment == segment && batch->new_judgements == 1);
            CHECK(batch->grades.raw_grade == 0 && batch->grades.candidate_grade == 0);
            previous = batch->segment;
            judgements += batch->new_judgements;
        }
        CHECK(judgements == 49);
        const auto end_camera = sample_mde_camera(chart, note.tail->end_tick_ms);
        CHECK(end_camera && !hold_advance(note, note.position, *end_camera, touch, 4749,
                                                    note.tail->end_tick_ms, previous, property));
    }
}

void fixed_hold_round_contract(const MdeChart& chart) {
    constexpr PapaTouchPoint upper{353, 260};
    constexpr PapaTouchPoint lower{610, 454};
    constexpr auto down = ContactAction::Down;
    constexpr auto move = ContactAction::Move;
    constexpr auto up = ContactAction::Up;
    const std::vector<MdeNote> pair{chart.notes[0], chart.notes[1]};
    std::vector<NoteJudgement> events;
    const auto frame = [&](PapaNoteRound& round, int32_t clock) {
        const auto camera = sample_mde_camera(chart, clock);
        CHECK(camera);
        round.frame(clock, *camera, 80, events);
    };
    for (const bool lower_first : {false, true}) {
        PapaNoteRound round(pair, {});
        CHECK(round.input(down, lower_first ? 17 : 7, lower_first ? lower : upper, 4749, 80, events));
        CHECK(round.input(down, lower_first ? 7 : 17, lower_first ? upper : lower, 4749, 80, events));
        CHECK(events.empty());
        frame(round, 4749);
        CHECK(events.size() == 2 && events[0].kind == NoteJudgementKind::Head);
        for (int32_t segment = 1; segment <= 48; ++segment) {
            frame(round, 4750 + (segment - 1) * 78);
            CHECK(events.size() == static_cast<std::size_t>(2 * (segment + 1)));
        }
        for (std::size_t i = 0; i < events.size(); ++i) {
            const bool is_lower = (i % 2 != 0) != lower_first;
            CHECK(events[i].note_id == (is_lower ? 1 : 0));
            CHECK(events[i].contact_id == (is_lower ? 17u : 7u));
            CHECK(events[i].segment == static_cast<int32_t>(i / 2));
            CHECK(events[i].grades.raw_grade == 0 && events[i].grades.candidate_grade == 0);
        }
        frame(round, 8493);
        CHECK(round.input(up, 7, upper, 8528, 80, events));
        CHECK(round.input(up, 17, lower, 8528, 80, events));
        CHECK(events.size() == 98);
        events.clear();
    }

    for (const auto action : {up, move}) {
        PapaNoteRound round(pair, {});
        CHECK(round.input(down, 7, upper, 4749, 80, events));
        CHECK(round.input(down, 17, lower, 4749, 80, events));
        frame(round, 4749);
        frame(round, 4750);
        CHECK(round.input(action, 7, {0, 0}, 4905, 80, events));
        frame(round, 4905);
        CHECK(events.size() == 7);
        CHECK(events[4].kind == (action == up ? NoteJudgementKind::EarlyUp : NoteJudgementKind::Outside));
        CHECK(events[4].note_id == 0 && events[4].contact_id == 7 && events[4].grades.raw_grade == 3);
        CHECK(events[5].note_id == 1 && events[5].segment == 2);
        CHECK(events[6].note_id == 1 && events[6].segment == 3);
        frame(round, 4983);
        CHECK(events.size() == 8 && events[7].note_id == 1);
        events.clear();
    }

    PapaNoteRound late(pair, {});
    frame(late, 4749);
    CHECK(late.input(down, 7, upper, 4909, 80, events));
    frame(late, 4909);
    CHECK(events.size() == 1 && events[0].kind == NoteJudgementKind::Head);
    CHECK(events[0].grades.raw_grade == 2);
    frame(late, 4949);
    CHECK(events.size() == 4 && events.back().kind == NoteJudgementKind::Segment);
    CHECK(events.back().grades.raw_grade == 2);
    CHECK(late.input(down, 17, lower, 4950, 80, events));
    frame(late, 4950);
    CHECK(events.size() == 5 && events[4].kind == NoteJudgementKind::Timeout);
    CHECK(events[4].note_id == 1 && !events[4].contact_id && events[4].grades.raw_grade == 3);
    frame(late, 5060);
    CHECK(events.size() == 6 && events.back().note_id == 0);
    events.clear();

    PapaNoteRound fill(pair, {1, 0, 0});
    frame(fill, 4749);
    frame(fill, 4950);
    CHECK(fill.charges().property_10 == 0);
    CHECK(events.size() == 5 && events[0].kind == NoteJudgementKind::Timeout);
    CHECK(events[0].note_id == 1 && !events[0].contact_id);
    for (std::size_t i = 1; i < events.size(); ++i) {
        CHECK(events[i].note_id == 0 && events[i].kind == NoteJudgementKind::FillSegment);
        CHECK(events[i].segment == static_cast<int32_t>(i - 1));
        CHECK(events[i].grades.raw_grade == 1 && events[i].grades.candidate_grade == 2);
    }
    events.clear();

    PapaNoteRound shared_slot({pair[0]}, {});
    CHECK(shared_slot.input(down, 7, upper, 4749, 80, events));
    CHECK(shared_slot.input(down, 17, upper, 4749, 80, events));
    frame(shared_slot, 4749);
    CHECK(events.size() == 1 && events[0].contact_id == 7);
    CHECK(shared_slot.input(up, 17, upper, 4750, 80, events));
    CHECK(events.size() == 1);
    frame(shared_slot, 4750);
    CHECK(events.size() == 2 && events[1].contact_id == 7);
    events.clear();

    PapaNoteRound promoted(pair, {});
    CHECK(promoted.input(down, 7, upper, 4749, 80, events));
    CHECK(promoted.input(down, 17, lower, 4749, 80, events));
    frame(promoted, 4749);
    CHECK(promoted.input(down, 27, upper, 4839, 80, events));
    frame(promoted, 4839);
    CHECK(promoted.input(down, 37, upper, 4965, 80, events));
    frame(promoted, 4965);
    CHECK(promoted.active_note_at(0, 4965).primary_contact == 7);
    events.clear();
    CHECK(promoted.input(up, 7, upper, 5049, 80, events));
    CHECK(promoted.active_note_at(0, 5049).primary_contact == 37);
    frame(promoted, 5049);
    CHECK(events.size() == 3);
    CHECK(events[0].kind == NoteJudgementKind::EarlyUp && events[0].contact_id == 7);
    CHECK(events[1].kind == NoteJudgementKind::Segment && events[1].contact_id == 37);
    CHECK(events[1].note_id == 0 && events[1].segment == 4 && events[1].timing_offset_ms == 216);
    CHECK(events[1].grades.raw_grade == 3 && events[1].grades.candidate_grade == 3);
    CHECK(events[2].note_id == 1 && events[2].contact_id == 17 && events[2].segment == 4);
    CHECK(events[2].grades.raw_grade == 0 && events[2].grades.candidate_grade == 0);
    events.clear();

    PapaNoteRound tail({pair[0]}, {0, 1, 1});
    CHECK(tail.input(down, 7, upper, 4749, 80, events));
    frame(tail, 4749);
    frame(tail, 8414);
    CHECK(events.size() == 48);
    CHECK(tail.input(up, 7, upper, 8414, 80, events));
    CHECK(events.size() == 48);
    CHECK(tail.charges().property_17 == 1);
    frame(tail, 8415);
    CHECK(events.size() == 49 && events.back().kind == NoteJudgementKind::FillSegment);
    CHECK(events.back().segment == 48 && !events.back().contact_id);
    CHECK(tail.charges().property_17 == 0 && tail.charges().property_13 == 1);
}

void hold_native_trace(const MdeChart& chart, bool follow, bool include_sound, bool include_ownership) {
    const std::vector<MdeNote> pair{chart.notes[0], chart.notes[1]};
    MdeCameraPose camera{{836.26355, 645.6537}, 298.7};
    std::puts("case\tstage_ms\tnote\tcontact\tsegment\treason\traw\tcandidate\tcounted\toffset_ms");
    int previous_case = -1;
    std::optional<PapaNoteRound> round;
    int scenario, now, id, x, y;
    char action;
    struct TraceOutput {
        int scenario;
        bool include_sound;
        bool include_role_notices;
    } trace{};
    const auto print_judgement = [](void* context, const NoteJudgement& event, HoldCharges&) {
        constexpr std::array<const char*, 7> reasons{
            "head", "segment", "early_up", "outside", "timeout", "fill", "slide",
        };
        const auto contact = event.contact_id ? static_cast<int>(*event.contact_id) : -1;
        std::printf("%d\t%d\t%d\t%d\t%d\t%s\t%d\t%d\t%d\t%d\n",
                    static_cast<TraceOutput*>(context)->scenario, event.stage_clock_ms,
                    event.note_id, contact, event.segment,
                    reasons[static_cast<std::size_t>(event.kind)],
                    event.grades.raw_grade, event.grades.candidate_grade,
                    event.counts_for_chart(), event.timing_offset_ms);
    };
    const auto print_sound = [](void* context, const PapaNoteSound& event) {
        const auto& trace = *static_cast<TraceOutput*>(context);
        if (!trace.include_sound) return;
        std::printf("%d\t%d\t%d\tsound\t%s\t%u\n", trace.scenario, event.stage_clock_ms, event.note_id,
                    event.action == PapaNoteSoundAction::Play ? "play" : "stop", event.sound_id);
    };
    const auto print_role_notice = [](void* context, const PapaRoleNotice& event) {
        const auto& trace = *static_cast<TraceOutput*>(context);
        if (!trace.include_role_notices) return;
        std::printf("%d\t%d\t%d\trole_notice\t%d\t%u\n", trace.scenario, event.stage_clock_ms,
                    event.note_id, event.segment, event.code);
    };
    const NoteJudgementSink sink{&trace, print_judgement, print_sound, print_role_notice};
    while (std::scanf("%d %c %d %d %d %d", &scenario, &action, &now, &id, &x, &y) == 6) {
        if (action == 'I') {
            CHECK(scenario != previous_case);
            const HoldCharges charges{id, x, y};
            if (follow) {
                const auto selected = std::find_if(chart.notes.begin(), chart.notes.end(),
                    [now](const MdeNote& note) { return note.id == now; });
                CHECK(selected != chart.notes.end() && selected->tail);
                camera = {selected->position, 320};
                round.emplace(std::vector<MdeNote>{*selected}, charges);
            } else {
                camera.size = 298.7;
                round.emplace(pair, charges);
            }
            previous_case = scenario;
            continue;
        }
        CHECK(round && scenario == previous_case);
        if (action == 'C') {
            camera.size = id;
            continue;
        }
        trace = {scenario, include_sound, follow || include_ownership};
        if (action == 'F') {
            round->frame(now, camera, 80, sink);
        } else {
            CHECK(action == 'D' || action == 'M' || action == 'U');
            const auto kind = action == 'D' ? ContactAction::Down
                            : action == 'M' ? ContactAction::Move : ContactAction::Up;
            const PapaTouchPoint point{static_cast<int16_t>(x), static_cast<int16_t>(y)};
            CHECK(round->input(kind, static_cast<uint32_t>(id), point, now, 80, sink));
        }
        if (include_ownership && (action == 'F' || action == 'U')) {
            std::printf("%d\t%d\t-\townership\t%c\t", scenario, now, action);
            for (std::size_t i = 0; i < round->contact_count(); ++i) {
                const auto view = round->contact_at(i);
                std::printf("%s%u:%d:%d:%d:%d:%d:%d:%d:%d", i ? "," : "", view.id, view.active,
                            view.matched_note.value_or(-1), view.down_clock_ms, view.last_match_clock_ms,
                            view.point.x, view.point.y, view.last_match_point.x, view.last_match_point.y);
            }
            std::putchar('\t');
            for (std::size_t i = 0; i < round->active_note_count(); ++i) {
                const auto view = round->active_note_at(i, now);
                const auto primary = view.primary_contact ? static_cast<int>(*view.primary_contact) : -1;
                std::printf("%s%d:%d:%d:%d", i ? "," : "", view.note.id, static_cast<int>(view.state),
                            view.segment, primary);
            }
            std::putchar('\n');
        }
    }
}

void active_queue_trace() {
    constexpr MdeCameraPose camera{{0, 0}, 320};
    std::puts("case\tstage_ms\tadmission_cursor\tactive_id_and_state\ttimeouts");
    int scenario, note_count, frame_count;
    while (std::scanf("%d %d %d", &scenario, &note_count, &frame_count) == 3) {
        CHECK(note_count > 0 && note_count <= 512 && frame_count > 0 && frame_count <= 4096);
        std::vector<MdeNote> notes(note_count);
        for (auto& note : notes) {
            int kind, end;
            CHECK(std::scanf("%d %d %d %d %d", &kind, &note.id, &note.show_tick_ms, &note.tick_ms, &end) == 5);
            CHECK(kind >= 0 && kind <= 3);
            note.kind = static_cast<MdeNoteKind>(kind);
            if (note.kind == MdeNoteKind::Hold || note.kind == MdeNoteKind::LongSlide) {
                note.tail = MdeTail{0, end, 2, 100, false, false, false, {{0, 0}, {100, 0}}};
            }
        }
        PapaNoteRound round(std::move(notes), {});
        std::vector<NoteJudgement> judgements;
        for (int frame = 0; frame < frame_count; ++frame) {
            int now;
            CHECK(std::scanf("%d", &now) == 1);
            judgements.clear();
            round.frame(now, camera, 0, judgements);
            std::printf("%d\t%d\t%zu\t", scenario, now, round.admission_cursor());
            for (std::size_t i = 0; i < round.active_note_count(); ++i) {
                const auto actor = round.active_note_at(i, now);
                std::printf("%s%d:%d", i == 0 ? "" : ",", actor.note.id, static_cast<int>(actor.state));
            }
            std::putchar('\t');
            for (std::size_t i = 0; i < judgements.size(); ++i) {
                CHECK(judgements[i].kind == NoteJudgementKind::Timeout && judgements[i].grades.raw_grade == 3);
                std::printf("%s%d", i == 0 ? "" : ",", judgements[i].note_id);
            }
            std::putchar('\n');
        }
    }
}

void mixed_long_note_retirement(std::string_view bytes) {
    constexpr MdeCameraPose camera{{0, 0}, 320};
    const auto chart = read_mde(bytes);
    const std::vector<MdeNote> pair{chart.notes.at(85), chart.notes.at(86)};
    CHECK(pair[0].id == 85 && pair[0].kind == MdeNoteKind::LongSlide);
    CHECK(pair[1].id == 86 && pair[1].kind == MdeNoteKind::Hold);

    PapaNoteRound round(pair, {});
    std::vector<NoteJudgement> judgements;
    round.frame(120, camera, 0, judgements);
    round.frame(45588, camera, 0, judgements);
    CHECK(round.active_note_count() == 2 && judgements.empty());

    // Deliberately cross both chart tail times in one update. The original
    // registers both head timeouts before retiring only the first actor.
    round.frame(47168, camera, 0, judgements);
    CHECK(judgements.size() == 2);
    for (std::size_t i = 0; i < pair.size(); ++i) {
        const auto& event = judgements[i];
        CHECK(event.note_id == pair[i].id && event.stage_clock_ms == 47168);
        CHECK(event.kind == NoteJudgementKind::Timeout && event.grades.raw_grade == 3);
    }
    CHECK(round.active_note_count() == 1);
    const auto remaining = round.active_note_at(0, 47168);
    CHECK(remaining.note.id == 86 && remaining.state == PapaNoteState::Closed);

    round.frame(47168, camera, 0, judgements);
    CHECK(round.active_note_count() == 0 && judgements.size() == 2);
}

void fixed_hold_score_replay(const MdeChart& chart, bool print_trace) {
    constexpr PapaTouchPoint points[]{{353, 260}, {610, 454}};
    constexpr int32_t head = 4749;
    const std::vector<MdeNote> pair{chart.notes[0], chart.notes[1]};
    struct Scenario {
        const char* name;
        int32_t lower_delay_ms;
        int release_note;
        bool lower_first;
        bool zero_input;
        int32_t final_score;
        uint32_t amazing;
        uint32_t great;
        int32_t remaining;
    };
    constexpr Scenario scenarios[]{
        {"dual-cat-static", 0, -1, false, false, 1176, 98, 0, 12},
        {"dual-cat-swap-order", 0, -1, true, false, 1176, 98, 0, 12},
        {"dual-cat-early", 0, 0, false, false, 689, 57, 1, 11},
        {"dual-cat-early-lower", 0, 1, false, false, 689, 57, 1, 11},
        {"dual-cat-zero", 0, -1, false, true, 10, 0, 2, 10},
        {"dual-cat-delay-160", 160, -1, false, false, 833, 49, 49, 12},
        {"dual-cat-delay-320", 320, -1, false, false, 593, 49, 1, 11},
    };
    if (print_trace) {
        std::puts("case\tstage_ms\tnote\tsegment\traw\tcandidate\tgrade\tcombo\tscore_before\tscore\tprotection_before\tprotection");
    }
    for (const auto& item : scenarios) {
        PapaNoteRound round(pair, {});
        PapaResultLedger ledger({10000, 55, 950, 0, 0});
        const auto& score = ledger.live();
        int32_t protection = 12;
        std::vector<NoteJudgement> events;
        const auto input = [&](ContactAction action, int note, int32_t now) {
            CHECK(round.input(action, note == 0 ? 7u : 17u, points[note], now, 80, events));
        };
        for (int32_t now = head; now <= pair[0].tail->end_tick_ms; ++now) {
            if (!item.zero_input) {
                if (item.lower_first && now == head) input(ContactAction::Down, 1, now);
                if (now == head) input(ContactAction::Down, 0, now);
                if (!item.lower_first && now == head + item.lower_delay_ms) input(ContactAction::Down, 1, now);
                if (item.release_note >= 0 && now == 5274) input(ContactAction::Up, item.release_note, now);
            }
            const auto camera = sample_mde_camera(chart, now);
            CHECK(camera);
            round.frame(now, *camera, 80, events);
            for (const auto& event : events) {
                const auto score_before = score.score;
                const auto protection_before = protection;
                const auto adjusted = apply_miss_protection(event.grades, protection);
                const bool counted = event.kind != NoteJudgementKind::Segment &&
                                     event.kind != NoteJudgementKind::FillSegment;
                CHECK(ledger.submit(adjusted.grade, counted, false));
                if (print_trace) {
                    std::printf("%s\t%d\t%d\t%d\t%d\t%d\t%d\t%u\t%d\t%d\t%d\t%d\n", item.name,
                                event.stage_clock_ms, event.note_id, event.segment,
                                event.grades.raw_grade, event.grades.candidate_grade, adjusted.grade, score.combo,
                                score_before, score.score, protection_before, protection);
                }
                if (event.kind == NoteJudgementKind::EarlyUp) {
                    CHECK(score_before == 192 && score.score == 197 && score.combo == 17);
                    CHECK(protection_before == 12 && protection == 11);
                }
            }
            events.clear();
        }
        CHECK(score.score == item.final_score && protection == item.remaining);
        CHECK(score.amazing == item.amazing && score.great == item.great);
        CHECK(score.perfect == 0 && score.miss == 0);
        CHECK(score.max_combo == item.amazing + item.great);
    }
}

void tap_round_contract(const MdeChart& chart) {
    const auto& first = chart.notes[2];
    const auto& next = chart.notes[3];
    CHECK(first.kind == MdeNoteKind::Tap && next.kind == MdeNoteKind::Tap);
    CHECK(first.tick_ms == 9473 && next.tick_ms == 10418);
    std::vector<NoteJudgement> events;
    const auto frame = [&](PapaNoteRound& round, int32_t ms) {
        const auto camera = sample_mde_camera(chart, ms);
        CHECK(camera);
        round.frame(ms, *camera, 80, events);
    };
    const auto point = [&](const MdeNote& note, int32_t ms) -> PapaTouchPoint {
        const auto camera = sample_mde_camera(chart, ms);
        CHECK(camera);
        const auto projected = project_mde_point(note.position, *camera, 960, 640);
        return {static_cast<int16_t>(projected.x), static_cast<int16_t>(projected.y)};
    };

    PapaNoteRound mixed({chart.notes[0], chart.notes[1], first, next}, {});
    CHECK(mixed.input(ContactAction::Down, 7, {353, 260}, 4749, 80, events));
    CHECK(mixed.input(ContactAction::Down, 17, {610, 454}, 4749, 80, events));
    frame(mixed, 4749);
    for (int32_t segment = 1; segment <= 48; ++segment) {
        frame(mixed, 4750 + (segment - 1) * 78);
    }
    CHECK(mixed.input(ContactAction::Up, 7, {}, 8528, 80, events));
    CHECK(mixed.input(ContactAction::Up, 17, {}, 8528, 80, events));
    CHECK(events.size() == 98);
    CHECK(mixed.input(ContactAction::Down, 7, point(first, 9473), 9473, 80, events));
    frame(mixed, 9473);
    CHECK(events.size() == 99 && events.back().note_id == 2);
    CHECK(events.back().kind == NoteJudgementKind::Head && events.back().grades.raw_grade == 0);
    CHECK(mixed.input(ContactAction::Up, 7, {}, 9480, 80, events));
    CHECK(mixed.input(ContactAction::Down, 7, point(next, 10418), 10418, 80, events));
    frame(mixed, 10418);
    CHECK(events.size() == 100 && events.back().note_id == 3 && events.back().grades.raw_grade == 0);
    events.clear();

    auto overlapping = first;
    overlapping.id = next.id;
    PapaNoteRound shared_center({first, overlapping}, {});
    const auto touch = point(first, 9473);
    CHECK(shared_center.input(ContactAction::Down, 7, touch, 9473, 80, events));
    frame(shared_center, 9473);
    CHECK(events.size() == 1 && events[0].note_id == 2);
    CHECK(shared_center.input(ContactAction::Move, 7, touch, 9474, 80, events));
    frame(shared_center, 9474);
    CHECK(events.size() == 1); // Same contact, still inside the 49 ms window.
    CHECK(shared_center.input(ContactAction::Up, 7, {}, 9475, 80, events));
    CHECK(shared_center.input(ContactAction::Down, 7, touch, 9476, 80, events));
    frame(shared_center, 9476);
    CHECK(events.size() == 2 && events.back().note_id == 3);
    events.clear();

    PapaNoteRound deadline({first}, {1, 0, 0});
    frame(deadline, 9473);
    CHECK(deadline.input(ContactAction::Down, 7, point(first, 9673), 9673, 80, events));
    frame(deadline, 9673);
    CHECK(events.size() == 1 && events[0].kind == NoteJudgementKind::Head);
    CHECK(events[0].grades.raw_grade == 2 && events[0].grades.candidate_grade == 2);
    events.clear();

    PapaNoteRound expired({first}, {1, 0, 0});
    frame(expired, 9473);
    CHECK(expired.input(ContactAction::Down, 7, point(first, 9674), 9674, 80, events));
    frame(expired, 9674);
    frame(expired, 9675);
    CHECK(events.size() == 1 && events[0].kind == NoteJudgementKind::Timeout);
    CHECK(events[0].note_id == 2 && !events[0].contact_id && events[0].grades.raw_grade == 3);
    CHECK(expired.charges().property_10 == 1);
}

bool is_follow_hold(const MdeNote& note) {
    return note.kind == MdeNoteKind::Hold && note.tail->head_follow == true;
}

void follow_hold_contract(const MdeChart& chart, bool long_slide) {
    std::size_t note_count = 0;
    std::size_t event_count = 0;
    for (const auto& note : chart.notes) {
        if (long_slide ? note.kind != MdeNoteKind::LongSlide : !is_follow_hold(note)) continue;
        ++note_count;
        const PapaHoldPath path(note);
        const auto start = note.tick_ms;
        const auto end = note.tail->end_tick_ms;
        const auto measure = [&](int32_t now, MdePoint world) -> PapaTouchPoint {
            const auto camera = sample_mde_camera(chart, now);
            CHECK(camera);
            const auto point = project_mde_point(world, *camera, 960, 640);
            return {static_cast<int16_t>(point.x), static_cast<int16_t>(point.y)};
        };
        const auto frame = [&](PapaNoteRound& round, int32_t now, std::vector<NoteJudgement>& events) {
            const auto camera = sample_mde_camera(chart, now);
            CHECK(camera);
            round.frame(now, *camera, 0, events);
        };

        std::vector<NoteJudgement> events;
        PapaNoteRound following({note}, {});
        for (int32_t now = start; now < end; now += 5) {
            const auto action = now == start ? ContactAction::Down : ContactAction::Move;
            CHECK(following.input(action, 17, measure(now, path.head_at(note, now + 50)), now, 0, events));
            frame(following, now, events);
        }
        CHECK(following.input(ContactAction::Up, 17, {}, end, 0, events));
        frame(following, end, events);
        CHECK(events.size() == static_cast<std::size_t>(note.tail->judgement_count));
        for (std::size_t i = 0; i < events.size(); ++i) {
            CHECK(events[i].note_id == note.id && events[i].contact_id == 17);
            CHECK(events[i].segment == static_cast<int32_t>(i));
            CHECK(events[i].kind == (i == 0 ? NoteJudgementKind::Head : NoteJudgementKind::Segment));
            CHECK(events[i].grades.raw_grade == 0 && events[i].grades.candidate_grade == 0);
        }
        event_count += events.size();

        if (long_slide) {
            events.clear();
            PapaNoteRound early({note}, {});
            CHECK(early.input(ContactAction::Down, 17, measure(start, path.head_at(note, start + 50)),
                              start, 0, events));
            frame(early, start, events);
            CHECK(early.input(ContactAction::Up, 17, {}, start + 1, 0, events));
            CHECK(events.size() == 2 && events[0].kind == NoteJudgementKind::Head);
            CHECK(events[1].kind == NoteJudgementKind::EarlyUp && events[1].grades.raw_grade == 3);

            events.clear();
            PapaNoteRound timeout({note}, {});
            frame(timeout, start, events);
            frame(timeout, start + 200, events);
            CHECK(events.empty());
            frame(timeout, start + 201, events);
            CHECK(events.size() == 1 && events[0].kind == NoteJudgementKind::Timeout);
            CHECK(events[0].grades.raw_grade == 3);
        }

        if (note.id != 20) continue;
        // Keep the contact over the old world head as the camera moves.
        events.clear();
        PapaNoteRound fixed({note}, {});
        for (int32_t now = start; now < end; now += 5) {
            const auto action = now == start ? ContactAction::Down : ContactAction::Move;
            CHECK(fixed.input(action, 17, measure(now, note.position), now, 0, events));
            frame(fixed, now, events);
        }
        CHECK(events.front().kind == NoteJudgementKind::Head);
        CHECK(events.back().kind == NoteJudgementKind::Outside);
        CHECK(events.back().grades.raw_grade == 3);
        CHECK(events.back().stage_clock_ms > start && events.back().stage_clock_ms < end);
    }
    CHECK(note_count == (long_slide ? 2 : 4));
    std::printf("PASS_PAPA_184_%s notes=%zu judgements=%zu\n",
                long_slide ? "LONG_SLIDE" : "FOLLOW_HOLD", note_count, event_count);
}

unsigned float_word(float value) {
    unsigned word;
    static_assert(sizeof(word) == sizeof(value));
    std::memcpy(&word, &value, sizeof(value));
    return word;
}

void follow_hold_pose_trace(const MdeChart& chart, bool long_slide) {
    std::puts("note\tclock_ms\tx_bits\ty_bits");
    for (const auto& note : chart.notes) {
        if (long_slide ? note.kind != MdeNoteKind::LongSlide : !is_follow_hold(note)) continue;
        const PapaHoldPath path(note);
        const auto start = note.tick_ms;
        const auto end = note.tail->end_tick_ms;
        const auto span = end - start;
        const std::array<int32_t, 10> times{
            start - 1, start, start + 1, start + 50, start + span / 4, start + span / 2,
            start + 3 * span / 4, end - 1, end, end + 1,
        };
        for (const auto now : times) {
            const auto head = path.head_at(note, now);
            std::printf("%d\t%d\t%08x\t%08x\n", note.id, now,
                        float_word(static_cast<float>(head.x)), float_word(static_cast<float>(head.y)));
        }
    }
}

void chart_path_geometry_trace(const MdeChart& chart, bool ranges = false) {
    if (ranges) {
        std::puts("note\tclock_ms\tbody_first\tbody_count\tsecond_first\tsecond_count");
    } else {
        std::puts("note\titem\ttime_or_index\thead_index\thead_x_bits\thead_y_bits"
                  "\touter_index\touter_x_bits\touter_y_bits");
    }
    for (const auto& note : chart.notes) {
        if (!note.tail || note.tail->points.size() < 2) continue;
        const PapaHoldPath path(note);
        if (!ranges) {
            int index = 0;
            for (const auto point : path.points()) {
                std::printf("%d\tP\t%d\t0\t%08x\t%08x\t0\t0\t0\n", note.id, index++,
                            float_word(static_cast<float>(point.x)), float_word(static_cast<float>(point.y)));
            }
        }
        const auto show = note.show_tick_ms;
        const auto head = note.tick_ms;
        const auto tail = note.tail->end_tick_ms;
        const auto span = tail - head;
        for (const auto now : {show, show + 1, head - 1, head, head + 1, head + 50, head + span / 4,
                              head + span / 2, head + span * 3 / 4, show + span - 1, show + span,
                              show + span + 1, tail - 1, tail, tail + 1}) {
            const auto pose = path.clip_at(note, now);
            if (ranges) {
                const auto draw = path.draw_ranges(note, pose);
                std::printf("%d\t%d\t%lld\t%lld\t%lld\t%lld\n", note.id, now,
                            static_cast<long long>(draw.body.first), static_cast<long long>(draw.body.count),
                            static_cast<long long>(draw.secondary.first), static_cast<long long>(draw.secondary.count));
                continue;
            }
            std::printf("%d\tC\t%d", note.id, now);
            for (const auto cursor : {pose.head, pose.outer}) {
                std::printf("\t%zu\t%08x\t%08x", cursor.sample_index,
                            float_word(static_cast<float>(cursor.position.x)),
                            float_word(static_cast<float>(cursor.position.y)));
            }
            std::putchar('\n');
        }
    }
}

void chart_ribbon_trace(const MdeChart& chart, bool markers = false) {
    std::puts("note\tvertex\tx_bits\ty_bits\tu_bits\tv_bits");
    for (const auto& note : chart.notes) {
        if (!note.tail || note.tail->points.size() < 2) continue;
        const PapaHoldPath path(note);
        std::size_t index = 0;
        for (const auto vertex : markers ? path.hold_markers() : path.ribbon()) {
            std::printf("%d\t%zu\t%08x\t%08x\t%08x\t%08x\n", note.id, index++,
                        float_word(vertex.x), float_word(vertex.y), float_word(vertex.u), float_word(vertex.v));
        }
    }
}

void note_pose_trace(const MdeChart& chart) {
    std::puts("id\tclock_ms\tstate\tcurve\tx_bits\ty_bits\tdraw_bits\tscale_bits");
    int id, now, state, curve;
    while (std::scanf("%d%d%d%d", &id, &now, &state, &curve) == 4) {
        auto note = chart.notes.at(static_cast<std::size_t>(id));
        CHECK(note.id == id);
        note.in_curve = curve != 0;
        const auto pose = sample_papa_note_pose(note, now, state == 0);
        std::printf("%d\t%d\t%d\t%d\t%08x\t%08x\t%08x\t%08x\n", id, now, state, curve,
                    float_word(static_cast<float>(pose.center.x)), float_word(static_cast<float>(pose.center.y)),
                    float_word(pose.draw), float_word(pose.approach_scale));
    }
}

void same_position_trace(const MdeChart& chart) {
    std::puts("source\tprevious\tpose_ms\toverlap\tsource_cue_bits\tprevious_before_bits\tprevious_after_bits\treplaced");
    int index, previous, now, overlap;
    while (std::scanf("%d%d%d%d", &index, &previous, &now, &overlap) == 4) {
        const auto& source_note = chart.notes.at(index);
        auto previous_note = chart.notes.at(previous);
        CHECK(source_note.same_position_previous_id == previous);
        if (overlap) {
            previous_note.show_tick_ms = now - 500;
            previous_note.tick_ms = now + 500;
            if (previous_note.tail) previous_note.tail->end_tick_ms = now + 1000;
        }
        const auto source = sample_papa_note_pose(source_note, now, true);
        const auto before = sample_papa_note_pose(previous_note, now, true);
        const bool replaced = papa_note_replaces_previous_cue(source_note, now);
        const auto after = sample_papa_note_pose(previous_note, now, true, replaced);
        std::printf("%d\t%d\t%d\t%d\t%08x\t%08x\t%08x\t%d\n", index, previous, now, overlap,
                    float_word(source.cue_factor), float_word(before.cue_factor),
                    float_word(after.cue_factor), static_cast<int>(replaced));
    }
}

void same_position_cue_contract() {
    MdeNote previous{};
    previous.kind = MdeNoteKind::Tap;
    previous.id = 18;
    previous.tick_ms = 800;
    previous.same_position_previous_id = -1;
    auto source = previous;
    source.id = 19;
    source.show_tick_ms = 100;
    source.tick_ms = 900;
    source.same_position_previous_id = 0; // Index into chart order, not the note ID.
    PapaNoteRound round({previous, source}, {});
    const MdeCameraPose camera{{0, 0}, 320};
    std::vector<NoteJudgement> events;
    round.frame(350, camera, 0, events);
    CHECK(round.active_note_count() == 2);
    round.refresh_note_cues(350);
    CHECK(round.active_note_at(0, 350).pose.cue_factor == 1.0f);
    CHECK(round.active_note_at(1, 350).pose.cue_factor == 0.0f);
    round.refresh_note_cues(351);
    const auto view = round.active_note_at(0, 351);
    CHECK(view.pose.cue_factor == 0.0f && view.pose.draw == 1.0f);
    CHECK(view.state == PapaNoteState::Open);
    CHECK(round.active_note_at(1, 351).pose.cue_factor == 1.0f / 34.0f);
    round.refresh_note_cues(450);
    CHECK(round.active_note_at(0, 450).pose.cue_factor == 0.0f);
    CHECK(round.active_note_at(1, 450).pose.cue_factor == 1.0f);
    CHECK(events.empty() && round.contact_count() == 0);

    source.same_position_previous_id = 18; // Out of the chart vector.
    PapaNoteRound unrelated({previous, source}, {});
    unrelated.frame(350, camera, 0, events);
    unrelated.refresh_note_cues(351);
    CHECK(unrelated.active_note_at(0, 351).pose.cue_factor == 1.0f);
}

void note_link_trace() {
    MdeNote note{};
    MdeCameraPose camera{};
    float draw_factor;
    while (std::scanf("%lf%lf%lf%lf%lf%lf%lf%f", &note.position.x, &note.position.y,
                      &note.link_position.x, &note.link_position.y, &camera.position.x, &camera.position.y,
                      &camera.size, &draw_factor) == 8) {
        const auto mesh = make_papa_note_link_mesh(note);
        for (const auto point : mesh.offsets) {
            std::printf("%08x,%08x\t", float_word(static_cast<float>(point.x)),
                        float_word(static_cast<float>(point.y)));
        }
        std::printf("%08x,%08x\t", float_word(static_cast<float>(mesh.origin.x)),
                    float_word(static_cast<float>(mesh.origin.y)));
        const auto projection = project_papa_note_link(mesh, camera, draw_factor);
        std::printf("%d,%d\t%08x\t%u\n", projection.x, projection.y, float_word(projection.scale),
                    static_cast<unsigned>(projection.alpha));
    }
}

void note_link_lifecycle_contract() {
    MdeNote note{};
    note.kind = MdeNoteKind::LongSlide;
    note.tick_ms = 1000;
    note.tail = MdeTail{0, 1500, 6, 200, false, false, true, {{0, 0}, {200, 0}}};
    note.draw_link = true;
    note.link_note_id = -1;
    note.link_position = {60, 80};
    const MdeCameraPose camera{{0, 0}, 320};
    std::vector<NoteJudgement> events;

    PapaNoteRound round({note}, {});
    round.frame(1, camera, 0, events);
    CHECK(round.active_note_at(0, 1).link_mesh);
    CHECK(round.input(ContactAction::Down, 0, {480, 320}, 1000, 0, events));
    round.frame(1000, camera, 0, events);
    CHECK(round.active_note_at(0, 1000).state == PapaNoteState::Held);
    CHECK(!round.active_note_at(0, 1000).link_mesh);

    PapaNoteRound timeout({note}, {});
    timeout.frame(1, camera, 0, events);
    timeout.frame(1201, camera, 0, events);
    CHECK(timeout.active_note_at(0, 1201).state == PapaNoteState::Closed);
    CHECK(!timeout.active_note_at(0, 1201).link_mesh);

    note.kind = MdeNoteKind::Tap;
    note.tail.reset();
    note.start_position = {110, 200};
    PapaNoteRound tap({note}, {});
    tap.frame(1, camera, 0, events);
    const auto approach = tap.active_note_at(0, 1);
    CHECK(approach.link_mesh && approach.link_mesh->origin.x == note.position.x);
    CHECK(approach.pose.center.x != approach.link_mesh->origin.x);
    CHECK(tap.input(ContactAction::Down, 1, {480, 320}, 1000, 0, events));
    tap.frame(1000, camera, 0, events);
    CHECK(tap.active_note_at(0, 1000).state == PapaNoteState::Closed);
    CHECK(tap.active_note_at(0, 1000).link_mesh);
    tap.frame(1201, camera, 0, events);
    CHECK(tap.active_note_count() == 0);

    note.draw_link = false;
    PapaNoteRound unlinked({note}, {});
    unlinked.frame(1, camera, 0, events);
    CHECK(!unlinked.active_note_at(0, 1).link_mesh);
}

void short_hold_path_contract(bool trace_frames = false) {
    const rm64_papa_setup setup{1, RM64_PAPA_ORDINARY, 2, 0, {}, {10000, 38, 950, 0, 18}};
    const auto chart_bytes = [](const char* type, const char* follow, int last_x) {
        return encode(std::string(R"(<CTimeStream xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
<mJudgeCnt>7</mJudgeCnt><mNotes><CNoteBase xsi:type=")") + type + R"(">
<mIdx>0</mIdx><mTick>1000</mTick><mShowNoteTick>800</mShowNoteTick>
<mPos><x>40</x><y>70</y></mPos><mStartPos><x>40</x><y>70</y></mStartPos>
<mDrawArrow>false</mDrawArrow><mArrowRota>0</mArrowRota><mDrawLink>false</mDrawLink>
<mLinkPos><x>0</x><y>0</y></mLinkPos><mLinkNoteIdx>-1</mLinkNoteIdx>
<mNoteInCurve>false</mNoteInCurve><mSamePosPreNoteIdx>-1</mSamePosPreNoteIdx>
<mEndTick>1600</mEndTick><mJudgeCnt>7</mJudgeCnt><mTailLength>20</mTailLength>
<mIsCircleTail>false</mIsCircleTail><mIsCircleClockwise>false</mIsCircleClockwise>
<mIsHeadFollowType>)" + follow + R"(</mIsHeadFollowType>
<mPoints><Vector2><x>40</x><y>70</y></Vector2><Vector2><x>)" + std::to_string(last_x) + R"(</x><y>70</y></Vector2></mPoints>
</CNoteBase></mNotes></CTimeStream>)");
    };
    struct Type { const char* name; const char* follow; int spacing; };
    constexpr Type types[]{{"CNoteLong", "false", 20}, {"CNoteLong", "true", 20}, {"CNoteLongSlide", "true", 5}};
    for (const auto& type : types) {
        const bool long_slide = std::string_view(type.name) == "CNoteLongSlide";
        if (trace_frames && !long_slide && std::string_view(type.follow) == "true") continue;
        rm64_papa_session* session = nullptr;
        const auto invalid = chart_bytes(type.name, type.follow, 40 + type.spacing - 1);
        CHECK(rm64_papa_create(&setup, invalid.data(), invalid.size(), &session) == RM64_PAPA_INVALID && !session);

        const auto valid = chart_bytes(type.name, type.follow, 40 + type.spacing);
        CHECK(rm64_papa_create(&setup, valid.data(), valid.size(), &session) == RM64_PAPA_OK);
        CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
        const auto step = [&](int advance, const rm64_papa_input* touch = nullptr) {
            const rm64_papa_frame_input frame{advance, 0, 40, 70, 320};
            rm64_papa_frame_output out{};
            CHECK(rm64_papa_step(session, &frame, touch, touch != nullptr, &out) == RM64_PAPA_OK);
            return out.gameplay_updated;
        };
        for (int i = 0; i < 4; ++i) CHECK(!step(0));
        CHECK(step(880));
        CHECK(step(0));
        const auto check_frames = [&](const char* state, bool closed) {
            rm64_papa_long_note_frames frames{};
            CHECK(rm64_papa_long_note_frames_at(session, 0, &frames) == RM64_PAPA_OK);
            CHECK(frames.id == 0 && frames.has_long_frames == 1);
            CHECK(frames.head.mode == 66 && frames.head.frame == (closed ? 84u : long_slide ? 2u : 0u));
            CHECK(frames.body.mode == (long_slide ? 67u : 66u));
            CHECK(frames.secondary.mode == frames.body.mode);
            CHECK(frames.body.frame == (long_slide ? (closed ? 2u : 0u) : (closed ? 81u : 13u)));
            CHECK(frames.secondary.frame == (long_slide ? (closed ? 3u : 1u) : (closed ? 82u : 5u)));
            CHECK(frames.outer_marker.mode == 66 && frames.outer_marker.frame == (closed ? 86u : long_slide ? 4u : 1u));
            if (trace_frames) {
                std::printf("%s\t%s\t%u:%u\t%u:%u\t%u:%u\t%u:%u\n", long_slide ? "longslide" : "hold", state,
                            frames.head.mode, frames.head.frame, frames.body.mode, frames.body.frame,
                            frames.secondary.mode, frames.secondary.frame, frames.outer_marker.mode,
                            frames.outer_marker.frame);
            }
        };
        check_frames("open", false);
        rm64_papa_short_note_layout short_layout{};
        CHECK(rm64_papa_short_note_layout_at(session, 0, &short_layout) == RM64_PAPA_OK);
        CHECK(short_layout.id == 0 && short_layout.has_layout == 0);
        const rm64_papa_input down{RM64_PAPA_DOWN, 0, 480, 320};
        CHECK(step(300, &down));
        rm64_papa_note_pose pose{};
        std::uint32_t written;
        CHECK(rm64_papa_read_notes(session, 0, &pose, 1, &written) == RM64_PAPA_OK && written == 1);
        CHECK(pose.has_primary_contact && pose.center.x == 40 && pose.center.y == 70 && pose.path_sample_count == 1);
        check_frames("held", false);
        rm64_papa_path_draw_ranges ranges{};
        CHECK(rm64_papa_path_draw_ranges_at(session, 0, &ranges) == RM64_PAPA_OK);
        CHECK(ranges.has_path && ranges.body.count == 0 && ranges.secondary_generated_vertices == 0);
        CHECK(step(1));
        rm64_papa_snapshot_data snapshot{};
        CHECK(rm64_papa_snapshot(session, &snapshot) == RM64_PAPA_OK);
        CHECK(snapshot.amazing == 5 && snapshot.miss == 0);
        const rm64_papa_input up{RM64_PAPA_UP, 0, 480, 320};
        CHECK(step(1, &up));
        CHECK(rm64_papa_read_notes(session, 0, &pose, 1, &written) == RM64_PAPA_OK && written == 1);
        CHECK(pose.state == RM64_PAPA_ACTOR_CLOSED && !pose.has_primary_contact);
        check_frames("closed", true);
        rm64_papa_long_note_frames frames{};
        CHECK(rm64_papa_long_note_frames_at(session, 1, &frames) == RM64_PAPA_INVALID);
        rm64_papa_destroy(session);
    }
}

void native_timeline_trace(const MdeChart& chart) {
    std::puts("stage_ms\tx_bits\ty_bits\tsize_bits\tbpm_bits\torigin_bits\tbeat_bits");
    PapaTimelineCursor cursor;
    int now;
    while (std::scanf("%d", &now) == 1) {
        const auto timeline = cursor.advance(chart, now);
        const auto& camera = timeline.camera;
        std::printf("%d\t%08x\t%08x\t%08x\t%08x\t%08x\t%08x\n", now,
                    float_word(static_cast<float>(camera.position.x)), float_word(static_cast<float>(camera.position.y)),
                    float_word(static_cast<float>(camera.size)), float_word(timeline.bpm),
                    float_word(timeline.beat_origin_ms), float_word(timeline.beat_scale));
    }
}

void background_timeline_trace(const MdeChart& chart) {
    PapaTimelineCursor cursor;
    int now;
    unsigned width, height;
    while (std::scanf("%d%u%u", &now, &width, &height) == 3) {
        const auto pose = cursor.advance(chart, now);
        const auto transform = project_papa_background(chart, pose.camera, width, height);
        const auto value = transform.value_or(PapaBackgroundTransform{});
        std::printf("%u\t%d\t%d\t%08x\t%08x\n", static_cast<unsigned>(transform.has_value()), value.x, value.y,
                    float_word(value.scale_x), float_word(value.scale_y));
    }
}

void long_note_layout_trace(const MdeChart& normal, const MdeChart& hard) {
    char sample[7];
    int id, pose_ms;
    float draw, x, y, size, beat;
    while (std::scanf("%6s%d%d%f%f%f%f%f", sample, &id, &pose_ms, &draw, &x, &y, &size, &beat) == 8) {
        const auto& chart = std::string_view(sample) == "normal" ? normal : hard;
        const auto found = std::find_if(chart.notes.begin(), chart.notes.end(),
                                       [id](const MdeNote& note) { return note.id == id; });
        CHECK(found != chart.notes.end() && found->tail);
        const auto clip = PapaHoldPath(*found).clip_at(*found, pose_ms);
        const auto layout = project_papa_long_note(found->position, clip.head.position, clip.outer.position,
                                                 {{x, y}, size}, beat, draw);
        const auto emit = [](const PapaSpritePlacement& actor) {
            std::printf("%d,%d,%08x\t", actor.x, actor.y, float_word(actor.scale));
        };
        emit(layout.head);
        emit(layout.body);
        emit(layout.body); // Secondary uses the body's transform.
        emit(layout.outer_marker);
        std::printf("%u\n", static_cast<unsigned>(layout.head_alpha));
    }
}

void short_note_layout_trace() {
    MdeNote note{};
    PapaNotePose pose{};
    MdeCameraPose camera{};
    int slide, arrow;
    unsigned direction;
    float beat;
    while (std::scanf("%d%lf%lf%lf%lf%f%f%lf%lf%lf%f%d%lf%u", &slide, &note.position.x, &note.position.y,
                      &pose.center.x, &pose.center.y, &pose.draw, &pose.approach_scale, &camera.position.x,
                      &camera.position.y, &camera.size, &beat, &arrow, &note.arrow_rotation, &direction) == 14) {
        CHECK(direction < mde_slide_directions.size());
        note.kind = slide ? MdeNoteKind::Slide : MdeNoteKind::Tap;
        note.draw_arrow = arrow != 0;
        note.slide_direction = std::string(mde_slide_directions[direction]);
        const auto layout = project_papa_short_note(note, pose, camera, beat);
        const auto emit = [](unsigned frame, const PapaSpritePlacement& part) {
            std::printf("66:%u,%d,%d,%08x\t", frame, part.x, part.y, float_word(part.scale));
        };
        emit(layout.head_frame, layout.head);
        emit(layout.approach_frame, layout.approach);
        emit(16, layout.chart_arrow);
        std::printf("%u\t%u\t%08x\t%08x\n", static_cast<unsigned>(layout.alpha),
                    static_cast<unsigned>(layout.arrow_visible), float_word(layout.rotation_degrees),
                    float_word(layout.arrow_rotation_degrees));
    }
}

void circle_path_trace(bool clip) {
    if (clip) {
        std::puts("case\tkind\tclockwise\tfollow\tclock_ms\thead_index\thead_x_bits\thead_y_bits"
                  "\touter_index\touter_x_bits\touter_y_bits");
    } else {
        std::puts("case\tkind\tclockwise\titem\tindex\tx_bits\ty_bits");
    }
    int index, kind, clockwise, count;
    while (std::scanf("%d%d%d%d", &index, &kind, &clockwise, &count) == 4) {
        MdeNote note{};
        note.kind = kind == 0 ? MdeNoteKind::Hold : MdeNoteKind::LongSlide;
        note.tick_ms = 1000;
        note.show_tick_ms = 800;
        note.tail = MdeTail{0, 1600, 7, 0, true, clockwise != 0, true, {}};
        for (int i = 0; i < count; ++i) {
            MdePoint control{};
            CHECK(std::scanf("%lf%lf", &control.x, &control.y) == 2);
            note.tail->points.push_back(control);
        }
        CHECK(note.tail->points.size() >= 2);
        note.position = note.tail->points.front();
        const PapaHoldPath path(note);
        if (clip) {
            for (const bool follow : {true, false}) {
                if (!follow && kind != 0) continue;
                note.tail->head_follow = follow;
                for (const int now : {799, 800, 801, 999, 1000, 1001, 1150, 1399, 1400, 1401, 1599, 1600, 1601}) {
                    const auto pose = path.clip_at(note, now);
                    std::printf("%d\t%d\t%d\t%d\t%d", index, kind, clockwise, follow, now);
                    for (const auto cursor : {pose.head, pose.outer}) {
                        std::printf("\t%zu\t%08x\t%08x", cursor.sample_index,
                                    float_word(static_cast<float>(cursor.position.x)),
                                    float_word(static_cast<float>(cursor.position.y)));
                    }
                    std::putchar('\n');
                }
            }
            continue;
        }
        const auto print = [&](char item, int at, MdePoint p) {
            std::printf("%d\t%d\t%d\t%c\t%d\t%08x\t%08x\n", index, kind, clockwise, item, at,
                        float_word(static_cast<float>(p.x)), float_word(static_cast<float>(p.y)));
        };
        int i = 0;
        for (const auto point : path.points()) print('P', i++, point);
        for (const int now : {999, 1000, 1001, 1050, 1150, 1300, 1450, 1599, 1600, 1601}) {
            print('H', now, path.head_at(note, now));
        }
        PapaNoteRound round({note}, {});
        constexpr MdeCameraPose camera{{0, 0}, 320};
        std::vector<NoteJudgement> judgements;
        for (int now = 1000; now < 1600; now += 5) {
            const auto head = project_note_for_touch(path.head_at(note, now + 50), camera);
            const auto action = now == 1000 ? ContactAction::Down : ContactAction::Move;
            const PapaTouchPoint touch{static_cast<std::int16_t>(head.x), static_cast<std::int16_t>(head.y)};
            CHECK(round.input(action, 7, touch, now, 0, judgements));
            round.frame(now, camera, 0, judgements);
        }
        CHECK(round.input(ContactAction::Up, 7, {}, 1600, 0, judgements));
        CHECK(judgements.size() == 7);
        for (std::size_t segment = 0; segment < judgements.size(); ++segment) {
            const auto& judgement = judgements[segment];
            CHECK(judgement.contact_id == 7 && judgement.segment == static_cast<int>(segment));
            CHECK(judgement.kind == (segment == 0 ? NoteJudgementKind::Head : NoteJudgementKind::Segment));
            CHECK(judgement.grades.raw_grade == 0);
        }
    }
}

void slide_direction_trace() {
    constexpr std::array<std::string_view, 8> directions{
        "Up", "Down", "Left", "Right", "UpLeft", "UpRight", "DownLeft", "DownRight",
    };
    int x;
    int y;
    while (std::scanf("%d%d", &x, &y) == 2) {
        std::printf("%d\t%d\t", x, y);
        for (const auto direction : directions) {
            std::putchar(slide_direction_matches(direction, {}, {static_cast<int16_t>(x),
                                                                  static_cast<int16_t>(y)}) ? '1' : '0');
        }
        std::putchar('\n');
    }
}

void slide_direction_contract() {
    CHECK(slide_direction_matches("Up", {}, {29, 0}));
    CHECK(!slide_direction_matches("Up", {}, {30, 0}));
    CHECK(slide_direction_matches("Right", {}, {30, 0}));
    CHECK(slide_direction_matches("UpRight", {}, {30, -30}));
    CHECK(!slide_direction_matches("Right", {}, {30, -30}));
}

void slide_round_contract(const MdeChart& chart, bool trace) {
    constexpr MdeCameraPose camera{{0, 0}, 320};
    constexpr PapaTouchPoint origin{-500, 1300}; // The dispatch bind does not use a position test.
    std::size_t count = 0;
    if (trace) std::puts("case\tnote\tstage_ms\traw\tcandidate");
    for (const auto& note : chart.notes) {
        if (note.kind != MdeNoteKind::Slide) continue;
        const auto tick = note.tick_ms;
        const auto moved = note.slide_direction == "Right" ? PapaTouchPoint{-450, 1300}
                           : note.slide_direction == "Left" ? PapaTouchPoint{-550, 1300}
                                                            : PapaTouchPoint{-500, 1350};
        const PapaTouchPoint wrong{static_cast<int16_t>(origin.x * 2 - moved.x),
                                   static_cast<int16_t>(origin.y * 2 - moved.y)};
        struct Scenario {
            const char* name;
            int32_t press_offset;
            int32_t check_delay;
            PapaTouchPoint motion;
            bool up;
            int32_t resolve_property;
            int32_t raw;
            int32_t candidate;
        };
        const Scenario cases[]{
            {"move", 0, 40, moved, false, 0, 0, 0},
            {"wrong", 0, 40, wrong, false, 0, 3, 3},
            {"stationary", 0, 40, origin, false, 0, 0, 0},
            {"up39", 0, 39, moved, true, 0, 3, 3},
            {"up40_last_move", 0, 40, moved, true, 0, 0, 0},
            {"late_bound_time", 80, 40, moved, false, 0, 1, 1},
            {"changed_property_at_up", 20, 40, moved, true, 80, 0, 1},
        };
        for (const auto& scenario : cases) {
            PapaNoteRound round({note}, {1, 0, 0});
            std::vector<NoteJudgement> events;
            const auto bound = tick + scenario.press_offset;
            CHECK(round.input(ContactAction::Down, 4, origin, bound, 0, events));
            round.frame(bound, camera, 0, events);
            CHECK(events.empty());
            CHECK(round.input(ContactAction::Move, 4, scenario.motion, bound + 10, 0, events));
            round.frame(bound + 39, camera, 0, events);
            CHECK(events.empty());
            const auto resolved = bound + scenario.check_delay;
            if (scenario.up) {
                // UP coordinate differs from the last MOVE coordinate.
                CHECK(round.input(ContactAction::Up, 4, wrong, resolved, scenario.resolve_property, events));
            } else {
                round.frame(resolved, camera, scenario.resolve_property, events);
            }
            CHECK(events.size() == 1 && events[0].note_id == note.id && events[0].contact_id == 4);
            CHECK(events[0].kind == (scenario.check_delay == 39 ? NoteJudgementKind::EarlyUp
                                                                : NoteJudgementKind::Slide));
            CHECK(events[0].stage_clock_ms == resolved && events[0].segment == 0);
            CHECK(events[0].grades.raw_grade == scenario.raw && events[0].grades.candidate_grade == scenario.candidate);
            round.frame(resolved + 1, camera, scenario.resolve_property, events);
            CHECK(events.size() == 1 && round.charges().property_10 == 1);
            if (trace) {
                std::printf("%s\t%d\t%d\t%d\t%d\n", scenario.name, note.id, resolved,
                            events[0].grades.raw_grade, events[0].grades.candidate_grade);
            }
        }

        PapaNoteRound unplayed({note}, {1, 0, 0});
        std::vector<NoteJudgement> events;
        unplayed.frame(note.show_tick_ms, camera, 0, events);
        unplayed.frame(tick + 200, camera, 0, events);
        CHECK(events.empty());
        unplayed.frame(tick + 201, camera, 0, events);
        CHECK(events.size() == 1 && events[0].kind == NoteJudgementKind::Timeout);
        CHECK(events[0].note_id == note.id && !events[0].contact_id);
        CHECK(events[0].grades.raw_grade == 3 && unplayed.charges().property_10 == 1);
        ++count;
    }
    CHECK(count == 7);
}

void whole_chart_timeout_contract(const MdeChart& chart) {
    PapaNoteRound round(chart.notes, {});
    constexpr MdeCameraPose camera{{0, 0}, 320};
    const auto last = std::max_element(chart.notes.begin(), chart.notes.end(),
        [](const MdeNote& a, const MdeNote& b) { return a.tick_ms < b.tick_ms; });
    std::vector<NoteJudgement> events;
    std::vector<bool> judged(chart.notes.size());
    std::size_t total = 0;
    for (int32_t now = chart.notes.front().show_tick_ms; now <= last->tick_ms + 201; ++now) {
        round.frame(now, camera, 0, events);
        for (const auto& event : events) {
            const auto id = static_cast<std::size_t>(event.note_id);
            CHECK(id < chart.notes.size() && chart.notes[id].id == event.note_id && !judged[id]);
            CHECK(!event.contact_id && event.kind == NoteJudgementKind::Timeout);
            CHECK(event.stage_clock_ms == chart.notes[id].tick_ms + 201);
            CHECK(event.grades.raw_grade == 3 && event.grades.candidate_grade == 3);
            judged[id] = true;
            ++total;
        }
        events.clear();
    }
    CHECK(total == chart.notes.size());
    std::printf("PASS_PAPA_184_NORMAL_FULL_QUEUE raw_timeouts=%zu\n", total);
}

void tap_sequence_contract(const MdeChart& chart) {
    std::vector<MdeNote> taps;
    std::vector<int32_t> frames;
    for (const auto& note : chart.notes) {
        if (note.kind != MdeNoteKind::Tap) continue;
        taps.push_back(note);
        frames.push_back(note.show_tick_ms);
        frames.push_back(note.tick_ms + 201);
    }
    CHECK(taps.size() == 177);
    PapaNoteRound played(taps, {});
    PapaLiveScore score;
    std::vector<NoteJudgement> events;
    std::size_t start = 0;
    unsigned simultaneous = 0;
    while (start < taps.size()) {
        const auto tick = taps[start].tick_ms;
        const auto camera = sample_mde_camera(chart, tick);
        CHECK(camera);
        std::size_t end = start;
        while (end < taps.size() && taps[end].tick_ms == tick) {
            const auto coord = project_mde_point(taps[end].position, *camera, 960, 640);
            const PapaTouchPoint point{static_cast<int16_t>(coord.x), static_cast<int16_t>(coord.y)};
            CHECK(played.input(ContactAction::Down, static_cast<uint32_t>(end), point, tick, 80, events));
            ++end;
        }
        if (end - start > 1) ++simultaneous;
        played.frame(tick, *camera, 80, events);
        CHECK(events.size() == end - start);
        for (auto i = start; i < end; ++i) {
            const auto& event = events[i - start];
            CHECK(event.note_id == taps[i].id && event.contact_id == static_cast<uint32_t>(i));
            CHECK(event.kind == NoteJudgementKind::Head && event.grades.raw_grade == 0);
            score.submit(event.grades.raw_grade);
            CHECK(played.input(ContactAction::Up, static_cast<uint32_t>(i), {}, tick, 80, events));
        }
        events.clear();
        start = end;
    }
    CHECK(simultaneous == 30);
    CHECK(score.score == 2124 && score.amazing == 177 && score.combo == 177);

    PapaNoteRound untouched(taps, {});
    std::sort(frames.begin(), frames.end());
    frames.erase(std::unique(frames.begin(), frames.end()), frames.end());
    for (const auto tick : frames) {
        const auto camera = sample_mde_camera(chart, tick);
        CHECK(camera);
        untouched.frame(tick, *camera, 80, events);
    }
    CHECK(events.size() == taps.size());
    for (std::size_t i = 0; i < taps.size(); ++i) {
        CHECK(events[i].note_id == taps[i].id && events[i].kind == NoteJudgementKind::Timeout);
        CHECK(events[i].stage_clock_ms == taps[i].tick_ms + 201 && events[i].grades.raw_grade == 3);
    }
}

void live_score_contract() {
    PapaLiveScore score;
    int32_t protection = 1;
    const auto recovered = apply_miss_protection({3, 3, 255}, protection);
    CHECK(recovered.grade == 2 && recovered.event_count == 2 && protection == 0);
    CHECK(recovered.events[0] == 17 && recovered.events[1] == 16);
    score.submit(recovered.grade);
    score.submit(0);
    score.submit(1);
    score.submit(-1);
    CHECK(score.score == 27 && score.combo == 3 && score.max_combo == 3);
    const auto missed = apply_miss_protection({3, 3, 255}, protection);
    CHECK(missed.grade == 3 && missed.event_count == 1 && missed.events[0] == 16 && protection == 0);
    score.submit(missed.grade);
    CHECK(score.score == 27 && score.combo == 0 && score.max_combo == 3);
    CHECK(score.amazing == 1 && score.perfect == 1 && score.great == 1 && score.miss == 1);
}

void result_ledger_contract() {
    PapaResultLedger failed({1000, 100, 950, 0, 5});
    CHECK(failed.life() == 1000 && failed.stars() == 2);
    CHECK(failed.submit(3, true, true));
    CHECK(failed.life() == 1000 && failed.stars() == 1 && failed.live().miss == 1);
    CHECK(failed.submit(3, true, false) && failed.life() == 50);
    CHECK(failed.submit(2, true, false) && failed.life() == 150);
    CHECK(failed.stars() == 1 && failed.live().score == 5);
    CHECK(failed.submit(3, true, false) && failed.life() == 0);
    CHECK(failed.freeze(RM64_PAPA_184_FAILED, 195));
    CHECK(failed.frozen()->record_score == 5 && failed.frozen()->rollup);
    CHECK(failed.frozen()->rollup->summary.finalized_score == 15);
    CHECK(failed.frozen()->rollup->chart_hit_ratio == 1.0f / 195.0f);
    CHECK(!failed.submit(0, true, false));
    CHECK(!failed.freeze(RM64_PAPA_184_COMPLETED, 195));
    CHECK(failed.frozen()->outcome == RM64_PAPA_184_FAILED && failed.frozen()->record_score == 5);

    PapaResultLedger mixed({10000, 38, 950, 36, 0});
    auto empty = mixed;
    CHECK(empty.freeze(RM64_PAPA_184_COMPLETED, 2));
    const auto& empty_result = *empty.frozen()->rollup;
    CHECK(empty_result.summary.stars == 3 && empty_result.summary.finalized_score == 260);
    CHECK(empty_result.summary.max_combo == 0 && empty_result.combo_ratio == 0.0f);
    CHECK(empty_result.live_score == 0 && empty_result.chart_hit_ratio == 0.0f);
    CHECK(empty_result.all_amazing_or_perfect && empty.frozen()->record_score == 260);
    auto empty_chart = mixed;
    CHECK(empty_chart.freeze(RM64_PAPA_184_COMPLETED, 0));
    CHECK(float_word(empty_chart.frozen()->rollup->chart_hit_ratio) == 0x7fc00000);
    CHECK(empty_chart.frozen()->record_score == 260);
    CHECK(mixed.submit(2, true, false));
    CHECK(mixed.submit(3, true, false));
    CHECK(mixed.freeze(RM64_PAPA_184_COMPLETED, 2));
    const auto& result = *mixed.frozen()->rollup;
    CHECK(result.summary.stars == 3 && result.summary.finalized_score == 35);
    CHECK(result.live_score == 5 && result.chart_hit_ratio == 0.5f);
    CHECK(result.combo_ratio == 0.0f && !result.all_amazing_or_perfect);

    PapaResultLedger fourth_star({10000, 38, 950, 72, 0});
    CHECK(fourth_star.submit(2, true, false));
    CHECK(fourth_star.freeze(RM64_PAPA_184_COMPLETED, 1));
    CHECK(fourth_star.frozen()->rollup->summary.finalized_score == 125);

    struct BonusCase {
        std::vector<int32_t> grades;
        int32_t expected_score;
        float ratio;
        bool all_amazing_or_perfect;
    };
    const BonusCase bonus_cases[]{
        {{0, 2}, 97, 1.0f, false},
        {{-1}, 90, 0.0f, false},
        {{1, 1}, 250, 1.0f, true},
        {{3}, 10, 0.0f, false},
    };
    for (const auto& item : bonus_cases) {
        PapaResultLedger ledger({10000, 38, 950, 0, 1});
        for (const auto grade : item.grades) CHECK(ledger.submit(grade, true, false));
        CHECK(ledger.freeze(RM64_PAPA_184_COMPLETED, static_cast<int32_t>(item.grades.size())));
        const auto& final = *ledger.frozen()->rollup;
        CHECK(final.summary.finalized_score == item.expected_score && final.combo_ratio == item.ratio);
        CHECK(final.all_amazing_or_perfect == item.all_amazing_or_perfect);
    }
}

void result_star_contract() {
    constexpr PapaResultSetup result_setup{1000, 0, 10, 0, 0};
    for (auto level : {std::optional<std::uint8_t>{}, std::optional<std::uint8_t>{4}}) {
        PapaResultLedger ledger(result_setup);
        ledger.configure_stars({level, 3, 72, 18});
        CHECK(ledger.stars() == 2);
        CHECK(ledger.submit(3, false, true));
        CHECK(ledger.stars() == 1 && ledger.life() == 1000);
    }

    PapaResultLedger ledger(result_setup);
    ledger.configure_stars({3, 3, 72, 18});
    CHECK(ledger.stars() == 4);
    for (int i = 0; i < 35; ++i) CHECK(ledger.submit(0, true, false));
    CHECK(ledger.stars() == 4);
    CHECK(ledger.submit(0, false, false) && ledger.submit(2, true, false));
    CHECK(ledger.stars() == 4);
    CHECK(ledger.submit(1, true, false));
    CHECK(ledger.stars() == 5);
    CHECK(ledger.submit(0, true, false)); // Saturated at 144.
    CHECK(ledger.submit(3, true, false));
    CHECK(ledger.stars() == 4 && ledger.life() == 990);
    for (int i = 0; i < 9; ++i) CHECK(ledger.submit(3, true, false));
    CHECK(ledger.stars() == 1);
    PapaResultLedger boosted(result_setup);
    boosted.apply_star_gain_boost();
    boosted.apply_star_gain_boost();
    CHECK(boosted.star_gain_per_hit() == 1.5f);
    for (int i = 0; i < 23; ++i) CHECK(boosted.submit(0, true, false));
    CHECK(boosted.submit(1, false, false) && boosted.submit(2, true, false));
    CHECK(boosted.stars() == 2);
    CHECK(boosted.submit(1, true, false) && boosted.stars() == 3);
    std::puts("PASS_PAPA_184_STAR_CONFIG bonus_max_level=3 bonus_points=72 miss_loss=18");
}

void open_session(PapaSession& session, const MdeCameraPose& camera) {
    const auto commands = session.enter();
    CHECK(commands && (*commands)[0] == PapaMusicAction::Play && (*commands)[1] == PapaMusicAction::Pause);
    std::vector<PapaScoredJudgement> out;
    const auto opening_clock = session.stage_clock_ms();
    for (int i = 0; i < 4; ++i) {
        const auto update = session.frame(16, camera, {}, out);
        CHECK(!update && update.music.has_value() == (i == 3));
        if (update.music) CHECK(update.music == PapaMusicAction::Resume);
        CHECK(session.stage_clock_ms() == opening_clock && out.empty());
    }
}

void session_real_chart(const MdeChart& chart, bool trace = false) {
    // Role properties are from the old 1.8.4-personal roster.
    constexpr PapaSessionRole dream_role{1017, 999, 0, 0, 0, 0, 0, 0, 99999, 99999};
    constexpr PapaSessionSetup dream_setup{dream_role, {10000, 38, 950, 0, 0}, 117, 0};
    constexpr MdeCameraPose unused_camera{{0, 0}, 320}; // Zero physical events.
    constexpr PapaStageGates clear{};
    std::vector<PapaScoredJudgement> events;
    PapaSession dream_session(chart.notes, dream_setup);
    CHECK(dream_session.configure_stars(normal_184_native_stars) && dream_session.result().stars() == 4);
    open_session(dream_session, unused_camera);
    while (dream_session.stage_clock_ms() < 117999) {
        CHECK(dream_session.frame(1, unused_camera, clear, events));
    }
    CHECK(!dream_session.result().frozen());
    CHECK(dream_session.frame(1, unused_camera, clear, events));
    CHECK(dream_session.stage_clock_ms() == 118000);
    const auto& result = dream_session.result();
    CHECK(result.frozen() && result.frozen()->outcome == RM64_PAPA_184_COMPLETED);
    CHECK(result.live().score == 4500 && result.stars() == 5);
    CHECK(result.frozen()->record_score == 4810);
    const auto& natural = *result.frozen()->rollup;
    CHECK(natural.summary.finalized_score == 4810 && natural.summary.max_combo == 375);
    CHECK(natural.summary.amazing == 375 && natural.summary.miss == 0);
    CHECK(natural.combo_ratio == 1.0f && natural.all_amazing_or_perfect);
    CHECK(events.size() == 375);
    std::size_t fills = 0;
    std::size_t previous_score = 0;
    for (const auto& event : events) {
        CHECK(!event.note.contact_id && event.adjusted_grade == 0 && event.life == 10000);
        previous_score += 12;
        CHECK(static_cast<std::size_t>(event.live_score) == previous_score);
        if (event.note.kind == NoteJudgementKind::FillSegment) {
            CHECK(event.note.grades.raw_grade == 1 && event.note.grades.candidate_grade == 2);
            ++fills;
        } else {
            CHECK(event.note.kind == NoteJudgementKind::Timeout && event.note.grades.raw_grade == 3);
        }
    }
    CHECK(fills == 191);
    CHECK(dream_session.role_feedback().perfect_added == 375 && dream_session.role_feedback().miss_reduced == 184);
    std::array<std::uint8_t, RM64_PAPA_184_SUMMARY_SIZE> response{};
    CHECK(rm64_papa_184_summary(&natural.summary, response.data(), response.size()) == 1);
    CHECK(response[2] == 5 && response[3] == 0xCA && response[4] == 0x12);
    CHECK(response[32] == 0x77 && response[33] == 1);
    CHECK(!dream_session.frame(1, unused_camera, clear, events));
    CHECK(!dream_session.quit());
    CHECK(!dream_session.input(ContactAction::Down, 4, {}, events));
    CHECK(events.size() == 375 && result.frozen()->record_score == 4810);
    const auto print_trace = [&](int role) {
        for (const auto& event : events) {
            std::printf("%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%u\t%u\n", role, event.note.stage_clock_ms,
                event.note.note_id, event.note.segment, event.note.grades.raw_grade,
                event.note.grades.candidate_grade, event.adjusted_grade, event.live_score,
                event.role_feedback.perfect_added, event.role_feedback.miss_reduced);
        }
    };
    if (trace) {
        std::puts("role\tstage_ms\tnote\tsegment\traw\tcandidate\tadjusted\tlive_score\tperfect_added\tmiss_reduced");
        print_trace(1017);
    } else {
        std::printf("PASS_PAPA_184_DREAM_ROUND stage=%d adjusted=%zu fills=%zu live=%d final=%d\n",
                    dream_session.stage_clock_ms(), events.size(), fills,
                    result.live().score, result.frozen()->record_score);
    }

    // 1.8.4-personal 1004: property 2 = 150, property 4 = 60, property 5 = 0.
    constexpr PapaSessionRole stock_role{1004, 100, 0, 15, 0, 30, 0, 0, 0, 0};
    PapaSession stock(chart.notes, {stock_role, {25000, 38, 380, 0, 0}, 117, 0});
    CHECK(stock.configure_stars(normal_184_native_stars) && stock.result().stars() == 4);
    open_session(stock, unused_camera);
    events.clear();
    while (!stock.result().frozen() && stock.stage_clock_ms() < 118000) {
        stock.frame(1, unused_camera, clear, events);
    }
    const auto& failed = stock.result();
    CHECK(failed.frozen() && failed.frozen()->outcome == RM64_PAPA_184_FAILED);
    CHECK(failed.frozen()->rollup && failed.frozen()->record_score == 225);
    CHECK(failed.frozen()->rollup->summary.finalized_score == 235);
    CHECK(failed.life() == 0 && failed.stars() == 1 && failed.live().perfect == 15 &&
          failed.live().great == 15 && failed.live().miss == 67);
    CHECK(events.size() == 97 && stock.stage_clock_ms() == events.back().note.stage_clock_ms + 1);
    CHECK(stock.role_feedback().perfect_added == 15 && stock.role_feedback().miss_reduced == 30);
    CHECK(events[94].life == 300 && events[95].life == 0 && events[96].life == 0);
    CHECK(events[95].note.stage_clock_ms == events[96].note.stage_clock_ms);
    CHECK(!stock.frame(1, unused_camera, clear, events) && events.size() == 97);
    if (trace) print_trace(1004);
    else std::printf("PASS_PAPA_184_STOCK_FAILED stage=%d adjusted=%zu record=%d\n",
                     stock.stage_clock_ms(), events.size(), failed.frozen()->record_score);

    PapaSession display_cadence(chart.notes, dream_setup);
    CHECK(display_cadence.configure_stars(normal_184_native_stars));
    open_session(display_cadence, unused_camera);
    events.clear();
    for (int i = 0; !display_cadence.result().frozen(); ++i) {
        CHECK(i < 7200);
        CHECK(display_cadence.frame(i % 3 == 0 ? 16 : 17, unused_camera, clear, events));
    }
    CHECK(events.size() == 375 && display_cadence.result().frozen()->record_score == 4810);
}

void session_stage_gate_contract() {
    MdeNote tap{};
    tap.kind = MdeNoteKind::Tap;
    constexpr MdeCameraPose camera{{0, 0}, 320};
    constexpr PapaStageGates clear{};
    constexpr PapaSessionSetup setup{{}, {950, 38, 950, 0, 1}, 1, -120};
    std::vector<PapaScoredJudgement> events;
    PapaSession natural({tap}, setup);
    open_session(natural, camera);
    CHECK(natural.input(ContactAction::Down, 7, {480, 320}, events));
    CHECK(natural.frame(1, camera, clear, events) && events.size() == 1);
    CHECK(!natural.frame(500, camera, {true, false}, events));
    CHECK(natural.stage_clock_ms() == 1);
    CHECK(natural.frame(1998, camera, clear, events));
    CHECK(natural.stage_clock_ms() == 1999 && !natural.result().frozen());
    CHECK(natural.frame(1, camera, {false, true}, events));
    CHECK(natural.stage_clock_ms() == 2000 && !natural.result().frozen());
    CHECK(natural.frame(1, camera, clear, events));
    CHECK(natural.result().frozen()->outcome == RM64_PAPA_184_COMPLETED);

    auto later = tap;
    later.id = 1;
    later.tick_ms = later.show_tick_ms = 300;
    auto revive_setup = setup;
    revive_setup.role.revive_cooldown_seconds_16 = 60;
    PapaSession revival({tap, later}, revive_setup);
    open_session(revival, camera);
    events.clear();
    CHECK(revival.frame(201, camera, clear, events));
    CHECK(revival.frame(1, camera, clear, events) && revival.result().life() == 0);
    CHECK(revival.frame(98, camera, clear, events) && revival.result().life() == 950);
    CHECK(revival.frame(201, camera, clear, events));
    CHECK(revival.frame(1, camera, clear, events) && revival.result().life() == 0);
    CHECK(!revival.frame(1, camera, clear, events));
    CHECK(revival.result().frozen()->outcome == RM64_PAPA_184_FAILED);

    PapaSession quitting({tap}, setup);
    CHECK(!quitting.quit());
    open_session(quitting, camera);
    CHECK(quitting.quit());
    CHECK(quitting.result().frozen()->outcome == RM64_PAPA_184_QUIT);
    CHECK(!quitting.quit() && !quitting.frame(1, camera, clear, events));
}

void session_paid_revival_contract() {
    MdeNote first{};
    first.kind = MdeNoteKind::Tap;
    first.tick_ms = 140;
    first.show_tick_ms = 120;
    auto expired_in_protection = first;
    expired_in_protection.id = 1;
    expired_in_protection.tick_ms = 400;
    expired_in_protection.show_tick_ms = 342;
    auto late_hit = expired_in_protection;
    late_hit.id = 2;
    late_hit.tick_ms = 500;
    auto expired_after_protection = late_hit;
    expired_after_protection.id = 3;
    expired_after_protection.tick_ms = 511;
    expired_after_protection.position = {400, 0};

    constexpr MdeCameraPose camera{{0, 0}, 320};
    constexpr PapaSessionSetup setup{{}, {100, 0, 100, 0, 1}, 6, 0};
    PapaSession session({first, expired_in_protection, late_hit, expired_after_protection}, setup);
    std::vector<PapaScoredJudgement> events;
    const auto step = [&](int delta, PapaStageGates gates = {}) { return session.frame(delta, camera, gates, events); };
    CHECK(session.configure_revival({{10, 20, 30, 40, 50}, 400}));
    CHECK(session.configure_judgement_items({0, 1}));
    CHECK(!session.resolve_revival(true));
    open_session(session, camera);
    CHECK(!session.configure_revival({}));
    CHECK(step(221) && session.stage_clock_ms() == 341);
    CHECK(step(1) && events.size() == 1 && events[0].life == 0);
    const auto offer = step(10);
    CHECK(!offer && offer.revive_offer && offer.music == PapaMusicAction::Pause);
    CHECK(offer.revive_offer->attempt == 0 && offer.revive_offer->price == 10);
    CHECK(session.phase() == PapaSessionPhase::Paused && session.stage_clock_ms() == 342);
    CHECK(!step(500).revive_offer && !session.continue_after_pause());
    CHECK(session.resolve_revival(true) && session.result().life() == 100);
    CHECK(session.set_runtime_miss_immunity(true));
    CHECK(!session.resolve_revival(true));
    for (int picture : {2, 1, 0}) {
        const auto countdown = step(1000);
        CHECK(!countdown && countdown.countdown_picture == picture && !countdown.revive_protection);
    }
    PapaStageGates showing_countdown{};
    showing_countdown.countdown_overlay_visible = true;
    CHECK(step(16, showing_countdown).withdraw_countdown);
    CHECK(step(16).music == PapaMusicAction::Resume);
    CHECK(session.stage_clock_ms() == 342 && session.revival_protection_ms() == 400);

    const auto protected_frame = step(268);
    CHECK(protected_frame && protected_frame.revive_protection == PapaReviveProtection::Start);
    CHECK(session.stage_clock_ms() == 610 && session.revival_protection_ms() == 132);
    CHECK(session.input(ContactAction::Down, 7, {480, 320}, events));
    CHECK(step(1) && events.size() == 3);
    CHECK(events[1].note.note_id == 1 && events[1].adjusted_grade == 3 && events[1].life == 100);
    CHECK(!events[1].runtime_miss_immunity);
    CHECK(events[2].note.note_id == 2 && events[2].note.grades.raw_grade == 2 && events[2].adjusted_grade == 1);
    CHECK(events[2].cues.count == 0);
    CHECK(session.role_feedback().perfect_added == 0 && session.role_feedback().miss_reduced == 0);
    CHECK(session.result().live().score == 10 && session.result().live().combo == 1);
    CHECK(step(100) && step(20) && events.size() == 3);
    CHECK(session.stage_clock_ms() == 731 && session.revival_protection_ms() == 11);
    CHECK(session.set_runtime_miss_immunity(false));
    const auto finish_protection = step(11);
    CHECK(finish_protection && finish_protection.revive_protection == PapaReviveProtection::End);
    CHECK(events.size() == 4 && events[3].note.note_id == 3 && events[3].life == 0);
    CHECK(session.result().live().miss == 3 && session.result().live().combo == 0);
    const auto second_offer = step(16);
    CHECK(!second_offer && second_offer.revive_offer);
    CHECK(second_offer.revive_offer->attempt == 1 && second_offer.revive_offer->price == 20);
    CHECK(session.resolve_revival(false) && session.result().frozen()->outcome == RM64_PAPA_184_FAILED);
    CHECK(!session.resolve_revival(true) && !step(1));
    std::puts("PASS_PAPA_184_PAID_REVIVAL offer=10,20 protected_great=1 protected_miss=1 expiry_miss=1");
}

void session_runtime_miss_immunity_contract() {
    MdeNote hit{};
    hit.kind = MdeNoteKind::Tap;
    hit.tick_ms = 120;
    auto first_miss = hit;
    first_miss.id = 1;
    first_miss.tick_ms = 300;
    auto second_miss = first_miss;
    second_miss.id = 2;
    second_miss.tick_ms = 400;
    auto last_miss = second_miss;
    last_miss.id = 3;
    last_miss.tick_ms = 600;
    constexpr MdeCameraPose camera{{0, 0}, 320};
    constexpr PapaSessionSetup setup{{}, {395, 0, 70, 0, 1}, 6, 0};
    PapaSession session({hit, first_miss, second_miss, last_miss}, setup);
    std::vector<PapaScoredJudgement> events;
    open_session(session, camera);
    CHECK(session.set_runtime_miss_immunity(true));
    CHECK(session.input(ContactAction::Down, 7, {480, 320}, events));
    CHECK(session.frame(381, camera, {}, events) && events.size() == 1);
    CHECK(session.result().live().combo == 1 && !events[0].runtime_miss_immunity);
    CHECK(session.frame(100, camera, {}, events) && events.size() == 2);
    CHECK(events[1].adjusted_grade == 3 && events[1].life == 395 && events[1].runtime_miss_immunity);
    CHECK(session.result().live().combo == 0);
    CHECK(session.frame(200, camera, {}, events) && events.size() == 3);
    CHECK(events[2].adjusted_grade == 3 && events[2].life == 395 && events[2].runtime_miss_immunity);
    CHECK(session.set_runtime_miss_immunity(false));
    CHECK(session.frame(1, camera, {}, events) && events.size() == 4);
    CHECK(events[3].adjusted_grade == 3 && events[3].life == 325 && !events[3].runtime_miss_immunity);
    CHECK(session.result().live().miss == 3 && session.result().live().score == 12);
    std::puts("PASS_PAPA_184_RUNTIME_MISS_IMMUNITY life=395,395,325 miss=3");
}

void note_sound_ids_contract() {
    MdeNote note{};
    note.kind = MdeNoteKind::Tap;
    note.tick_ms = 1000;
    note.show_tick_ms = 1000;
    std::vector<MdeNote> notes(6, note);
    notes[0].draw_arrow = true;
    notes[1].draw_link = true;
    notes[1].link_note_id = 2; // Vector index, distinct from the exposed note IDs.
    notes[3].kind = MdeNoteKind::Hold;
    notes[4].kind = MdeNoteKind::LongSlide;
    notes[5].kind = MdeNoteKind::Slide;
    constexpr std::array<std::uint32_t, 6> expected{22, 23, 22, 24, 25, 26};
    for (std::size_t i = 0; i < notes.size(); ++i) {
        auto& entry = notes[i];
        entry.id = static_cast<int>(i) + 10;
        entry.tick_ms += static_cast<int>(i) * 1000;
        entry.show_tick_ms = entry.tick_ms;
        if (i == 3 || i == 4) {
            entry.tail = MdeTail{0, entry.tick_ms + 500, 6, 0, false, false, false, {{0, 0}, {100, 0}}};
        }
    }

    const auto capture = [](void* out, const PapaNoteSound& request) {
        if (request.action == PapaNoteSoundAction::Play) {
            static_cast<std::vector<PapaNoteSound>*>(out)->push_back(request);
        }
    };
    const auto ignore_judgement = [](void*, const NoteJudgement&, HoldCharges&) {};
    std::vector<PapaNoteSound> starts;
    const NoteJudgementSink sink{&starts, ignore_judgement, capture};
    PapaNoteRound round(notes, {});
    constexpr MdeCameraPose camera{{0, 0}, 320};
    constexpr PapaTouchPoint center{480, 320};
    for (const auto& entry : notes) {
        const auto now = static_cast<int>(entry.tick_ms);
        CHECK(round.input(ContactAction::Down, 0, center, now, 0, sink));
        round.frame(now, camera, 0, sink);
        CHECK(round.input(ContactAction::Up, 0, center, now + 1, 0, sink));
    }
    CHECK(starts.size() == expected.size());
    for (std::size_t i = 0; i < starts.size(); ++i) {
        CHECK(starts[i].note_id == notes[i].id && starts[i].stage_clock_ms == notes[i].tick_ms);
        CHECK(starts[i].sound_id == expected[i]);
    }
    std::puts("PASS_PAPA_184_NOTE_SOUND_IDS plain=22 outgoing=23 incoming_only=22 hold=24 long_slide=25 slide=26");
}

void session_feedback_contract(bool trace = false) {
    constexpr MdeCameraPose camera{{0, 0}, 320};
    constexpr PapaSessionSetup setup{{}, {10000, 38, 950, 0, 0}, 5, 0};
    const auto note = [](std::int32_t id, MdePoint center) {
        MdeNote result{};
        result.kind = MdeNoteKind::Tap;
        result.id = id;
        result.tick_ms = 120;
        result.show_tick_ms = 100;
        result.position = center;
        return result;
    };
    std::vector<PapaScoredJudgement> judgements;
    const auto open = [&](PapaSession& session) {
        CHECK(session.enter());
        for (int i = 0; i < 4; ++i) CHECK(!session.frame(16, camera, {}, judgements));
    };
    const auto display = [&](const char* label, const PapaStageFrame& frame) {
        if (!trace) return;
        std::printf("%s\t%zu\n", label, frame.feedback_count);
        for (std::size_t i = 0; i < frame.feedback_count; ++i) {
            const auto& row = frame.feedback[i];
            std::printf("%zu\t%d\t%d\t%d\t%d\t%d\t%d\t%u\t%d\n", i, row.note_id, row.x, row.y,
                        row.raw_grade, row.adjusted_grade, row.contact_id ? static_cast<int>(*row.contact_id) : -1,
                        row.combo_before, row.adjusted_grade != 3);
        }
    };

    std::vector<MdeNote> simultaneous;
    for (int i = 0; i < 6; ++i) simultaneous.push_back(note(i, {-400.0 + i * 160.0, 0}));
    PapaSession crowd(simultaneous, setup);
    open(crowd);
    for (int i = 0; i < 6; ++i) {
        CHECK(crowd.input(ContactAction::Down, i, {static_cast<int16_t>(80 + i * 160), 320}, judgements));
    }
    const auto full = crowd.frame(16, camera, {}, judgements);
    CHECK(full.feedback_count == 4 && judgements.size() == 6 && crowd.result().live().combo == 6);
    for (unsigned i = 0; i < full.feedback_count; ++i) {
        CHECK(full.feedback[i].note_id == static_cast<int>(i) && full.feedback[i].combo_before == i);
    }
    display("six_judgements", full);
    const auto cleared = crowd.frame(16, camera, {}, judgements);
    CHECK(cleared.feedback_count == 0);
    display("no_replay", cleared);

    auto first = note(0, {-240, 0});
    first.kind = MdeNoteKind::Hold;
    first.tail = MdeTail{0, 520, 6, 20, false, false, false, {{-240, 0}, {-220, 0}}};
    auto second = first;
    second.id = 1;
    second.position.x = 240;
    second.tail->points = {{240, 0}, {260, 0}};
    auto tap = note(2, {0, 220});
    tap.tick_ms = 136;
    judgements.clear();
    PapaSession hold({first, second, tap}, setup);
    open(hold);
    CHECK(hold.input(ContactAction::Down, 7, {240, 320}, judgements));
    CHECK(hold.input(ContactAction::Down, 9, {720, 320}, judgements));
    const auto matched = hold.frame(16, camera, {}, judgements);
    CHECK(matched.feedback_count == 2 && judgements.size() == 2);
    display("two_holds", matched);
    CHECK(hold.pause() == PapaMusicAction::Pause);
    CHECK(hold.input(ContactAction::Up, 7, {240, 320}, judgements));
    const auto paused = hold.frame(100, camera, {}, judgements);
    CHECK(!paused && paused.feedback_count == 0 && judgements.size() == 3);
    display("pause_retains_pending", paused);
    CHECK(hold.continue_after_pause());
    CHECK(!hold.frame(3000, camera, {}, judgements));
    CHECK(!hold.frame(16, camera, {}, judgements));
    CHECK(hold.input(ContactAction::Down, 8, {480, 100}, judgements));
    const auto resumed = hold.frame(16, camera, {}, judgements);
    CHECK(resumed.feedback_count == 3 && judgements.size() == 5);
    CHECK(resumed.feedback[0].note_id == 1 && resumed.feedback[1].note_id == 2);
    CHECK(resumed.feedback[2].note_id == 0 && resumed.feedback[2].raw_grade == 3);
    CHECK(resumed.feedback[0].combo_before == 0 && resumed.feedback[2].combo_before == 2);
    display("slot_order_after_resume", resumed);

    judgements.clear();
    PapaSession misses({note(0, {-240, 0}), note(1, {240, 0})}, setup);
    CHECK(misses.configure_judgement_items({1, 0}));
    open(misses);
    CHECK(misses.frame(201, camera, {}, judgements));
    const auto timeout = misses.frame(16, camera, {}, judgements);
    CHECK(timeout.feedback_count == 2 && judgements.size() == 2);
    CHECK(timeout.feedback[0].raw_grade == 3 && timeout.feedback[0].adjusted_grade == 2);
    CHECK(timeout.feedback[1].raw_grade == 3 && timeout.feedback[1].adjusted_grade == 3);
    CHECK(timeout.feedback[0].hit_fx.resource_uid == 17 && timeout.feedback[1].hit_fx.resource_uid == 0);
    CHECK(!timeout.feedback[0].contact_id && !timeout.feedback[1].contact_id);
    display("converted_and_unconverted_timeout", timeout);
    if (!trace) std::puts("PASS_PAPA_184_FEEDBACK slots=4 full_scores=6 resumed_order=1,2,0");
}

void hit_fx_routing_trace() {
    constexpr std::array kinds{MdeNoteKind::Tap, MdeNoteKind::Hold, MdeNoteKind::Slide, MdeNoteKind::LongSlide};
    constexpr std::array labels{"tap", "hold", "slide", "long_slide"};
    for (std::size_t i = 0; i < kinds.size(); ++i) {
        MdeNote note{};
        note.kind = kinds[i];
        note.tail = MdeTail{0, 520, 6, 0, false, false, false, {{0, 0}, {100, 0}}};
        for (std::size_t direction = 0; direction < mde_slide_directions.size(); ++direction) {
            note.slide_direction = mde_slide_directions[direction];
            const PapaNoteRound round({note}, {});
            for (int grade = 0; grade < 4; ++grade) {
                const auto fx = round.hit_fx(0, grade);
                std::printf("%s\t%zu\t%d\t%u\t%.7g\t%d\t%u\n", labels[i], direction, grade,
                            fx.resource_uid, fx.scale, fx.rotation_degrees, fx.repeat_after_ms);
            }
        }
    }
}

void session_playback_contract(bool trace = false) {
    MdeNote hold{};
    hold.kind = MdeNoteKind::Hold;
    hold.tick_ms = 120;
    hold.show_tick_ms = 100;
    hold.tail = MdeTail{0, 520, 6, 20, false, false, false, {{0, 0}, {20, 0}}};
    constexpr MdeCameraPose camera{{0, 0}, 320};
    constexpr PapaTouchPoint center{480, 320};
    PapaSession session({hold}, {{}, {10000, 38, 950, 0, 0}, 3, 0});
    CHECK(session.stage_clock_ms() == 120 && session.enter());
    CHECK(!session.enter());
    std::vector<PapaScoredJudgement> judgements;
    if (trace) std::puts("case\tdelta\tgameplay\tpicture\twithdraw\tresume\tstage_after");
    const auto step = [&](const char* name, int delta, PapaStageGates gates = {}) {
        const auto outcome = session.frame(delta, camera, gates, judgements);
        if (trace) {
            const auto picture = outcome.countdown_picture ? static_cast<int>(*outcome.countdown_picture) : -1;
            std::printf("%s\t%d\t%d\t%d\t%d\t%d\t%d\n", name, delta, outcome.gameplay_updated, picture,
                        outcome.withdraw_countdown, outcome.music == PapaMusicAction::Resume,
                        session.stage_clock_ms());
        }
        return outcome;
    };
    CHECK(!step("items", 3500, {false, false, true}));
    CHECK(!step("role", 3000, {false, false, false, true}));
    CHECK(session.input(ContactAction::Down, 7, center, judgements));
    CHECK(!step("open1", 16));
    CHECK(!step("open2", 16));
    CHECK(!step("open3", 16));
    const auto resume = step("open_resume", 16);
    CHECK(!resume && resume.music == PapaMusicAction::Resume && judgements.empty());
    CHECK(session.stage_clock_ms() == 120);
    CHECK(step("open_first_match", 16));
    CHECK(judgements.size() == 1 && judgements.front().note.kind == NoteJudgementKind::Head);
    CHECK(judgements.front().note.stage_clock_ms == 120);

    CHECK(session.pause() == PapaMusicAction::Pause && !session.pause());
    CHECK(!step("paused", 4000));
    CHECK(session.stage_clock_ms() == 136 && judgements.size() == 1);
    CHECK(session.continue_after_pause() && !session.continue_after_pause());
    for (int picture = 2; picture >= 0; --picture) {
        const auto update = step("countdown", 1000);
        CHECK(!update && update.countdown_picture == picture && !update.music);
    }
    const auto withdraw = step("withdraw", 16, {false, false, false, false, true});
    CHECK(!withdraw && withdraw.withdraw_countdown && !withdraw.music);
    CHECK(!step("continue_resume", 16));
    CHECK(session.stage_clock_ms() == 136 && judgements.size() == 1);
    CHECK(step("continue_first_match", 16));
    CHECK(judgements.size() == 2 && judgements.back().note.kind == NoteJudgementKind::Segment);
    CHECK(judgements.back().note.contact_id == 7 && judgements.back().note.stage_clock_ms == 136);
}

void role_revival_clock_contract(bool trace = false) {
    constexpr MdeCameraPose camera{{0, 0}, 320};
    if (trace) {
        std::puts("case\tframe\tdelta_ms\tstage_ms\trole_ms\tlast_revive_ms\tdisplay_s\tlife\tplayed\trevive");
    }
    for (const int at_boundary : {0, 1}) {
        MdeNote first{};
        first.kind = MdeNoteKind::Tap;
        first.tick_ms = first.show_tick_ms = 120;
        auto second = first;
        second.id = 1;
        second.tick_ms = second.show_tick_ms = 620;
        PapaSessionSetup setup{{}, {950, 0, 950, 0, 0}, 10, 0};
        setup.role.id = 1002;
        setup.role.revive_cooldown_seconds_16 = 1;
        PapaSession session({first, second}, setup);
        CHECK(session.enter());
        std::vector<PapaScoredJudgement> judgements;
        const auto step = [&](const char* name, int delta, PapaStageGates gates = {}) {
            const auto frame = session.frame(delta, camera, gates, judgements);
            const auto role = session.role_revive_state();
            if (trace) {
                std::printf("%d\t%s\t%d\t%d\t%lld\t%lld\t%d\t%d\t%d\t%d\n", at_boundary, name, delta,
                            session.stage_clock_ms(), static_cast<long long>(role.elapsed_ms),
                            static_cast<long long>(role.last_revive_ms), role.cooldown_display_seconds,
                            session.result().life(), frame.gameplay_updated, frame.role_revival.has_value());
            }
            return frame;
        };
        PapaStageGates gate{};
        gate.items_visible = true;
        CHECK(!step("items", 3500, gate));
        gate.items_visible = false;
        gate.role_mask_visible = true;
        CHECK(!step("role", 3000, gate));
        for (int frame = 0; frame < 4; ++frame) CHECK(!step("open", 16));
        CHECK(step("first_live", 201));
        CHECK(step("first_miss", 1) && session.result().life() == 0);
        const auto first_revive = step("first_revive", 1);
        CHECK(first_revive.role_revival && first_revive.role_revival->stage_clock_ms == 322 &&
              first_revive.role_revival->restored_life == 950);
        CHECK(session.role_revive_state().last_revive_ms == 203);
        CHECK(session.pause() && !step("paused", 9000));
        CHECK(session.continue_after_pause());
        for (int frame = 0; frame < 3; ++frame) CHECK(!step("countdown", 1000));
        gate = {};
        gate.countdown_overlay_visible = true;
        CHECK(step("withdraw", 16, gate).withdraw_countdown);
        CHECK(step("resume", 16).music == PapaMusicAction::Resume);
        CHECK(session.role_revive_state().elapsed_ms == 203);
        CHECK(step("advance", 297) && session.stage_clock_ms() == 620);
        CHECK(step("second_live", 201));
        CHECK(step("second_miss", 1) && session.result().life() == 0);
        gate = {};
        gate.modal_visible = true;
        CHECK(!step("modal", 500, gate));
        CHECK(session.role_revive_state().elapsed_ms == 1202 && session.stage_clock_ms() == 822);
        const auto end = step("second_gate", at_boundary);
        CHECK(end.role_revival.has_value() == (at_boundary != 0));
        if (at_boundary) {
            CHECK(session.role_revive_state().last_revive_ms == 1203 && session.result().life() == 950);
        } else {
            CHECK(session.result().frozen()->outcome == RM64_PAPA_184_FAILED);
        }
    }
}

void judgement_item_trace() {
    constexpr MdeCameraPose camera{{0, 0}, 320};
    std::puts("case\tindex\traw\tadjusted\tmiss_feedback\tperfect_feedback\titem_101_after_use\titem_102_after_use\tordered_cues");
    int label, count;
    PapaSessionRole role{};
    PapaJudgementItems items{};
    while (std::scanf("%d %u %d %d %d %d %d %d %d %d", &label, &role.id, &role.dream_protection_19, &role.miss_protection_8,
                       &role.great_upgrade_9, &role.tail_fill_13, &role.grade_protection_17,
                       &items.miss_to_great, &items.great_to_perfect, &count) == 10) {
        CHECK(count > 0 && count <= 10);
        std::vector<int> grades(count);
        std::vector<MdeNote> notes(count);
        for (int i = 0; i < count; ++i) {
            CHECK(std::scanf("%d", &grades[i]) == 1 && grades[i] >= 0 && grades[i] <= 3);
            notes[i].kind = MdeNoteKind::Tap;
            notes[i].id = i;
            notes[i].tick_ms = 1000 * (i + 1);
            notes[i].show_tick_ms = notes[i].tick_ms - 300;
        }
        PapaSession session(std::move(notes), {role, {10000, 38, 950, 0, 0}, 12, 0});
        CHECK(session.configure_judgement_items(items));
        open_session(session, camera);
        const std::array delays{0, 50, 150, 201};
        std::vector<PapaScoredJudgement> events;
        for (int i = 0; i < count; ++i) {
            CHECK(session.frame(1000 * (i + 1) - session.stage_clock_ms(), camera, {}, events));
            const auto grade = grades[i];
            if (delays[grade]) CHECK(session.frame(delays[grade], camera, {}, events));
            if (grade != 3) CHECK(session.input(ContactAction::Down, 0, {480, 320}, events));
            CHECK(session.frame(1, camera, {}, events) && events.size() == static_cast<std::size_t>(i + 1));
            if (grade != 3) CHECK(session.input(ContactAction::Up, 0, {480, 320}, events));
            const auto& event = events.back();
            CHECK(event.note.note_id == i && event.note.grades.raw_grade == grade && event.note.grades.candidate_grade == grade);
            int item_101 = -1, item_102 = -1;
            for (std::size_t j = 0; j < event.cues.count; ++j) {
                const auto& cue = event.cues.entries[j];
                if (cue.id == 101) item_101 = *cue.item_remaining;
                if (cue.id == 102) item_102 = *cue.item_remaining;
            }
            std::printf("%d\t%d\t%d\t%d\t%u\t%u\t%d\t%d\t", label, i, grade, event.adjusted_grade,
                        event.role_feedback.miss_reduced, event.role_feedback.perfect_added,
                        item_101, item_102);
            for (std::size_t j = 0; j < event.cues.count; ++j) {
                std::printf("%s%u", j == 0 ? "" : ",", event.cues.entries[j].id);
            }
            std::putchar('\n');
        }
    }
}

void hit_timing_trace() {
    constexpr MdeCameraPose camera{{0, 0}, 320};
    std::puts("input\toffset_ms\traw\tadjusted\tbuckets");
    int count;
    CHECK(std::scanf("%d", &count) == 1 && count > 0 && count <= 512);
    std::vector<int> offsets(count);
    std::vector<MdeNote> notes(count);
    for (int i = 0; i < count; ++i) {
        CHECK(std::scanf("%d", &offsets[i]) == 1 && offsets[i] >= -200 && offsets[i] <= 201);
        notes[i].kind = MdeNoteKind::Tap;
        notes[i].id = i;
        notes[i].tick_ms = 1000 * (i + 1);
        notes[i].show_tick_ms = notes[i].tick_ms - 250;
    }
    PapaSession session(std::move(notes), {{}, {10000, 38, 950, 0, 0}, count + 1, 0});
    CHECK(session.configure_judgement_items({1, 0}));
    open_session(session, camera);
    std::vector<PapaScoredJudgement> events;
    for (int i = 0; i < count; ++i) {
        const auto tick = 1000 * (i + 1);
        CHECK(session.frame(tick - 250 - session.stage_clock_ms(), camera, {}, events));
        CHECK(session.frame(250 + offsets[i], camera, {}, events));
        const bool hit = offsets[i] <= 200;
        if (hit) CHECK(session.input(ContactAction::Down, 0, {480, 320}, events));
        CHECK(session.frame(1, camera, {}, events) && events.size() == static_cast<std::size_t>(i + 1));
        if (hit) CHECK(session.input(ContactAction::Up, 0, {480, 320}, events));
        const auto& event = events.back();
        CHECK(event.note.timing_offset_ms == (hit ? offsets[i] : 0));
        std::printf("%d\t%d\t%d\t%d\t", i, event.note.timing_offset_ms,
                    event.note.grades.raw_grade, event.adjusted_grade);
        const auto& bins = session.hit_timing_buckets();
        for (std::size_t bin = 0; bin < bins.size(); ++bin) {
            std::printf("%s%u", bin == 0 ? "" : ",", static_cast<unsigned>(bins[bin]));
        }
        std::putchar('\n');
    }
}

void demonstration_touch_contract(bool trace = false, bool trace_guides = false) {
    constexpr MdeCameraPose camera{{0, 0}, 320};
    if (trace) std::puts("kind\tstage_ms\taction\tid\tx\ty");
    if (trace_guides) std::puts("kind\tstage_ms\tguide\tduration_ms\tlink\tdirection\tx_bits\ty_bits");
    for (const auto kind : {MdeNoteKind::Tap, MdeNoteKind::Hold, MdeNoteKind::Slide, MdeNoteKind::LongSlide}) {
        MdeNote note{};
        note.kind = kind;
        note.id = 7;
        note.tick_ms = 1000;
        note.show_tick_ms = 750;
        note.position = {100, 200};
        note.draw_link = kind == MdeNoteKind::Tap || kind == MdeNoteKind::LongSlide;
        if (kind == MdeNoteKind::Slide) note.slide_direction = "Right";
        if (kind == MdeNoteKind::Hold || kind == MdeNoteKind::LongSlide) {
            note.tail = MdeTail{0, 1400, 6, 300, false, false, false, {{100, 200}, {400, 200}}};
        }
        PapaNoteRound round({note}, {});
        std::vector<NoteJudgement> judgements;
        std::vector<PapaDemonstrationEvent> events;
        std::vector<PapaDemonstrationTouch> touches;
        const auto step = [&](int now) {
            events.clear();
            touches.clear();
            round.frame(now, camera, 0, judgements, &events);
            for (const auto& event : events) {
                if (const auto* touch = std::get_if<PapaDemonstrationTouch>(&event)) {
                    touches.push_back(*touch);
                } else if (trace_guides) {
                    const auto& guide = std::get<PapaDemonstrationGuide>(event);
                    CHECK(guide.stage_clock_ms == now && guide.note_id == note.id);
                    std::printf("%d\t%d\t%d\t%d\t%d\t%u\t%08x\t%08x\n", static_cast<int>(kind), now,
                                static_cast<int>(guide.kind), guide.duration_ms, guide.use_link_actor,
                                guide.direction, float_word(guide.x), float_word(guide.y));
                }
            }
            if (trace) {
                for (const auto& touch : touches) {
                    std::printf("%d\t%d\t%d\t%u\t%d\t%d\n", static_cast<int>(kind), now,
                                static_cast<int>(touch.action), touch.contact_id, touch.point.x, touch.point.y);
                }
            }
        };
        for (const int now : {789, 790, 989}) {
            step(now);
            CHECK(touches.empty() && judgements.empty());
            CHECK(events.size() == (now == 789 ? 0 : 1));
            if (!events.empty()) {
                const auto& guide = std::get<PapaDemonstrationGuide>(events.front());
                CHECK(guide.kind == PapaDemonstrationGuideKind::BeforeTouch && guide.duration_ms == 200);
                CHECK(guide.x == 580 && guide.y == 120 && guide.use_link_actor == note.draw_link);
            }
        }
        step(990);
        CHECK(events.empty() && touches.empty() && judgements.empty());
        step(991);
        CHECK(touches.size() == 1 && touches[0].action == ContactAction::Down);
        CHECK(touches[0].contact_id == 0 && touches[0].point.x == 580 && touches[0].point.y == 120);
        step(1000);
        if (kind == MdeNoteKind::Slide) {
            CHECK(touches.empty() && judgements.empty());
            CHECK(events.size() == 1 && std::get<PapaDemonstrationGuide>(events[0]).direction == 3);
            step(1031);
            CHECK(touches.empty() && judgements.size() == 1);
            CHECK(judgements[0].kind == NoteJudgementKind::Slide && judgements[0].grades.raw_grade == 0);
            step(1032);
            CHECK(touches.size() == 1 && touches[0].action == ContactAction::Up);
        } else if (note.tail) {
            CHECK(touches.size() == 1 && touches[0].action == ContactAction::Move);
            CHECK(touches[0].point.x == (kind == MdeNoteKind::Hold ? 580 : 616));
            CHECK(events.size() == 2 && std::holds_alternative<PapaDemonstrationTouch>(events[0]));
            const auto& guide = std::get<PapaDemonstrationGuide>(events[1]);
            CHECK(guide.kind == PapaDemonstrationGuideKind::Follow && guide.duration_ms == 400);
            CHECK(guide.x == (kind == MdeNoteKind::Hold ? 0.0f : 616.875f));
            const auto held_point = touches[0].point;
            const auto judged = judgements.size();
            round.refresh_note_cues(1000);
            step(749);
            CHECK(touches.size() == 1 && touches[0].action == ContactAction::Move);
            CHECK(touches[0].point.x == held_point.x && touches[0].point.y == held_point.y);
            CHECK(events.size() == 2 && std::get<PapaDemonstrationGuide>(events[1]).duration_ms == 651);
            CHECK(judgements.size() == judged);
            step(1401);
            CHECK(touches.size() == 1 && touches[0].action == ContactAction::Up);
            CHECK(judgements.size() == 2 && judgements[1].kind == NoteJudgementKind::Segment);
        } else {
            CHECK(touches.size() == 1 && touches[0].action == ContactAction::Up);
            CHECK(judgements.size() == 1 && judgements[0].kind == NoteJudgementKind::Head);
        }
        CHECK(events.size() == 2 && std::holds_alternative<PapaDemonstrationTouch>(events[0]));
        const auto& release = std::get<PapaDemonstrationGuide>(events[1]);
        CHECK(release.kind == PapaDemonstrationGuideKind::Release && release.duration_ms == 200);
        CHECK(release.note_id == note.id && release.use_link_actor == note.draw_link);
        step(1402);
        CHECK(events.empty());

        for (const int now : {1009, 1010}) {
            PapaNoteRound late({note}, {});
            events.clear();
            judgements.clear();
            late.frame(now, camera, 0, judgements, &events);
            CHECK(events.size() == (now == 1009 ? 1 : 0));
        }
    }
}

void demonstration_coordinate_contract() {
    constexpr MdeCameraPose camera{{0, 0}, 320};
    struct Sample { MdePoint screen; PapaTouchPoint expected; };
    constexpr Sample samples[]{
        {{580.75, 120.25}, {580, 120}},
        {{32768, -32769}, {-32768, 32767}},
        {{1e20, -1e20}, {-1, 0}},
    };
    for (const auto& sample : samples) {
        MdeNote tap{};
        tap.kind = MdeNoteKind::Tap;
        tap.id = 7;
        tap.tick_ms = 1000;
        tap.show_tick_ms = 750;
        tap.position = {sample.screen.x - 480.0, 320.0 - sample.screen.y};
        PapaNoteRound round({tap}, {});
        std::vector<NoteJudgement> judgements;
        std::vector<PapaDemonstrationEvent> events;
        round.frame(900, camera, 0, judgements, &events);
        CHECK(events.size() == 1 && judgements.empty());
        const auto& guide = std::get<PapaDemonstrationGuide>(events[0]);
        CHECK(guide.kind == PapaDemonstrationGuideKind::BeforeTouch);
        CHECK(guide.x == sample.expected.x && guide.y == sample.expected.y);
        events.clear();
        round.frame(1000, camera, 0, judgements, &events);
        CHECK(events.size() == 1);
        const auto& touch = std::get<PapaDemonstrationTouch>(events[0]);
        CHECK(touch.action == ContactAction::Down && touch.contact_id == 0);
        CHECK(touch.point.x == sample.expected.x && touch.point.y == sample.expected.y);
    }
}

void demo_pointer_reuse_contract(const MdeChart& chart, bool trace = false) {
    constexpr MdeCameraPose camera{{960, 640}, 320};
    constexpr std::array positions{PapaTouchPoint{240, 260}, PapaTouchPoint{480, 440}, PapaTouchPoint{820, 320}};
    if (trace) std::puts("case\tstage_ms\taction\tnote_id\tpointer_id\tx\ty");
    for (const bool shortened : {false, true}) {
        const char* name = shortened ? "early_tail_and_reuse" : "real_pair";
        std::vector<MdeNote> notes{chart.notes.at(0), chart.notes.at(1)};
        CHECK(notes[0].id == 0 && notes[1].id == 1 && notes[0].tail && notes[1].tail);
        if (shortened) {
            notes[0].tail->end_tick_ms = 5049;
            notes[0].tail->judgement_count = 4;
            MdeNote tap{};
            tap.kind = MdeNoteKind::Tap;
            tap.id = 2;
            tap.show_tick_ms = 4800;
            tap.tick_ms = 5060;
            tap.position = {1300, 640};
            notes.push_back(tap);
        }
        PapaNoteRound round(std::move(notes), {});
        std::vector<NoteJudgement> judgements;
        std::vector<PapaDemonstrationEvent> events;
        std::vector<int> down_times, up_times;
        const auto frames = shortened
            ? std::vector<int>{4749, 4750, 4849, 4949, 5049, 5050, 5051, 5052, 5053, 8415, 8493, 8494}
            : std::vector<int>{4749, 4750, 4827, 8415, 8493, 8494};
        unsigned edge_count = 0;
        for (const int now : frames) {
            events.clear();
            round.frame(now, camera, 0, judgements, &events);
            for (const auto& event : events) {
                const auto* touch = std::get_if<PapaDemonstrationTouch>(&event);
                if (!touch) continue;
                const auto id = static_cast<std::size_t>(touch->origin_note_id);
                CHECK(id < positions.size() && touch->contact_id == id);
                const auto& expected = positions[id];
                CHECK(touch->point.x == expected.x && touch->point.y == expected.y);
                ++edge_count;
                if (touch->action == ContactAction::Down) down_times.push_back(now);
                if (touch->action == ContactAction::Up) up_times.push_back(now);
                if (trace) {
                    constexpr char actions[] = {'D', 'M', 'U'};
                    std::printf("%s\t%d\t%c\t%d\t%u\t%d\t%d\n", name, now,
                                actions[static_cast<unsigned>(touch->action)], touch->origin_note_id,
                                touch->contact_id, touch->point.x, touch->point.y);
                }
            }
        }
        CHECK(round.contact_count() == 0);
        if (shortened) {
            CHECK((down_times == std::vector<int>{4749, 4749, 5052}));
            CHECK((up_times == std::vector<int>{5050, 5053, 8494}));
            CHECK(edge_count == 20 && judgements.size() == 54);
        } else {
            CHECK((down_times == std::vector<int>{4749, 4749}));
            CHECK((up_times == std::vector<int>{8494, 8494}));
            CHECK(edge_count == 12 && judgements.size() == 98);
        }
    }
}

void demonstrate_chart(const MdeChart& chart, bool score_normal_replay = false,
                       bool display_cadence = false) {
    const auto duration = static_cast<float>(chart.length_seconds);
    PapaSession session(chart.notes, {{}, {10000, 38, 950, 0, 0}, 0, 0, duration});
    MdeCameraPose camera{{0, 0}, papa_default_camera_size};
    open_session(session, camera);
    std::optional<PapaSession> ordinary;
    std::vector<PapaScoredJudgement> ordinary_events;
    if (score_normal_replay) {
        constexpr PapaSessionRole stock_role{1004, 100, 0, 15, 0, 30, 0, 0, 0, 0};
        constexpr PapaSessionSetup stock_setup{stock_role, {25000, 38, 380, 0, 0}, 117, 0};
        ordinary.emplace(chart.notes, stock_setup);
        open_session(*ordinary, camera);
    }
    std::vector<PapaScoredJudgement> judgements;
    std::size_t down = 0;
    std::size_t move = 0;
    std::size_t up = 0;
    std::vector<bool> played(chart.notes.size());
    const auto finish_ms = static_cast<int32_t>(duration * 1000.0f) + 1;
    int frame_index = 0;
    const auto next_frame_delta = [&] {
        return display_cadence ? (frame_index++ % 3 == 0 ? 16 : 17) : 1;
    };
    while (session.stage_clock_ms() < finish_ms) {
        const auto now = session.stage_clock_ms();
        const auto delta = next_frame_delta();
        if (const auto pose = sample_mde_camera(chart, now)) camera = *pose;
        const auto update = session.frame(delta, camera, {}, judgements);
        CHECK(update.gameplay_updated);
        for (const auto& event : update.demonstration_events) {
            const auto* touch_event = std::get_if<PapaDemonstrationTouch>(&event);
            if (!touch_event) continue;
            const auto& touch = *touch_event;
            if (ordinary) CHECK(ordinary->input(touch.action, touch.contact_id, touch.point, ordinary_events));
            if (touch.action == ContactAction::Down) {
                ++down;
                CHECK(touch.origin_note_id >= 0 && static_cast<std::size_t>(touch.origin_note_id) < chart.notes.size());
                const auto& note = chart.notes[static_cast<std::size_t>(touch.origin_note_id)];
                CHECK(now >= note.tick_ms - 9 && now <= note.tick_ms + 9);
            } else if (touch.action == ContactAction::Move) {
                ++move;
            } else {
                ++up;
            }
        }
        if (ordinary) {
            CHECK(ordinary->stage_clock_ms() == now);
            CHECK(ordinary->frame(delta, camera, {}, ordinary_events));
        }
        if (session.stage_clock_ms() >= finish_ms) {
            CHECK(update.music == PapaMusicAction::Stop && update.demonstration_exit_stage == 0x26);
            CHECK(update.music_after_stop == PapaMusicAction::PlayTitleBgm);
        } else {
            CHECK(!update.music && !update.demonstration_exit_stage && !update.music_after_stop);
        }
    }
    for (const auto& event : judgements) {
        CHECK(event.adjusted_grade == 0 && event.note.contact_id);
        const auto index = static_cast<std::size_t>(event.note.note_id);
        CHECK(index < chart.notes.size());
        played[index] = true;
    }
    CHECK(std::all_of(played.begin(), played.end(), [](bool value) { return value; }));
    CHECK(judgements.size() == static_cast<std::size_t>(chart.judgement_count));
    CHECK(down == chart.notes.size() && down == up && move > 0);
    CHECK(!session.result().frozen());
    CHECK(!session.frame(1, camera, {}, judgements) && !session.quit());
    std::printf("PASS_PAPA_184_DEMONSTRATION song=%s cadence=%s down=%zu move=%zu release=%zu adjusted=%zu score=%d exit=0x26\n",
                chart.song_name.c_str(), display_cadence ? "16/17" : "1",
                down, move, up, judgements.size(), session.result().live().score);
    if (ordinary) {
        while (!ordinary->result().frozen()) {
            CHECK(ordinary->stage_clock_ms() < 118000);
            CHECK(ordinary->frame(next_frame_delta(), camera, {}, ordinary_events));
        }
        CHECK(ordinary_events.size() == static_cast<std::size_t>(chart.judgement_count));
        const auto& result = *ordinary->result().frozen();
        CHECK(result.outcome == RM64_PAPA_184_COMPLETED && result.rollup);
        CHECK(result.rollup->summary.amazing == static_cast<std::uint32_t>(chart.judgement_count));
        CHECK(result.rollup->summary.miss == 0 && result.record_score == 4810);
        CHECK(std::all_of(ordinary_events.begin(), ordinary_events.end(), [](const auto& event) {
            return event.note.grades.raw_grade == 0 && event.adjusted_grade == 0 && event.note.contact_id;
        }));
        std::printf("PASS_PAPA_184_NORMAL_TOUCH_REPLAY cadence=%s stage=%d judgements=%zu record=%d\n",
                    display_cadence ? "16/17" : "1", ordinary->stage_clock_ms(),
                    ordinary_events.size(), result.record_score);
    }
}

void item_effect_reply_trace(const std::string& bytes) {
    constexpr rm64_papa_setup setup{68, RM64_PAPA_ORDINARY, 1, 0, {}, {10000, 38, 950, 0, 0}};
    rm64_papa_session* session = nullptr;
    std::puts("case\tmiss_to_great\tgreat_to_perfect\tmiss_immunity\tstar_gain_bits\tstar_event\thud");
    int label, count;
    while (std::scanf("%d %d", &label, &count) == 2) {
        if (count == -1) {
            rm64_papa_destroy(session);
            CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
            CHECK(rm64_papa_apply_item_effects(session, nullptr, 0) == RM64_PAPA_BAD_STATE);
            CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
        } else {
            CHECK(session && count >= 0 && count <= 100);
        }
        rm64_papa_snapshot_data before{};
        CHECK(rm64_papa_snapshot(session, &before) == RM64_PAPA_OK);
        int star_event = 0;
        if (count >= 0) {
            std::vector<std::uint16_t> ids(count);
            for (auto& id : ids) {
                unsigned value;
                CHECK(std::scanf("%u", &value) == 1 && value <= 65535);
                id = static_cast<std::uint16_t>(value);
            }
            const auto status = rm64_papa_apply_item_effects(session, ids.data(), static_cast<std::uint32_t>(count));
            CHECK(status == (count == 100 ? RM64_PAPA_INVALID : RM64_PAPA_OK));
            rm64_papa_event event{};
            std::uint32_t written;
            CHECK(rm64_papa_read_events(session, before.latest_event_sequence, &event, 1, &written) == RM64_PAPA_OK);
            star_event = written;
            if (written) {
                CHECK(event.type == RM64_PAPA_EVENT_ITEM_STAR_GAIN && event.value.item_star_gain_per_hit == 1.5f);
            }
        }
        rm64_papa_item_state state{};
        CHECK(rm64_papa_item_state_get(session, &state) == RM64_PAPA_OK);
        std::printf("%d\t%d\t%d\t%u\t%08x\t%d\t", label, state.judgement_items.miss_to_great,
                    state.judgement_items.great_to_perfect, state.miss_immunity, float_word(state.star_gain_per_hit), star_event);
        rm64_papa_item_hud hud{};
        CHECK(rm64_papa_item_hud_get(session, &hud) == RM64_PAPA_OK);
        for (std::uint32_t i = 0; i < hud.count; ++i) {
            std::printf("%s%u:%d", i ? "," : "", hud.rows[i].indicator_id, hud.rows[i].remaining);
        }
        std::putchar('\n');
    }
    rm64_papa_destroy(session);
}

void contact_markers_contract(const std::string& data, bool trace) {
    const rm64_papa_setup setup{58, RM64_PAPA_ORDINARY, 1, 0, {}, {10000, 38, 950, 0, 0}};
    rm64_papa_session* session = nullptr;
    CHECK(rm64_papa_create(&setup, data.data(), data.size(), &session) == RM64_PAPA_OK);
    const auto inspect = [&](const char* label, std::uint32_t mask) {
        rm64_papa_contact_markers markers{};
        rm64_papa_snapshot_data before{}, after{};
        CHECK(rm64_papa_snapshot(session, &before) == RM64_PAPA_OK);
        CHECK(rm64_papa_contact_markers_get(session, &markers) == RM64_PAPA_OK && markers.visible_mask == mask);
        CHECK(rm64_papa_snapshot(session, &after) == RM64_PAPA_OK);
        CHECK(before.stage_clock_ms == after.stage_clock_ms && before.latest_event_sequence == after.latest_event_sequence);
        if (trace) {
            rm64_papa_contact_state contacts[6];
            std::uint32_t written;
            CHECK(rm64_papa_read_contacts(session, 0, contacts, 6, &written) == RM64_PAPA_OK && written < 6);
            std::printf("%s\t%u\t%u", label, before.phase, mask);
            for (const auto& slot : markers.slots) std::printf("\t%d\t%d", slot.x, slot.y);
            for (std::uint32_t i = 0; i < written; ++i) {
                const auto& contact = contacts[i];
                std::printf("\t%u,%u,%d,%d", contact.id, contact.active, contact.x, contact.y);
            }
            std::putchar('\n');
        }
        return markers;
    };
    const auto step = [&](std::int32_t delta, const rm64_papa_input* inputs = nullptr, std::uint32_t count = 0) {
        const rm64_papa_frame_input frame{delta, 0, 0, 0, 320};
        rm64_papa_frame_output out{};
        CHECK(rm64_papa_step(session, &frame, inputs, count, &out) == RM64_PAPA_OK);
        return out;
    };
    inspect("entering", 0);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    inspect("empty", 0);
    for (int frame = 0; frame < 4; ++frame) CHECK(!step(0).gameplay_updated);
    CHECK(step(50).gameplay_updated);
    const rm64_papa_input points[]{{RM64_PAPA_DOWN, 4, 1, 2}, {RM64_PAPA_DOWN, 3, -32768, 32767},
        {RM64_PAPA_DOWN, 2, 480, 320}, {RM64_PAPA_DOWN, 0, -44, 32}, {RM64_PAPA_DOWN, UINT32_MAX, 3, 4}};
    CHECK(!step(1, points, 5).ignored_inputs);
    const auto active = inspect("tap-detached", 13);
    CHECK(active.slots[0].x == -44 && active.slots[1].x == 0 && active.slots[1].y == 0);
    CHECK(active.slots[2].x == 480 && active.slots[2].y == 320);
    CHECK(active.slots[3].x == -32768 && active.slots[3].y == 32767);
    rm64_papa_contact_state contacts[5];
    std::uint32_t written;
    CHECK(rm64_papa_read_contacts(session, 0, contacts, 5, &written) == RM64_PAPA_OK && written == 5);
    CHECK(contacts[2].id == 2 && !contacts[2].active && !contacts[2].has_matched_note);

    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE) == RM64_PAPA_OK);
    const rm64_papa_input move{RM64_PAPA_MOVE, 0, 51, -65};
    CHECK(!step(100, &move, 1).gameplay_updated);
    const auto moved = inspect("pause-move", 13);
    CHECK(moved.slots[0].x == 51 && moved.slots[0].y == -65 && moved.slots[2].x == 480);
    const rm64_papa_input up{RM64_PAPA_UP, 2, 480, 320};
    CHECK(!step(100, &up, 1).gameplay_updated);
    const auto released = inspect("pause-up", 9);
    CHECK(released.slots[2].x == 0 && released.slots[2].y == 0);
    CHECK(rm64_papa_control(session, RM64_PAPA_QUIT) == RM64_PAPA_OK);
    inspect("finished", 0);
    rm64_papa_destroy(session);
}

enum class AbiTrace { None, ItemEffectReply, ContactMarkers, ContinueSound };

void session_abi_contract(AbiTrace trace = AbiTrace::None) {
    const std::string xml = R"(<CTimeStream xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
<mSongName>PaPa ABI</mSongName><mLength>1</mLength><mStartDelay>0</mStartDelay><mBPM>120</mBPM>
<mJudgeCnt>1</mJudgeCnt><mCanvasSize><x>960</x><y>640</y></mCanvasSize>
<mDefaultCamSize>320</mDefaultCamSize><mFixCamSize>true</mFixCamSize><mShowBG>false</mShowBG>
<mBPMList/><mCamList/><mNotes><CNoteBase xsi:type="CNoteSingle">
<mIdx>21</mIdx><mGrid>6</mGrid><mTick>170</mTick><mShowNoteTick>0</mShowNoteTick><mShowNoteGridLength>6</mShowNoteGridLength>
<mPos><x>0</x><y>0</y></mPos><mStartPos><x>0</x><y>0</y></mStartPos>
<mStartDistance>0</mStartDistance><mStartDirection>Right</mStartDirection>
<mDrawArrow>false</mDrawArrow><mArrowRota>0</mArrowRota><mDrawLink>false</mDrawLink>
<mLinkPos><x>0</x><y>0</y></mLinkPos><mLinkNoteIdx>-1</mLinkNoteIdx>
<mNoteInCurve>false</mNoteInCurve><mSamePosPreNoteIdx>-1</mSamePosPreNoteIdx>
</CNoteBase></mNotes></CTimeStream>)";
    auto data = encode(xml);
    if (trace == AbiTrace::ItemEffectReply) {
        item_effect_reply_trace(data);
        return;
    }
    contact_markers_contract(data, trace == AbiTrace::ContactMarkers);
    if (trace == AbiTrace::ContactMarkers) return;
    rm64_papa_setup setup{57, RM64_PAPA_ORDINARY, 1, 0, {}, {10000, 38, 950, 0, 0}};
    rm64_papa_session* session = nullptr;
    CHECK(rm64_papa_get_abi_version() == RM64_PAPA_ABI_VERSION);
    CHECK(rm64_papa_create(&setup, "!", 1, &session) == RM64_PAPA_INVALID && !session);
    CHECK(rm64_papa_create(&setup, data.data(), data.size(), &session) == RM64_PAPA_OK);
    std::fill(data.begin(), data.end(), 'x'); // The session owns the parsed chart.
    rm64_papa_chart_info info{};
    CHECK(rm64_papa_chart_info_get(session, &info) == RM64_PAPA_OK);
    CHECK(info.note_count == 1 && info.judgement_count == 1 && info.camera_key_count == 0);
    CHECK(info.default_camera_size == 320 && info.canvas_width == 960 && info.canvas_height == 640);
    rm64_papa_camera_pose empty_pose{};
    CHECK(rm64_papa_camera_at(session, 120, &empty_pose) == RM64_PAPA_NO_CAMERA);
    rm64_papa_timeline timeline{};
    CHECK(rm64_papa_timeline_get(session, &timeline) == RM64_PAPA_OK);
    CHECK(timeline.stage_clock_ms == 0 && timeline.camera.x == 1920 && timeline.camera.y == 1280);
    CHECK(timeline.camera.size == 320 && timeline.bpm == 120 && timeline.beat_scale == 1.2f);
    rm64_papa_background_transform no_background_transform{};
    CHECK(rm64_papa_background_transform_get(session, 960, 640, &no_background_transform) == RM64_PAPA_OK);
    CHECK(!no_background_transform.has_transform);
    CHECK(rm64_papa_background_transform_get(session, 0, 640, &no_background_transform) == RM64_PAPA_INVALID);
    rm64_papa_hud hud{};
    CHECK(rm64_papa_hud_get(session, &hud) == RM64_PAPA_OK && !hud.initialized);
    rm64_papa_snapshot_data snap{};
    rm64_papa_result result{};
    rm64_papa_role_result_tips tips{};
    rm64_papa_frame_output update{};
    std::array<rm64_papa_event, 2> events{};
    std::uint32_t written = 0;
    const auto step = [&](int ms, std::uint32_t gates = 0, const rm64_papa_input* input = nullptr,
                          std::uint32_t count = 0) {
        const rm64_papa_frame_input frame{ms, gates, 0, 0, 320};
        return rm64_papa_step(session, &frame, input, count, &update);
    };
    const auto read = [&](std::uint64_t after, std::uint32_t capacity = 2) {
        return rm64_papa_read_events(session, after, events.data(), capacity, &written);
    };
    const auto expect_continue_sound = [&](const char* label, std::uint64_t after, int clock,
                                           std::uint32_t batch_size = 1) {
        CHECK(read(after) == RM64_PAPA_OK && written == batch_size && events[0].sequence == after + 1);
        CHECK(events[0].type == RM64_PAPA_EVENT_STAGE_SOUND);
        const auto& sound = events[0].value.stage_sound;
        CHECK(sound.sound_id == RM64_PAPA_STAGE_SOUND_CONTINUE && sound.stage_clock_ms == clock);
        if (trace == AbiTrace::ContinueSound) std::printf("%s\t%u\n", label, sound.sound_id);
    };
    CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK);
    CHECK(snap.round_id == 57 && snap.phase == RM64_PAPA_PHASE_ENTERING && snap.stage_clock_ms == 120);
    CHECK(step(16) == RM64_PAPA_BAD_STATE);
    CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_NO_RESULT);
    CHECK(rm64_papa_role_result_tips_get(session, &tips) == RM64_PAPA_NO_RESULT);
    CHECK(rm64_papa_configure_role_score_property(session, 25) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    CHECK(rm64_papa_hud_get(session, &hud) == RM64_PAPA_OK && hud.initialized && !hud.has_progress);
    CHECK(hud.score == 0 && hud.life == 10000 && hud.stars == 2);
    CHECK(rm64_papa_configure_role_score_property(session, 0) == RM64_PAPA_BAD_STATE);
    CHECK(read(0, 1) == RM64_PAPA_OK && written == 1 && events[0].sequence == 1);
    CHECK(events[0].type == RM64_PAPA_EVENT_MUSIC_VOLUME);
    CHECK(float_word(events[0].value.background_volume) == 0x3f733333);
    CHECK(read(1, 1) == RM64_PAPA_OK && written == 1 && events[0].sequence == 2);
    CHECK(events[0].type == RM64_PAPA_EVENT_MUSIC && events[0].value.music == RM64_PAPA_MUSIC_PLAY);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_BAD_STATE);
    CHECK(read(2) == RM64_PAPA_OK && written == 1 && events[0].sequence == 3);
    CHECK(events[0].value.music == RM64_PAPA_MUSIC_PAUSE);
    CHECK(step(16, RM64_PAPA_GATE_ROLE_MASK) == RM64_PAPA_OK && !update.gameplay_updated);
    CHECK(read(0) == RM64_PAPA_EVENTS_EXPIRED && read(3) == RM64_PAPA_OK && written == 0);
    for (int i = 0; i < 4; ++i) CHECK(step(16) == RM64_PAPA_OK && !update.gameplay_updated);
    CHECK(read(3) == RM64_PAPA_OK && written == 1 && events[0].value.music == RM64_PAPA_MUSIC_RESUME);
    CHECK(step(50) == RM64_PAPA_OK && update.gameplay_updated);
    CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK);
    CHECK(snap.phase == RM64_PAPA_PHASE_PLAYING && snap.stage_clock_ms == 170);
    CHECK(rm64_papa_timeline_get(session, &timeline) == RM64_PAPA_OK && timeline.stage_clock_ms == 170);
    rm64_papa_pose_data pose_frame{};
    CHECK(rm64_papa_pose_snapshot(session, &pose_frame) == RM64_PAPA_OK);
    CHECK(pose_frame.note_pose_clock_ms == 220 && pose_frame.active_note_count == 1);
    rm64_papa_note_pose pose{};
    rm64_papa_contact_state contact{};
    CHECK(rm64_papa_read_contacts(session, 0, &contact, 1, &written) == RM64_PAPA_OK && written == 0);
    CHECK(rm64_papa_read_notes(session, 0, &pose, 1, &written) == RM64_PAPA_OK && written == 1);
    CHECK(pose.id == 21 && pose.kind == RM64_PAPA_POSE_TAP && pose.state == RM64_PAPA_ACTOR_OPEN);
    CHECK(pose.draw_factor == 1.0f && pose.approach_scale == 1.0f && pose.path_sample_count == 0);
    rm64_papa_short_note_layout short_layout{};
    CHECK(rm64_papa_short_note_layout_at(session, 0, &short_layout) == RM64_PAPA_OK);
    CHECK(short_layout.id == 21 && short_layout.has_layout == 1 && short_layout.alpha == 255);
    CHECK(short_layout.head_frame.mode == 66 && short_layout.head_frame.frame == 6);
    CHECK(short_layout.approach_frame.frame == 7 && !short_layout.arrow_visible && short_layout.arrow_frame.frame == 16);
    CHECK(short_layout.head.x == -1440 && short_layout.head.y == 1600 && short_layout.approach.scale == 1.0f);
    CHECK(rm64_papa_short_note_layout_at(session, 1, &short_layout) == RM64_PAPA_INVALID);
    CHECK(rm64_papa_read_notes(session, 1, &pose, 1, &written) == RM64_PAPA_OK && written == 0);

    const rm64_papa_input invalid[]{{RM64_PAPA_DOWN, 0, 480, 320}, {0, 0, 0, 0}};
    CHECK(step(0, 0, invalid, 2) == RM64_PAPA_INVALID);
    const rm64_papa_input ordered[]{{RM64_PAPA_DOWN, 0, 0, 0}, {RM64_PAPA_MOVE, 0, 480, 320},
                                   {RM64_PAPA_DOWN, 0, 0, 0}};
    CHECK(step(16, 0, ordered, 3) == RM64_PAPA_OK && update.ignored_inputs == 1);
    CHECK(read(4) == RM64_PAPA_OK && written == 2 && events[0].type == RM64_PAPA_EVENT_NOTE_SOUND);
    const auto sound = events[0].value.note_sound;
    CHECK(sound.action == RM64_PAPA_NOTE_SOUND_PLAY && sound.sound_id == 22);
    CHECK(sound.stage_clock_ms == 170 && sound.note_id == 21 && events[1].type == RM64_PAPA_EVENT_JUDGEMENT);
    const auto judgement = events[1].value.judgement;
    CHECK(judgement.stage_clock_ms == 170 && judgement.note_id == 21 && judgement.kind == RM64_PAPA_NOTE_HEAD);
    CHECK(judgement.has_contact && judgement.contact_id == 0 && judgement.adjusted_grade == 0 && judgement.score == 12);
    rm64_papa_feedback_batch feedback{};
    CHECK(rm64_papa_feedback_get(session, &feedback) == RM64_PAPA_OK && feedback.count == 1);
    CHECK(feedback.rows[0].note_id == 21 && feedback.rows[0].x == 480 && feedback.rows[0].y == 320);
    CHECK(feedback.rows[0].combo_before == 0 && feedback.rows[0].has_hit_actor);
    CHECK(rm64_papa_read_contacts(session, 0, &contact, 1, &written) == RM64_PAPA_OK && written == 1);
    CHECK(contact.id == 0 && !contact.active && !contact.has_matched_note);
    CHECK(contact.down_clock_ms == 170 && contact.last_match_clock_ms == 170);
    CHECK(contact.x == 480 && contact.y == 320 && contact.last_match_x == 480 && contact.last_match_y == 320);
    CHECK(rm64_papa_read_contacts(session, 1, nullptr, 0, &written) == RM64_PAPA_OK && written == 0);
    CHECK(rm64_papa_read_contacts(session, 2, nullptr, 0, &written) == RM64_PAPA_INVALID);
    CHECK(rm64_papa_read_notes(session, 0, &pose, 1, &written) == RM64_PAPA_OK && written == 1);
    CHECK(pose.state == RM64_PAPA_ACTOR_CLOSED && pose.draw_factor == 0.0f && !pose.has_primary_contact);
    CHECK(rm64_papa_short_note_layout_at(session, 0, &short_layout) == RM64_PAPA_OK);
    CHECK(short_layout.id == 21 && short_layout.has_layout == 1 && short_layout.alpha == 0);
    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE) == RM64_PAPA_OK);
    CHECK(rm64_papa_feedback_get(session, &feedback) == RM64_PAPA_OK && feedback.count == 0);
    CHECK(read(6) == RM64_PAPA_OK && written == 1 && events[0].value.music == RM64_PAPA_MUSIC_PAUSE);
    const rm64_papa_input release{RM64_PAPA_UP, 0, 480, 320};
    CHECK(step(16, 0, &release, 1) == RM64_PAPA_OK && update.ignored_inputs == 0 && !update.gameplay_updated);
    CHECK(rm64_papa_read_contacts(session, 0, &contact, 1, &written) == RM64_PAPA_OK && written == 0);
    CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK);
    CHECK(snap.phase == RM64_PAPA_PHASE_PAUSED && snap.stage_clock_ms == 186);
    CHECK(rm64_papa_timeline_get(session, &timeline) == RM64_PAPA_OK && timeline.stage_clock_ms == 186);
    CHECK(rm64_papa_pose_snapshot(session, &pose_frame) == RM64_PAPA_OK);
    CHECK(pose_frame.note_pose_clock_ms == 236 && pose_frame.active_note_count == 1);
    CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
    expect_continue_sound("manual", 7, 186);
    CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_BAD_STATE);
    CHECK(read(8) == RM64_PAPA_OK && written == 0);
    for (int picture : {2, 1, 0}) {
        CHECK(step(1000) == RM64_PAPA_OK && update.countdown_picture == picture && !update.gameplay_updated);
    }
    CHECK(step(16, RM64_PAPA_GATE_COUNTDOWN) == RM64_PAPA_OK && update.withdraw_countdown);
    CHECK(step(16) == RM64_PAPA_OK && read(8) == RM64_PAPA_OK && written == 1);
    CHECK(events[0].value.music == RM64_PAPA_MUSIC_RESUME);
    CHECK(step(983) == RM64_PAPA_OK && update.gameplay_updated); // Last note 170 + 999.
    CHECK(read(9) == RM64_PAPA_OK && written == 0);
    // Cross both note-end and natural-finish boundaries in the same frame.
    // The original starts all four clips synchronously before checking the finish gate.
    CHECK(step(831) == RM64_PAPA_OK);
    CHECK(read(9) == RM64_PAPA_OK && written == 2);
    CHECK(events[0].type == RM64_PAPA_EVENT_NO_MISS_NOTICE);
    CHECK(events[0].value.no_miss_notice == RM64_PAPA_NO_MISS_SHOW);
    CHECK(events[1].type == RM64_PAPA_EVENT_MUSIC && events[1].value.music == RM64_PAPA_MUSIC_STOP);
    CHECK(read(11) == RM64_PAPA_OK && written == 1);
    CHECK(events[0].type == RM64_PAPA_EVENT_MUSIC && events[0].value.music == RM64_PAPA_MUSIC_PLAY_ALL_COMBO);
    // A long frame may cross the clip's end while the presenter still reports it playing.
    // The stage polls that value before this frame advances the scene.
    CHECK(step(2750, RM64_PAPA_GATE_NO_MISS_NOTICE) == RM64_PAPA_OK && update.gameplay_updated);
    CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_NO_RESULT);
    CHECK(read(12) == RM64_PAPA_OK && written == 0);
    CHECK(step(16) == RM64_PAPA_OK && update.gameplay_updated);
    CHECK(read(12) == RM64_PAPA_OK && written == 2);
    CHECK(events[0].type == RM64_PAPA_EVENT_NO_MISS_NOTICE);
    CHECK(events[0].value.no_miss_notice == RM64_PAPA_NO_MISS_HIDE);
    CHECK(events[1].type == RM64_PAPA_EVENT_RESULT_SUMMARY);
    CHECK(events[1].value.result_summary[3] == 242);
    CHECK(read(14) == RM64_PAPA_OK && written == 1);
    CHECK(events[0].type == RM64_PAPA_EVENT_RESULT_STAGE);
    CHECK(events[0].value.result_stage == RM64_PAPA_STAGE_RESULT);
    CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_OK);
    CHECK(result.outcome == RM64_PAPA_COMPLETED && result.has_natural_summary);
    CHECK(result.terminal.stage_clock_ms == 4766 && result.terminal.amazing == 1 && result.record_score == 242);
    rm64_papa_timing_stats timing_stats{};
    CHECK(rm64_papa_timing_stats_get(session, &timing_stats) == RM64_PAPA_OK);
    CHECK(timing_stats.absolute_offset_hits[0] == 1);
    CHECK(result.terminal.round_id == 57 && result.terminal.phase == RM64_PAPA_PHASE_FINISHED);
    CHECK(rm64_papa_role_result_tips_get(session, &tips) == RM64_PAPA_OK && tips.count == 1);
    CHECK(tips.rows[0].property_id == 18 && tips.rows[0].kind == 2 && tips.rows[0].text_key == 847);
    CHECK(tips.rows[0].value == 48 && result.finalized_score == 242);
    CHECK(step(16) == RM64_PAPA_BAD_STATE);
    CHECK(rm64_papa_control(session, RM64_PAPA_QUIT) == RM64_PAPA_BAD_STATE);
    CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_OK && result.record_score == 242);
    rm64_papa_destroy(session);

    data = encode(xml);
    setup.life.life_capacity = 950;
    CHECK(rm64_papa_create(&setup, data.data(), data.size(), &session) == RM64_PAPA_OK);
    const rm64_papa_revive_setup fee{{10, 20, 30, 40, 50}, 400};
    CHECK(rm64_papa_configure_revival(session, &fee) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    CHECK(rm64_papa_configure_revival(session, &fee) == RM64_PAPA_BAD_STATE);
    for (int i = 0; i < 4; ++i) CHECK(step(16) == RM64_PAPA_OK);
    CHECK(step(251) == RM64_PAPA_OK && step(1) == RM64_PAPA_OK);
    CHECK(read(4) == RM64_PAPA_OK && written == 2);
    CHECK(events[0].type == RM64_PAPA_EVENT_ROLE_NOTICE && events[0].value.role_notice.code == 16);
    CHECK(events[1].type == RM64_PAPA_EVENT_JUDGEMENT && events[1].value.judgement.adjusted_grade == 3);
    CHECK(step(16) == RM64_PAPA_OK && read(6) == RM64_PAPA_OK && written == 2);
    CHECK(events[0].type == RM64_PAPA_EVENT_REVIVE_OFFER);
    CHECK(events[0].value.revive_offer.attempt == 0 && events[0].value.revive_offer.price == 10);
    CHECK(events[1].type == RM64_PAPA_EVENT_MUSIC && events[1].value.music == RM64_PAPA_MUSIC_PAUSE);
    CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_BAD_STATE);
    CHECK(rm64_papa_control(session, RM64_PAPA_REVIVE_ACCEPTED) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_REVIVE_ACCEPTED) == RM64_PAPA_BAD_STATE);
    expect_continue_sound("paid", 8, 372, 2);
    CHECK(events[1].type == RM64_PAPA_EVENT_PAID_REVIVE && events[1].sequence == 10);
    CHECK(events[1].value.paid_revival.stage_clock_ms == 372 && events[1].value.paid_revival.restored_life == 950);
    CHECK(rm64_papa_hud_get(session, &hud) == RM64_PAPA_OK && hud.life == 950 && hud.stage_clock_ms == 372);
    for (int picture : {2, 1, 0}) {
        CHECK(step(1000) == RM64_PAPA_OK && update.countdown_picture == picture && !update.gameplay_updated);
        CHECK(read(10) == RM64_PAPA_OK && written == 0);
    }
    CHECK(step(1000) == RM64_PAPA_OK && read(10) == RM64_PAPA_OK && written == 1);
    CHECK(events[0].type == RM64_PAPA_EVENT_MUSIC && events[0].value.music == RM64_PAPA_MUSIC_RESUME);
    CHECK(step(1) == RM64_PAPA_OK && read(11) == RM64_PAPA_OK && written == 1);
    CHECK(events[0].type == RM64_PAPA_EVENT_REVIVE_PROTECTION);
    CHECK(events[0].value.revive_protection == RM64_PAPA_PROTECTION_START);
    CHECK(step(399) == RM64_PAPA_OK && read(12) == RM64_PAPA_OK && written == 1);
    CHECK(events[0].value.revive_protection == RM64_PAPA_PROTECTION_END);
    rm64_papa_destroy(session);

    CHECK(rm64_papa_create(&setup, data.data(), data.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_configure_revival(session, &fee) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    for (int i = 0; i < 4; ++i) CHECK(step(16) == RM64_PAPA_OK);
    CHECK(step(251) == RM64_PAPA_OK && step(1) == RM64_PAPA_OK);
    CHECK(step(16) == RM64_PAPA_OK && read(6) == RM64_PAPA_OK && written == 2);
    CHECK(events[0].type == RM64_PAPA_EVENT_REVIVE_OFFER);
    CHECK(rm64_papa_control(session, RM64_PAPA_REVIVE_REJECTED) == RM64_PAPA_OK);
    CHECK(read(8) == RM64_PAPA_OK && written == 1);
    CHECK(events[0].type == RM64_PAPA_EVENT_RESULT_STAGE &&
          events[0].value.result_stage == RM64_PAPA_STAGE_FAILED);
    CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_OK && result.outcome == RM64_PAPA_FAILED);
    CHECK(rm64_papa_control(session, RM64_PAPA_REVIVE_REJECTED) == RM64_PAPA_BAD_STATE);
    CHECK(read(9) == RM64_PAPA_OK && written == 0);
    rm64_papa_destroy(session);
    if (trace == AbiTrace::ContinueSound) std::puts("decline\t0");

    auto tutorial = setup;
    tutorial.mode = RM64_PAPA_DEMONSTRATION;
    CHECK(rm64_papa_create(&tutorial, data.data(), data.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE_FORCED) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_APP_FOREGROUND) == RM64_PAPA_OK);
    CHECK(read(4) == RM64_PAPA_OK && written == 0);
    CHECK(step(1) == RM64_PAPA_OK && update.countdown_picture == 2 && !update.gameplay_updated);
    CHECK(read(4) == RM64_PAPA_OK && written == 0);
    rm64_papa_destroy(session);
    if (trace == AbiTrace::ContinueSound) {
        std::puts("foreground\t0");
        return;
    }

    CHECK(rm64_papa_create(&setup, data.data(), data.size(), &session) == RM64_PAPA_OK);
    const rm64_papa_star_setup easy_chart{3, 3, 72, 18};
    const rm64_papa_star_setup invalid_stars{256, 3, 72, 18};
    CHECK(rm64_papa_configure_stars(session, &invalid_stars) == RM64_PAPA_INVALID);
    CHECK(rm64_papa_configure_stars(session, &easy_chart) == RM64_PAPA_OK);
    CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK && snap.stars == 4);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    CHECK(rm64_papa_configure_stars(session, &easy_chart) == RM64_PAPA_BAD_STATE);
    for (int i = 0; i < 4; ++i) CHECK(step(16) == RM64_PAPA_OK);
    CHECK(step(251) == RM64_PAPA_OK && step(1) == RM64_PAPA_OK);
    CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_NO_RESULT);
    CHECK(step(16) == RM64_PAPA_OK && !update.gameplay_updated);
    CHECK(read(6) == RM64_PAPA_OK && written == 1);
    CHECK(events[0].type == RM64_PAPA_EVENT_RESULT_STAGE &&
          events[0].value.result_stage == RM64_PAPA_STAGE_FAILED);
    CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_OK);
    CHECK(result.outcome == RM64_PAPA_FAILED && !result.has_natural_summary);
    CHECK(result.terminal.stage_clock_ms == 372 && result.terminal.life == 0 && result.terminal.miss == 1);
    CHECK(result.terminal.stars == 3 && result.record_score == 0 && result.finalized_score == 30);
    CHECK(rm64_papa_role_result_tips_get(session, &tips) == RM64_PAPA_NO_RESULT);
    CHECK(step(16) == RM64_PAPA_BAD_STATE);
    CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_OK && result.finalized_score == 30);
    rm64_papa_destroy(session);
    setup.life.life_capacity = 10000;

    CHECK(rm64_papa_create(&setup, data.data(), data.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_set_runtime_miss_immunity(session, 2) == RM64_PAPA_INVALID);
    CHECK(rm64_papa_configure_role_score_property(session, 1) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    for (int i = 0; i < 4; ++i) CHECK(step(16) == RM64_PAPA_OK);
    CHECK(rm64_papa_set_runtime_miss_immunity(session, 1) == RM64_PAPA_OK);
    CHECK(step(251) == RM64_PAPA_OK && step(1) == RM64_PAPA_OK);
    CHECK(read(4) == RM64_PAPA_OK && written == 2);
    CHECK(events[0].type == RM64_PAPA_EVENT_ROLE_NOTICE && events[0].value.role_notice.code == 16);
    CHECK(events[1].type == RM64_PAPA_EVENT_RUNTIME_MISS_IMMUNITY);
    CHECK(events[1].value.runtime_miss_immunity.note_id == 21 && events[1].value.runtime_miss_immunity.stage_clock_ms == 371);
    CHECK(read(6) == RM64_PAPA_OK && written == 1 && events[0].type == RM64_PAPA_EVENT_JUDGEMENT);
    CHECK(events[0].value.judgement.adjusted_grade == 3 && events[0].value.judgement.life == 10000);
    CHECK(step(1628) == RM64_PAPA_OK && rm64_papa_result_get(session, &result) == RM64_PAPA_OK);
    CHECK(result.outcome == RM64_PAPA_COMPLETED && result.finalized_score == 10 && result.record_score == 10);
    CHECK(rm64_papa_role_result_tips_get(session, &tips) == RM64_PAPA_OK && tips.count == 1);
    CHECK(tips.rows[0].property_id == 18 && tips.rows[0].value == 0);
    rm64_papa_destroy(session);

    setup.round_id = 58;
    data = encode(xml);
    CHECK(rm64_papa_create(&setup, data.data(), data.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_QUIT) == RM64_PAPA_OK);
    CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_OK);
    CHECK(result.terminal.round_id == 58 && result.outcome == RM64_PAPA_QUIT_OUTCOME);
    CHECK(result.terminal.latest_event_sequence == 3 && result.record_score == 0 && !result.has_natural_summary);
    CHECK(result.finalized_score == 0);
    CHECK(rm64_papa_role_result_tips_get(session, &tips) == RM64_PAPA_NO_RESULT);
    rm64_papa_destroy(session);

    const rm64_papa_judgement_items items{1, 1};
    const rm64_papa_judgement_items invalid_items{0, -1};
    CHECK(rm64_papa_create(&setup, data.data(), data.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_configure_judgement_items(session, &invalid_items) == RM64_PAPA_INVALID);
    CHECK(rm64_papa_configure_judgement_items(session, &items) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    CHECK(rm64_papa_configure_judgement_items(session, &items) == RM64_PAPA_BAD_STATE);
    for (int i = 0; i < 4; ++i) CHECK(step(16) == RM64_PAPA_OK);
    CHECK(step(251) == RM64_PAPA_OK && step(1) == RM64_PAPA_OK);
    CHECK(read(4) == RM64_PAPA_OK && written == 2);
    for (unsigned i = 0; i < 2; ++i) {
        CHECK(events[i].type == RM64_PAPA_EVENT_JUDGEMENT_ITEM);
        const auto& effect = events[i].value.judgement_item;
        CHECK(effect.effect_id == 101 + i && effect.remaining == 0 && effect.note_id == 21);
    }
    CHECK(read(6) == RM64_PAPA_OK && written == 1);
    CHECK(events[0].type == RM64_PAPA_EVENT_JUDGEMENT && events[0].value.judgement.adjusted_grade == 1);
    rm64_papa_item_state item_state{};
    CHECK(rm64_papa_item_state_get(session, &item_state) == RM64_PAPA_OK);
    CHECK(item_state.judgement_items.miss_to_great == 0 && item_state.judgement_items.great_to_perfect == 0);
    rm64_papa_item_hud item_hud{};
    CHECK(rm64_papa_item_hud_get(session, &item_hud) == RM64_PAPA_OK && item_hud.count == 0);
    const std::uint16_t accepted_effects[]{101, 102, 103, 123, 220, 101};
    CHECK(rm64_papa_apply_item_effects(session, accepted_effects, 6) == RM64_PAPA_OK);
    CHECK(read(7) == RM64_PAPA_OK && written == 1 && events[0].type == RM64_PAPA_EVENT_ITEM_STAR_GAIN);
    CHECK(rm64_papa_item_state_get(session, &item_state) == RM64_PAPA_OK);
    CHECK(item_state.judgement_items.miss_to_great == 19 && item_state.judgement_items.great_to_perfect == 5);
    CHECK(item_state.miss_immunity == 1 && item_state.star_gain_per_hit == 1.5f);
    CHECK(rm64_papa_item_hud_get(session, &item_hud) == RM64_PAPA_OK && item_hud.count == 3);
    CHECK(item_hud.rows[0].indicator_id == 101 && item_hud.rows[0].remaining == 19);
    CHECK(item_hud.rows[1].indicator_id == 102 && item_hud.rows[1].remaining == 5);
    CHECK(item_hud.rows[2].indicator_id == 122 && item_hud.rows[2].remaining == -1);
    CHECK(rm64_papa_apply_item_effects(session, nullptr, 0) == RM64_PAPA_OK);
    CHECK(rm64_papa_item_state_get(session, &item_state) == RM64_PAPA_OK);
    CHECK(item_state.judgement_items.miss_to_great == 0 && item_state.judgement_items.great_to_perfect == 0);
    CHECK(item_state.miss_immunity == 0 && item_state.star_gain_per_hit == 1.5f);
    CHECK(rm64_papa_item_hud_get(session, &item_hud) == RM64_PAPA_OK && item_hud.count == 0);
    rm64_papa_destroy(session);

    setup.role.id = 1002;
    setup.role.revive_cooldown_seconds_16 = 1;
    setup.life.life_capacity = 950;
    CHECK(rm64_papa_create(&setup, data.data(), data.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    for (int i = 0; i < 4; ++i) CHECK(step(16) == RM64_PAPA_OK);
    CHECK(step(251) == RM64_PAPA_OK && step(1) == RM64_PAPA_OK);
    CHECK(step(16) == RM64_PAPA_OK && read(6) == RM64_PAPA_OK && written == 1);
    CHECK(events[0].type == RM64_PAPA_EVENT_ROLE_REVIVE);
    CHECK(events[0].value.role_revival.stage_clock_ms == 372 && events[0].value.role_revival.restored_life == 950);
    rm64_papa_role_revive_state role_state{};
    CHECK(rm64_papa_role_revive_state_get(session, &role_state) == RM64_PAPA_OK);
    CHECK(role_state.enabled && role_state.cooldown_display_seconds == 1 && role_state.last_revive_ms == 268);
    rm64_papa_destroy(session);

    const std::array camera_ticks{100, 300, 200, 200, 400};
    std::string camera_list = "<mCamList>";
    for (std::size_t i = 0; i < camera_ticks.size(); ++i) {
        camera_list += "<CNoteCamData><mIdx>" + std::to_string(i) + "</mIdx><mGrid>0</mGrid><mTick>" +
            std::to_string(camera_ticks[i]) + "</mTick><mPos><x>" + std::to_string(100 * (i + 1)) +
            "</x><y>0</y></mPos><mSize>320</mSize></CNoteCamData>";
    }
    camera_list += "</mCamList>";
    auto key_order_chart = xml;
    constexpr std::string_view empty_camera_list = "<mCamList/>";
    key_order_chart.replace(key_order_chart.find(empty_camera_list), empty_camera_list.size(), camera_list);
    data = encode(key_order_chart);
    setup.saved_offset_ms = -120;
    CHECK(rm64_papa_create(&setup, data.data(), data.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    for (int i = 0; i < 4; ++i) CHECK(step(0) == RM64_PAPA_OK);
    CHECK(step(250) == RM64_PAPA_OK && update.gameplay_updated);
    CHECK(rm64_papa_timeline_get(session, &timeline) == RM64_PAPA_OK);
    CHECK(timeline.stage_clock_ms == 250 && timeline.camera.x == 175);
    CHECK(step(50) == RM64_PAPA_OK && update.gameplay_updated);
    rm64_papa_camera_pose authored{};
    CHECK(rm64_papa_camera_at(session, 250, &authored) == RM64_PAPA_OK && authored.x == 175);
    for (int i = 0; i < 2; ++i) {
        CHECK(rm64_papa_timeline_get(session, &timeline) == RM64_PAPA_OK);
        CHECK(timeline.stage_clock_ms == 300 && timeline.camera.x == 450);
    }
    rm64_papa_destroy(session);
}

void session_abi_interruptions(const std::string& bytes, bool trace, bool interlocks = false) {
    constexpr rm64_papa_setup setup{58, RM64_PAPA_ORDINARY, 117, 0,
        {1002, 80, 0, 0, 0, 0, 0, 0, 0, 0}, {10000, 38, 950, 0, 0}};
    rm64_papa_session* session = nullptr;
    CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE_FORCED) == RM64_PAPA_BAD_STATE);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    rm64_papa_snapshot_data snap{};
    CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK);
    auto sequence = snap.latest_event_sequence;
    std::vector<rm64_papa_judgement_event> grades;
    if (trace) std::puts("op\tdelta\tstage_ms\tpaused\tgameplay\tpicture\twithdraw\tpause\tresume");
    const auto report = [&](const char* label, int delta, const rm64_papa_frame_output& frame) {
        rm64_papa_event events[12];
        std::uint32_t count;
        CHECK(rm64_papa_read_events(session, sequence, events, 12, &count) == RM64_PAPA_OK);
        int pauses = 0, resumes = 0;
        for (std::uint32_t i = 0; i < count; ++i) {
            const auto& event = events[i];
            CHECK(event.sequence == ++sequence);
            if (event.type == RM64_PAPA_EVENT_JUDGEMENT) grades.push_back(event.value.judgement);
            if (event.type == RM64_PAPA_EVENT_MUSIC) {
                pauses += event.value.music == RM64_PAPA_MUSIC_PAUSE;
                resumes += event.value.music == RM64_PAPA_MUSIC_RESUME;
            }
        }
        CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK && snap.latest_event_sequence == sequence);
        if (trace) {
            std::printf("%s\t%d\t%d\t%d\t%u\t%d\t%u\t%d\t%d\n", label, delta, snap.stage_clock_ms,
                        snap.phase == RM64_PAPA_PHASE_PAUSED, frame.gameplay_updated, frame.countdown_picture,
                        frame.withdraw_countdown, pauses, resumes);
        }
        return std::pair{pauses, resumes};
    };
    const auto control = [&](const char* label, std::uint32_t action, std::int32_t expected, int pauses) {
        CHECK(rm64_papa_control(session, action) == expected);
        rm64_papa_frame_output empty{};
        empty.countdown_picture = -1;
        CHECK((report(label, 0, empty) == std::pair{pauses, 0}));
    };
    const auto frame = [&](const char* label, int delta, int resumes = 0, std::uint32_t gates = 0,
                           const rm64_papa_input* inputs = nullptr, std::uint32_t count = 0) {
        const rm64_papa_frame_input input{delta, gates, 836.26355, 645.6537, 298.7};
        rm64_papa_frame_output output{};
        CHECK(rm64_papa_step(session, &input, inputs, count, &output) == RM64_PAPA_OK);
        CHECK(!output.ignored_inputs);
        CHECK((report(label, delta, output) == std::pair{0, resumes}));
        return output;
    };
    const auto owners = [&](std::size_t expected, bool retained_first) {
        rm64_papa_contact_state contacts[2];
        std::uint32_t count;
        CHECK(rm64_papa_read_contacts(session, 0, contacts, 2, &count) == RM64_PAPA_OK && count == expected);
        if (retained_first) CHECK(contacts[0].id == 7 && contacts[0].matched_note_id == 0 && contacts[0].has_matched_note);
        CHECK(contacts[count - 1].id == 17 && contacts[count - 1].has_matched_note);
        CHECK(contacts[count - 1].matched_note_id == 1 && contacts[count - 1].last_match_clock_ms == 4749);
    };

    control("manual_before_first", RM64_PAPA_PAUSE, RM64_PAPA_OK, 1);
    control("manual_again", RM64_PAPA_PAUSE, RM64_PAPA_BAD_STATE, 0);
    control("continue_initial", RM64_PAPA_CONTINUE, RM64_PAPA_OK, 0);
    CHECK(frame("initial_countdown_3", 3000).countdown_picture == 2);
    CHECK(frame("initial_resume", 16, 1).gameplay_updated == 0);
    CHECK(frame("show_pair", 3685).gameplay_updated && snap.stage_clock_ms == 3805);
    CHECK(frame("approach_pair", 944).gameplay_updated && snap.stage_clock_ms == 4749);
    const rm64_papa_input pair[]{{RM64_PAPA_DOWN, 7, 353, 260}, {RM64_PAPA_DOWN, 17, 610, 454}};
    CHECK(frame("bind_pair", 16, 0, 0, pair, 2).gameplay_updated);
    CHECK(grades.size() == 2 && grades[0].contact_id == 7 && grades[1].contact_id == 17);
    CHECK(grades[0].note_id == 0 && grades[1].note_id == 1);
    owners(2, true);

    control("manual_with_pair", RM64_PAPA_PAUSE, RM64_PAPA_OK, 1);
    CHECK(!frame("paused_no_input", 4000).gameplay_updated && snap.stage_clock_ms == 4765);
    owners(2, true);
    control("continue_pair", RM64_PAPA_CONTINUE, RM64_PAPA_OK, 0);
    CHECK(frame("pair_countdown_3", 1000).countdown_picture == 2);
    control("manual_during_countdown", RM64_PAPA_PAUSE, RM64_PAPA_BAD_STATE, 0);
    control("inactive_during_countdown", RM64_PAPA_PAUSE_FORCED, RM64_PAPA_OK, 1);
    control("inactive_again", RM64_PAPA_PAUSE_FORCED, RM64_PAPA_OK, 1);
    owners(2, true);
    const rm64_papa_input up{RM64_PAPA_UP, 7, 353, 260};
    CHECK(!frame("up_while_paused", 5000, 0, 0, &up, 1).gameplay_updated && snap.stage_clock_ms == 4765);
    CHECK(grades.size() == 3 && grades.back().kind == RM64_PAPA_NOTE_EARLY_UP);
    CHECK(grades.back().stage_clock_ms == 4765 && grades.back().note_id == 0);
    owners(1, false);
    control("continue_after_inactive", RM64_PAPA_CONTINUE, RM64_PAPA_OK, 0);
    CHECK(frame("new_countdown_3", 1000).countdown_picture == 2);
    if (interlocks) {
        const auto items = frame("items_hold_countdown", 4500, 0, RM64_PAPA_GATE_ITEMS);
        CHECK(items.countdown_picture == -1 && !items.gameplay_updated && !items.withdraw_countdown);
        const auto role = frame("role_holds_countdown", 4500, 0, RM64_PAPA_GATE_ROLE_MASK);
        CHECK(role.countdown_picture == -1 && !role.gameplay_updated && !role.withdraw_countdown);
        CHECK(snap.stage_clock_ms == 4765 && grades.size() == 3);
        owners(1, false);
    }
    CHECK(frame("new_countdown_2", 1000).countdown_picture == 1);
    if (interlocks) {
        CHECK(frame("countdown_zero_boundary", 1000).countdown_picture == 0);
        control("manual_at_zero", RM64_PAPA_PAUSE, RM64_PAPA_OK, 1);
        CHECK(snap.stage_clock_ms == 4765 && grades.size() == 3);
        control("continue_from_zero", RM64_PAPA_CONTINUE, RM64_PAPA_OK, 0);
        CHECK(frame("restarted_countdown_3", 1000).countdown_picture == 2);
        CHECK(frame("restarted_countdown_2", 1000).countdown_picture == 1);
    }
    CHECK(frame("new_countdown_1", 1001).countdown_picture == 0);
    if (interlocks) {
        const auto role = frame("role_holds_expired_overlay", 16, 0,
                                RM64_PAPA_GATE_ROLE_MASK | RM64_PAPA_GATE_COUNTDOWN);
        CHECK(role.countdown_picture == -1 && !role.gameplay_updated && !role.withdraw_countdown);
        owners(1, false);
    }
    CHECK(frame("withdraw_overshoot", 16, 0, RM64_PAPA_GATE_COUNTDOWN).withdraw_countdown);
    CHECK(!frame("resume_pair_audio", 16, 1).gameplay_updated && snap.stage_clock_ms == 4765);
    CHECK(frame("reopen_pair", 16).gameplay_updated && snap.stage_clock_ms == 4781);
    CHECK(grades.size() == 4 && grades.back().kind == RM64_PAPA_NOTE_SEGMENT);
    CHECK(grades.back().stage_clock_ms == 4765 && grades.back().note_id == 1 && grades.back().contact_id == 17);
    owners(1, false);
    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_QUIT) == RM64_PAPA_OK);
    rm64_papa_result previous{};
    CHECK(rm64_papa_result_get(session, &previous) == RM64_PAPA_OK);
    CHECK(previous.terminal.round_id == 58 && previous.outcome == RM64_PAPA_QUIT_OUTCOME);
    CHECK(previous.record_score == 36 && !previous.has_natural_summary);
    rm64_papa_destroy(session);

    auto retry_setup = setup;
    retry_setup.round_id = 59;
    CHECK(rm64_papa_create(&retry_setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK && snap.stage_clock_ms == 120);
    CHECK(snap.round_id == 59 && snap.score == 0 && snap.miss == 0 && snap.life == 10000);
    rm64_papa_contact_state contact{};
    std::uint32_t count;
    CHECK(rm64_papa_read_contacts(session, 0, &contact, 1, &count) == RM64_PAPA_OK && count == 0);
    CHECK(rm64_papa_result_get(session, &previous) == RM64_PAPA_NO_RESULT);
    rm64_papa_destroy(session);
    if (!trace) {
        std::puts("PASS_PAPA_184_C_ABI_INTERRUPTION pair=7,17 paused_ms=4765 retained=17 resumed_ms=4781");
        std::puts("PASS_PAPA_184_C_ABI_RETRY_ISOLATION quit_score=36 new_score=0 new_contacts=0");
    }
}

constexpr rm64_papa_setup dream_replay_setup{59, RM64_PAPA_ORDINARY, 117, 0,
    {1017, 999, 0, 0, 0, 0, 0, 0, 99999, 99999}, {10000, 38, 950, 0, 0}};

void session_abi_real_chart(const std::string& bytes, bool terminal_trace = false) {
    rm64_papa_session* session = nullptr;
    CHECK(rm64_papa_create(&dream_replay_setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_configure_stars(session, &normal_184_stars) == RM64_PAPA_OK);
    rm64_papa_role_feedback role_feedback{};
    CHECK(rm64_papa_role_feedback_get(session, &role_feedback) == RM64_PAPA_OK);
    CHECK(role_feedback.perfect_added == 0 && role_feedback.miss_reduced == 0);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    std::uint64_t cursor = 0;
    std::uint32_t stage = 0;
    std::array<std::uint8_t, RM64_PAPA_RESULT_SUMMARY_SIZE> summary{};
    bool have_summary = false;
    std::uint32_t judgements = 0;
    rm64_papa_result result{};
    const auto drain = [&] {
        rm64_papa_event event{};
        std::uint32_t count;
        while (true) {
            CHECK(rm64_papa_read_events(session, cursor, &event, 1, &count) == RM64_PAPA_OK);
            if (count == 0) return;
            CHECK(event.sequence == ++cursor);
            if (event.type == RM64_PAPA_EVENT_RESULT_SUMMARY) {
                CHECK(!have_summary && stage == 0);
                std::copy_n(event.value.result_summary, summary.size(), summary.begin());
                have_summary = true;
            } else if (event.type == RM64_PAPA_EVENT_RESULT_STAGE) {
                CHECK(have_summary && stage == 0);
                stage = event.value.result_stage;
            }
            if (event.type != RM64_PAPA_EVENT_JUDGEMENT) continue;
            const auto& judgement = event.value.judgement;
            CHECK(judgement.adjusted_grade == 0 && !judgement.has_contact);
            CHECK(judgement.score == static_cast<int>(++judgements) * 12);
        }
    };
    drain();
    int steps = 0;
    for (; steps < 7500; ++steps) {
        const rm64_papa_frame_input frame{16 + steps % 2, 0, 0, 0, 320};
        rm64_papa_frame_output update{};
        CHECK(rm64_papa_step(session, &frame, nullptr, 0, &update) == RM64_PAPA_OK);
        drain();
        if (rm64_papa_result_get(session, &result) == RM64_PAPA_OK) break;
    }
    CHECK(steps < 7500 && result.terminal.round_id == 59 && result.outcome == RM64_PAPA_COMPLETED);
    CHECK(judgements == 375 && result.terminal.amazing == 375 && result.terminal.miss == 0);
    CHECK(have_summary && stage == RM64_PAPA_STAGE_RESULT);
    CHECK(result.record_score == 4810 && result.finalized_score == 4810);
    CHECK(result.chart_hit_ratio == 184.0f / 195.0f);
    rm64_papa_role_result_tips tips{};
    CHECK(rm64_papa_role_result_tips_get(session, &tips) == RM64_PAPA_OK && tips.count == 2);
    CHECK(tips.rows[0].property_id == 9 && tips.rows[0].kind == 2 && tips.rows[0].value == 375);
    CHECK(tips.rows[1].property_id == 8 && tips.rows[1].kind == 3 && tips.rows[1].value == 184);
    CHECK(rm64_papa_role_feedback_get(session, &role_feedback) == RM64_PAPA_OK);
    CHECK(role_feedback.perfect_added == 375 && role_feedback.miss_reduced == 184);
    CHECK(rm64_papa_control(session, RM64_PAPA_QUIT) == RM64_PAPA_BAD_STATE);
    CHECK(rm64_papa_role_feedback_get(session, &role_feedback) == RM64_PAPA_OK);
    CHECK(role_feedback.perfect_added == 375 && role_feedback.miss_reduced == 184);
    if (terminal_trace) {
        std::printf("%u\t%d\t%d\t%d\t", stage, result.terminal.score, result.finalized_score, result.record_score);
        for (const auto byte : summary) std::printf("%02x", static_cast<unsigned>(byte));
        std::printf("\t%08x\n", float_word(result.chart_hit_ratio));
    } else {
        std::printf("PASS_PAPA_184_C_ABI_ROLE_FEEDBACK perfect_added=%u miss_reduced=%u\n",
                    role_feedback.perfect_added, role_feedback.miss_reduced);
        std::printf("PASS_PAPA_184_C_ABI_REAL_ROUND events=%llu judgements=%u score=%d stage_ms=%d\n",
                    static_cast<unsigned long long>(cursor), judgements, result.record_score, result.terminal.stage_clock_ms);
    }
    rm64_papa_destroy(session);
}

constexpr rm64_papa_setup ordinary_replay_setup{60, RM64_PAPA_ORDINARY, 117, 0,
    {1004, 100, 0, 15, 0, 30, 0, 0, 0, 0}, {25000, 38, 380, 0, 0}};

void role_intro_trace(const std::string& bytes) {
    std::puts("case\tphase\tdelta_ms\tstage_ms\tresume\tleave\tactive");
    for (const bool overshoot : {false, true}) {
        const auto* label = overshoot ? "overshoot_paused" : "exact";
        rm64_papa_session* session = nullptr;
        CHECK(rm64_papa_create(&ordinary_replay_setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
        CHECK(rm64_papa_control(session, RM64_PAPA_ROLE_INTRO_ARRIVED) == RM64_PAPA_BAD_STATE);
        CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
        const auto step = [&](const char* phase, int delta, bool mask, bool resume, bool leave, bool active) {
            rm64_papa_snapshot_data before{}, after{};
            rm64_papa_frame_output frame{};
            CHECK(rm64_papa_snapshot(session, &before) == RM64_PAPA_OK);
            CHECK(rm64_papa_step_chart(session, delta, mask ? RM64_PAPA_GATE_ROLE_MASK : 0,
                                       nullptr, 0, &frame) == RM64_PAPA_OK);
            CHECK(rm64_papa_snapshot(session, &after) == RM64_PAPA_OK);
            std::array<rm64_papa_event, 2> events{};
            std::uint32_t count = 0;
            CHECK(rm64_papa_read_events(session, before.latest_event_sequence, events.data(), events.size(),
                                       &count) == RM64_PAPA_OK);
            const bool resumed = count == 1 && events[0].type == RM64_PAPA_EVENT_MUSIC &&
                                 events[0].value.music == RM64_PAPA_MUSIC_RESUME;
            const bool departing = count == 1 && events[0].type == RM64_PAPA_EVENT_ROLE_INTRO_EXIT;
            CHECK(count == static_cast<unsigned>(resume) + static_cast<unsigned>(leave));
            CHECK(resumed == resume && departing == leave && frame.gameplay_updated == active);
            CHECK(after.stage_clock_ms == (active ? 136 : 120));
            std::printf("%s\t%s\t%d\t%d\t%d\t%d\t%u\n", label, phase, delta, after.stage_clock_ms,
                        resumed, departing, frame.gameplay_updated);
        };
        step("entering", 4000, true, false, false, false);
        CHECK(rm64_papa_control(session, RM64_PAPA_ROLE_INTRO_ARRIVED) == RM64_PAPA_OK);
        if (overshoot) {
            CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE_FORCED) == RM64_PAPA_OK);
            step("crossing", 3001, true, false, false, false);
        } else {
            step("holding", 2999, true, false, false, false);
            step("crossing", 1, true, false, false, false);
        }
        step("leave", 0, true, false, true, false);
        step("still_visible", 600, true, false, false, false);
        if (overshoot) {
            step("still_paused", 16, false, false, false, false);
        } else {
            for (const auto* phase : {"buffer_1", "buffer_2", "buffer_3"}) {
                step(phase, 16, false, false, false, false);
            }
            step("resume", 16, false, true, false, false);
            step("first_gameplay", 16, false, false, false, true);
        }
        rm64_papa_destroy(session);
    }
}

void session_long_slide_link_readmission(const std::string& bytes) {
    auto setup = ordinary_replay_setup;
    setup.selected_song_seconds = 148;
    rm64_papa_session* session = nullptr;
    CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    const auto step = [&](int delta, bool updated = true) {
        rm64_papa_frame_output frame{};
        CHECK(rm64_papa_step_chart(session, delta, 0, nullptr, 0, &frame) == RM64_PAPA_OK);
        CHECK(frame.gameplay_updated == updated);
    };
    const auto find = [&]() -> std::optional<std::pair<rm64_papa_note_pose, rm64_papa_note_overlays>> {
        rm64_papa_pose_data frame{};
        CHECK(rm64_papa_pose_snapshot(session, &frame) == RM64_PAPA_OK);
        for (std::uint32_t i = 0; i < frame.active_note_count; ++i) {
            rm64_papa_note_pose note{};
            std::uint32_t count = 0;
            CHECK(rm64_papa_read_notes(session, i, &note, 1, &count) == RM64_PAPA_OK && count == 1);
            if (note.id != 208) continue;
            rm64_papa_note_overlays overlay{};
            CHECK(rm64_papa_read_note_overlays(session, i, &overlay, 1, &count) == RM64_PAPA_OK && count == 1);
            return std::pair{note, overlay};
        }
        return std::nullopt;
    };
    for (int i = 0; i < 4; ++i) step(0, false);
    step(87543 - 120);
    step(17);
    step(88647 - 87560);
    const auto visible = find();
    CHECK(visible && visible->second.has_link && visible->second.link_alpha == 255);
    step(17);
    const auto late = find();
    CHECK(late && !late->second.has_link && late->first.state == RM64_PAPA_ACTOR_CLOSED);
    step(89123 - 88664);
    for (int i = 0; i < 16 && find(); ++i) step(0);
    CHECK(!find());

    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE) == RM64_PAPA_OK);
    const auto save = [](void*, std::int32_t value) -> std::int32_t { return value == -1000; };
    CHECK(rm64_papa_adjust_paused_offset(session, -1000, save, nullptr) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
    step(3000, false);
    step(0, false);
    rm64_papa_snapshot_data before{};
    CHECK(rm64_papa_snapshot(session, &before) == RM64_PAPA_OK);
    step(17);
    const auto reentered = find();
    CHECK(reentered && reentered->first.state == RM64_PAPA_ACTOR_CLOSED && reentered->second.has_link);
    const auto& prior = visible->second;
    const auto& current = reentered->second;
    CHECK(current.link_alpha == prior.link_alpha && current.link_anchor_x == prior.link_anchor_x &&
          current.link_anchor_y == prior.link_anchor_y && current.link_scale == prior.link_scale);
    rm64_papa_snapshot_data after{};
    CHECK(rm64_papa_snapshot(session, &after) == RM64_PAPA_OK);
    for (auto seq = before.latest_event_sequence; seq < after.latest_event_sequence; ++seq) {
        rm64_papa_event event{};
        std::uint32_t count = 0;
        CHECK(rm64_papa_read_events(session, seq, &event, 1, &count) == RM64_PAPA_OK && count == 1);
        CHECK(event.type != RM64_PAPA_EVENT_JUDGEMENT || event.value.judgement.note_id != 208);
    }
    rm64_papa_destroy(session);
    std::printf("PASS_PAPA_184_LINK_READMISSION note=208 state=%u anchor=%d,%d alpha=%u\n",
                reentered->first.state, current.link_anchor_x, current.link_anchor_y, current.link_alpha);
}

void session_slide_uv_trace(const std::string& bytes, bool rewind = false) {
    auto setup = ordinary_replay_setup;
    setup.selected_song_seconds = 133;
    const auto begin = [&](const rm64_papa_slide_uv_clock* carry) {
        rm64_papa_session* session = nullptr;
        CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
        rm64_papa_slide_uv_clock empty{};
        CHECK(rm64_papa_slide_uv_clock_get(session, &empty) == RM64_PAPA_OK && !empty.initialized);
        if (carry) CHECK(rm64_papa_configure_slide_uv_clock(session, carry) == RM64_PAPA_OK);
        CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
        CHECK(rm64_papa_configure_slide_uv_clock(session, &empty) == RM64_PAPA_BAD_STATE);
        return session;
    };
    const auto step = [](rm64_papa_session* session, std::int32_t delta, bool updated) {
        rm64_papa_frame_output frame{};
        CHECK(rm64_papa_step_chart(session, delta, 0, nullptr, 0, &frame) == RM64_PAPA_OK);
        CHECK(frame.gameplay_updated == updated);
    };
    const auto admit_first = [&](rm64_papa_session* session) {
        for (auto i = 0; i < 4; ++i) step(session, 0, false);
        step(session, 15363 - 120, true);
        step(session, 17, true);
    };
    const auto record = [](rm64_papa_session* session, const char* phase, int note, int expected_pose) {
        rm64_papa_slide_uv_clock clock{};
        CHECK(rm64_papa_slide_uv_clock_get(session, &clock) == RM64_PAPA_OK);
        CHECK(clock.initialized && clock.previous_pose_ms == expected_pose);
        std::array<rm64_papa_ribbon_vertex, 24> vertices{}, again{}, base{};
        std::uint32_t first = 0, count = 0, other_count = 0;
        do {
            CHECK(rm64_papa_read_slide_overlay(session, note, first, vertices.data(), vertices.size(), &count) == RM64_PAPA_OK);
            CHECK(rm64_papa_read_slide_overlay(session, note, first, again.data(), again.size(), &other_count) == RM64_PAPA_OK);
            CHECK(count == other_count);
            CHECK(rm64_papa_read_ribbon(session, note, first, base.data(), base.size(), &other_count) == RM64_PAPA_OK);
            CHECK(count == other_count);
            for (std::uint32_t i = 0; i < count; ++i) {
                const auto& vertex = vertices[i];
                CHECK(float_word(vertex.v) == float_word(again[i].v));
                CHECK(vertex.x == base[i].x && vertex.y == base[i].y && vertex.u == base[i].u);
                std::printf("%s\t%d\t%d\t%u\t%08x\t%08x\n", phase, note, clock.previous_pose_ms,
                            first + i, float_word(base[i].v), float_word(vertex.v));
            }
            first += count;
        } while (count == vertices.size());
        CHECK(first == 108);
    };

    std::puts("phase\tnote\tpose_ms\tvertex\tbase_v_bits\toverlay_v_bits");
    auto* session = begin(nullptr);
    admit_first(session);
    record(session, "first", 17, 15430);
    step(session, 660, true);
    record(session, "advance", 17, 16090);
    step(session, 6, true);
    record(session, "overlap_17", 17, 16096);
    record(session, "overlap_18", 18, 16096);

    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE) == RM64_PAPA_OK);
    step(session, 4000, false);
    if (rewind) {
        const auto save = [](void*, std::int32_t value) -> std::int32_t { return value == -1000; };
        CHECK(rm64_papa_adjust_paused_offset(session, -1000, save, nullptr) == RM64_PAPA_OK);
    }
    record(session, "paused_17", 17, 16096);
    record(session, "paused_18", 18, 16096);
    CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
    for (auto i = 0; i < 3; ++i) step(session, 1000, false);
    step(session, 0, false); // Resume is also a held frame.
    step(session, 17, true);
    if (rewind) {
        const auto record_rewound = [&](const char* phase, int expected_clock,
                                         std::array<std::int64_t, 2> native_counts) {
            rm64_papa_pose_data frame{};
            CHECK(rm64_papa_pose_snapshot(session, &frame) == RM64_PAPA_OK);
            CHECK(frame.note_pose_clock_ms == expected_clock);
            unsigned found = 0;
            for (std::uint32_t i = 0; i < frame.active_note_count; ++i) {
                rm64_papa_note_pose note{};
                std::uint32_t written = 0;
                CHECK(rm64_papa_read_notes(session, i, &note, 1, &written) == RM64_PAPA_OK && written == 1);
                if (note.id != 17 && note.id != 18) continue;
                const bool hidden = expected_clock <= note.show_tick_ms;
                CHECK(note.draw_factor == (hidden ? 0.0f : 1.0f));
                rm64_papa_path_draw_ranges ranges{};
                CHECK(rm64_papa_path_draw_ranges_at(session, i, &ranges) == RM64_PAPA_OK);
                CHECK(ranges.has_path && ranges.body.first == 0);
                CHECK(ranges.body.count == native_counts[note.id - 17]);
                CHECK(ranges.secondary.first == ranges.body.first && ranges.secondary.count == ranges.body.count);
                record(session, phase, note.id, expected_clock);
                ++found;
            }
            CHECK(found == 2);
        };
        record_rewound("continued_behind_show", 15113, {0, 0});
        step(session, 317, true);
        record_rewound("first_visible", 15430, {18, 0});
        step(session, 666, true);
        record_rewound("both_visible", 16096, {108, 18});
        rm64_papa_destroy(session);
        return;
    }
    record(session, "continued_17", 17, 16113);
    record(session, "continued_18", 18, 16113);

    CHECK(rm64_papa_control(session, RM64_PAPA_QUIT) == RM64_PAPA_OK);
    rm64_papa_slide_uv_clock carry{};
    CHECK(rm64_papa_slide_uv_clock_get(session, &carry) == RM64_PAPA_OK);
    CHECK(carry.initialized && carry.previous_pose_ms == 16113);
    rm64_papa_destroy(session);
    ++setup.round_id;
    session = begin(&carry);
    admit_first(session);
    record(session, "restart", 17, 15430);
    rm64_papa_destroy(session);
    ++setup.round_id;
    session = begin(nullptr);
    admit_first(session);
    record(session, "cold", 17, 15430);
    rm64_papa_destroy(session);
}

rm64_papa_setup device_replay_setup() {
    rm64_papa_setup setup{62, RM64_PAPA_ORDINARY, 117, 0,
        {1002, 80, 12, 0, 0, 0, 60, 0, 0, 0}, {}};
    CHECK(rm64_papa_setup_role_life(&setup, 0, 0, 45) == RM64_PAPA_OK);
    return setup;
}

void role_life_config_contract() {
    auto setup = device_replay_setup();
    setup.life.starting_star_bonus = 72;
    setup.life.star_loss_per_miss = 18;
    CHECK(rm64_papa_setup_role_life(&setup, 0, 0, 45) == RM64_PAPA_OK);
    CHECK(setup.round_id == 62 && setup.selected_song_seconds == 117 && setup.role.id == 1002);
    const auto& life = setup.life;
    CHECK(life.life_capacity == 10000 && life.life_per_hit == 55 && life.life_per_miss == 950);
    CHECK(life.starting_star_bonus == 72 && life.star_loss_per_miss == 18);
    CHECK(rm64_papa_setup_role_life(nullptr, 0, 0, 0) == RM64_PAPA_INVALID);

    PapaResultLedger ledger({life.life_capacity, life.life_per_hit, life.life_per_miss,
                             life.starting_star_bonus, life.star_loss_per_miss});
    CHECK(ledger.submit(3, false, false) && ledger.life() == 9050);
    CHECK(ledger.submit(0, true, false) && ledger.life() == 9105);
}

void role_life_config_trace() {
    rm64_papa_setup setup{};
    std::int32_t property_2, property_4, property_5;
    while (std::scanf("%d %d %d", &property_2, &property_4, &property_5) == 3) {
        CHECK(rm64_papa_setup_role_life(&setup, property_2, property_4, property_5) == RM64_PAPA_OK);
        const auto& life = setup.life;
        std::printf("%d\t%d\t%d\n", life.life_capacity, life.life_per_hit, life.life_per_miss);
    }
}

void trace_replay_event(const rm64_papa_event& event, std::int32_t stage_ms, bool role_notices, bool items);
void trace_replay_feedback(const rm64_papa_session* session);
void trace_replay_terminal(const rm64_papa_result& completed, const rm64_papa_session* details = nullptr);

void session_abi_device_pause_pair(const std::string& bytes, bool trace = false, bool after_continue = false) {
    enum class PauseInput { Hold, EarlyUp, ProtectedEarlyUp, EarlyUpAfterContinue };
    for (const auto input : {PauseInput::Hold, PauseInput::EarlyUp, PauseInput::ProtectedEarlyUp,
                            PauseInput::EarlyUpAfterContinue}) {
        const bool late_up = input == PauseInput::EarlyUpAfterContinue;
        if (late_up != after_continue) continue;
        const bool release_upper = input != PauseInput::Hold;
        const bool protected_up = input == PauseInput::ProtectedEarlyUp;
        if (trace && protected_up) continue;
        if (trace) std::printf("W\t%d\n", release_upper);
        auto setup = device_replay_setup();
        if (protected_up) setup.role.long_fill_10 = 1;
        rm64_papa_session* session = nullptr;
        CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
        CHECK(rm64_papa_configure_stars(session, &normal_184_stars) == RM64_PAPA_OK);
        CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
        rm64_papa_snapshot_data snap{};
        CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK);
        auto sequence = snap.latest_event_sequence;
        std::vector<rm64_papa_judgement_event> grades;
        std::vector<std::uint32_t> notices;
        unsigned failed_handoffs = 0;
        const auto step = [&](int delta, const rm64_papa_input* edges = nullptr, std::uint32_t count = 0,
                              std::uint32_t gates = 0, bool expect_resume = false) {
            const rm64_papa_frame_input frame{delta, gates, 836.26355, 645.6537, 298.7};
            rm64_papa_frame_output output{};
            if (trace) {
                std::printf("F\t%d\t%d\t%u\n", snap.stage_clock_ms, delta, gates);
                for (std::uint32_t i = 0; i < count; ++i) {
                    const auto& edge = edges[i];
                    std::printf("I\t%u\t%u\t%d\t%d\n", edge.action, edge.id, edge.x, edge.y);
                }
            }
            CHECK(rm64_papa_step(session, &frame, edges, count, &output) == RM64_PAPA_OK);
            CHECK(!output.ignored_inputs);
            CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK);
            bool resumed = false;
            while (sequence < snap.latest_event_sequence) {
                rm64_papa_event event{};
                std::uint32_t written;
                CHECK(rm64_papa_read_events(session, sequence, &event, 1, &written) == RM64_PAPA_OK && written == 1);
                CHECK(event.sequence == ++sequence);
                if (trace) trace_replay_event(event, snap.stage_clock_ms, false, false);
                if (event.type == RM64_PAPA_EVENT_ROLE_NOTICE) {
                    const auto& notice = event.value.role_notice;
                    if (notice.stage_clock_ms > 8529) continue;
                    CHECK(notice.stage_clock_ms == 5274 && notice.note_id == 0 && notice.segment == 7);
                    CHECK(grades.size() == 16);
                    notices.push_back(notice.code);
                }
                if (event.type == RM64_PAPA_EVENT_JUDGEMENT) grades.push_back(event.value.judgement);
                if (event.type == RM64_PAPA_EVENT_MUSIC) resumed |= event.value.music == RM64_PAPA_MUSIC_RESUME;
                if (event.type == RM64_PAPA_EVENT_RESULT_STAGE) {
                    CHECK(event.value.result_stage == RM64_PAPA_STAGE_FAILED);
                    ++failed_handoffs;
                }
                CHECK(event.type != RM64_PAPA_EVENT_RESULT_SUMMARY);
            }
            CHECK(resumed == expect_resume);
            if (trace) {
                trace_replay_feedback(session);
                std::uint32_t written;
                rm64_papa_contact_state states[2];
                CHECK(rm64_papa_read_contacts(session, 0, states, 2, &written) == RM64_PAPA_OK);
                std::printf("Y\t%d\t%d\t%d\t%u\t%d\t%u\t%u", snap.stage_clock_ms, snap.score, snap.life,
                            output.gameplay_updated, output.countdown_picture, output.withdraw_countdown, resumed);
                for (std::uint32_t i = 0; i < written; ++i) {
                    std::printf("\t%u:%d", states[i].id, states[i].has_matched_note ? states[i].matched_note_id : -1);
                }
                std::putchar('\n');
            }
            return output;
        };
        const auto control = [&](std::uint32_t action) {
            CHECK(rm64_papa_control(session, action) == RM64_PAPA_OK);
            CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK);
            sequence = snap.latest_event_sequence;
            if (trace) {
                rm64_papa_hud shown{};
                CHECK(rm64_papa_hud_get(session, &shown) == RM64_PAPA_OK);
                std::printf("C\t%u\t%d\t%d\t%d\n", action, snap.stage_clock_ms, snap.score, shown.score);
            }
        };
        const auto advance_to = [&](int target) {
            while (snap.stage_clock_ms < target) {
                CHECK(step(std::min(16, target - snap.stage_clock_ms)).gameplay_updated);
            }
        };
        const auto contacts = [&](std::uint32_t expected) {
            rm64_papa_contact_state states[2];
            std::uint32_t count;
            CHECK(rm64_papa_read_contacts(session, 0, states, 2, &count) == RM64_PAPA_OK && count == expected);
            if (count == 2) {
                CHECK(states[0].id == 7 && states[0].matched_note_id == 0 && states[0].has_matched_note);
            }
            CHECK(states[count - 1].id == 17 && states[count - 1].matched_note_id == 1);
            CHECK(states[count - 1].has_matched_note && states[count - 1].last_match_clock_ms == 4749);
        };

        for (int i = 0; i < 3; ++i) CHECK(!step(0).gameplay_updated);
        CHECK(!step(0, nullptr, 0, 0, true).gameplay_updated);
        CHECK(step(3685).gameplay_updated && snap.stage_clock_ms == 3805);
        CHECK(step(944).gameplay_updated && snap.stage_clock_ms == 4749);
        const rm64_papa_input pair[]{{RM64_PAPA_DOWN, 7, 353, 260}, {RM64_PAPA_DOWN, 17, 610, 454}};
        CHECK(step(1, pair, 2).gameplay_updated);
        advance_to(5274);
        CHECK(snap.score == 192 && grades.size() == 16);
        contacts(2);
        rm64_papa_hud hud{};
        CHECK(rm64_papa_hud_get(session, &hud) == RM64_PAPA_OK && hud.has_progress);
        CHECK(hud.score == 192 && hud.stage_clock_ms < snap.stage_clock_ms);
        rm64_papa_role_charges charges{};
        CHECK(rm64_papa_role_charges_get(session, &charges) == RM64_PAPA_OK);
        CHECK(charges.property_8 == 12 && charges.property_10 == (protected_up ? 1 : 0));

        control(RM64_PAPA_PAUSE);
        CHECK(!step(370).gameplay_updated && snap.stage_clock_ms == 5274);
        if (late_up) control(RM64_PAPA_CONTINUE);
        const auto before_up = sequence;
        const rm64_papa_input upper_up{RM64_PAPA_UP, 7, 353, 260};
        CHECK(!step(late_up ? 16 : 1000, release_upper ? &upper_up : nullptr, release_upper ? 1 : 0).gameplay_updated);
        CHECK(rm64_papa_hud_get(session, &hud) == RM64_PAPA_OK && hud.score == 192);
        CHECK(rm64_papa_role_charges_get(session, &charges) == RM64_PAPA_OK);
        CHECK(charges.property_8 == (release_upper && !protected_up ? 11 : 12));
        CHECK(charges.property_10 == 0);
        contacts(release_upper ? 1 : 2);
        if (protected_up) {
            CHECK(sequence == before_up + 2 && notices == (std::vector<std::uint32_t>{19, 16}));
            CHECK(snap.stage_clock_ms == 5274 && snap.score == 192 && grades.size() == 16);
            CHECK(!step(0).gameplay_updated && sequence == before_up + 2);
            std::puts("PASS_PAPA_184_DEVICE_PAUSE_PAIR_PROTECTED_UP clock=5274 notice_only=19,16");
            rm64_papa_destroy(session);
            continue;
        }
        const auto frozen_score = release_upper ? 197 : 192;
        CHECK(snap.stage_clock_ms == 5274 && snap.score == frozen_score);
        CHECK(grades.size() == (release_upper ? 17 : 16));
        CHECK(notices == (release_upper ? std::vector<std::uint32_t>{17, 16} : std::vector<std::uint32_t>{}));
        rm64_papa_feedback_batch feedback{};
        CHECK(rm64_papa_feedback_get(session, &feedback) == RM64_PAPA_OK && feedback.count == 0);
        if (release_upper) {
            const auto& early = grades.back();
            CHECK(early.stage_clock_ms == 5274 && early.note_id == 0 && early.contact_id == 7);
            CHECK(early.segment == 7 && early.kind == RM64_PAPA_NOTE_EARLY_UP);
            CHECK(early.raw_grade == 3 && early.adjusted_grade == 2 && early.score == 197);
        }

        if (!late_up) control(RM64_PAPA_CONTINUE);
        CHECK(rm64_papa_hud_get(session, &hud) == RM64_PAPA_OK);
        const int countdown_hud = late_up ? 192 : frozen_score;
        CHECK(hud.score == countdown_hud && hud.stage_clock_ms == 5274 && hud.progress == 5274.0f / 117000.0f);
        for (int picture : {2, 1, 0}) {
            const auto output = step(late_up && picture == 2 ? 984 : 1000);
            CHECK(output.countdown_picture == picture && !output.gameplay_updated);
            CHECK(snap.stage_clock_ms == 5274 && snap.score == frozen_score);
            CHECK(rm64_papa_hud_get(session, &hud) == RM64_PAPA_OK && hud.score == countdown_hud);
        }
        CHECK(step(8, nullptr, 0, RM64_PAPA_GATE_COUNTDOWN).withdraw_countdown);
        CHECK(!step(8, nullptr, 0, 0, true).gameplay_updated && snap.stage_clock_ms == 5274);
        CHECK(step(8).gameplay_updated);
        CHECK(rm64_papa_hud_get(session, &hud) == RM64_PAPA_OK && hud.score == frozen_score);
        CHECK(rm64_papa_feedback_get(session, &feedback) == RM64_PAPA_OK);
        CHECK(feedback.count == (release_upper ? 1 : 0));
        if (release_upper) CHECK(feedback.rows[0].note_id == 0 && feedback.rows[0].adjusted_grade == 2);
        contacts(release_upper ? 1 : 2);
        advance_to(8529);
        CHECK(grades.size() == (release_upper ? 58 : 98));
        CHECK(snap.score == (release_upper ? 689 : 1176) && grades.back().note_id == 1);
        CHECK(grades.back().contact_id == 17 && grades.back().segment == 48);
        rm64_papa_role_feedback role{};
        CHECK(rm64_papa_role_feedback_get(session, &role) == RM64_PAPA_OK);
        CHECK(role.miss_reduced == (release_upper ? 1 : 0));
        const rm64_papa_input tail[]{{RM64_PAPA_UP, 7, 353, 260}, {RM64_PAPA_UP, 17, 610, 454}};
        CHECK(step(8, tail + release_upper, release_upper ? 1 : 2).gameplay_updated);
        CHECK(grades.size() == (release_upper ? 58 : 98));
        const auto tail_score = snap.score;
        while (snap.phase != RM64_PAPA_PHASE_FINISHED && snap.stage_clock_ms < 117000) step(16);
        rm64_papa_result result{};
        CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_OK && failed_handoffs == 1);
        CHECK(result.outcome == RM64_PAPA_FAILED && !result.has_natural_summary && result.terminal.life == 0);
        CHECK(result.record_score == (release_upper ? 744 : 1236));
        CHECK(result.record_score == result.terminal.score && result.finalized_score > result.record_score);

        const auto failure_clock = result.terminal.stage_clock_ms;
        rm64_papa_frame_output closed{};
        CHECK(rm64_papa_step_chart(session, 16, 0, pair, 2, &closed) == RM64_PAPA_BAD_STATE);
        std::uint32_t ignored;
        CHECK(rm64_papa_dispatch_inputs(session, pair, 2, &ignored) == RM64_PAPA_BAD_STATE);
        CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_BAD_STATE);
        rm64_papa_result frozen{};
        CHECK(rm64_papa_result_get(session, &frozen) == RM64_PAPA_OK);
        CHECK(frozen.terminal.stage_clock_ms == failure_clock && frozen.terminal.latest_event_sequence == sequence);
        CHECK(frozen.outcome == result.outcome && frozen.record_score == result.record_score &&
              frozen.finalized_score == result.finalized_score && !frozen.has_natural_summary);
        rm64_papa_event handoff{};
        std::uint32_t written;
        CHECK(rm64_papa_read_events(session, sequence - 1, &handoff, 1, &written) == RM64_PAPA_OK && written == 1);
        CHECK(handoff.sequence == sequence && handoff.type == RM64_PAPA_EVENT_RESULT_STAGE &&
              handoff.value.result_stage == RM64_PAPA_STAGE_FAILED);
        if (trace) {
            trace_replay_terminal(result);
        } else {
            std::printf("PASS_PAPA_184_DEVICE_PAUSE_PAIR release=%d frozen_clock=5274 pre_pause=192 "
                        "internal_paused_score=%d tail_score=%d failed_at=%d record_score=%d finalized_score=%d\n",
                        release_upper, frozen_score, tail_score, failure_clock, result.record_score, result.finalized_score);
        }
        rm64_papa_destroy(session);
    }
}

void session_abi_pause_at_pair_head(const std::string& bytes) {
    for (const auto scenario : {0u, 1u, 2u}) {
        const bool holds_first = scenario == 1;
        const bool release_pending_upper = scenario == 2;
        auto setup = device_replay_setup();
        setup.role.miss_protection_8 = 0;
        rm64_papa_session* session{};
        CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
        CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
        rm64_papa_snapshot_data snap{};
        const auto step = [&](int delta, const rm64_papa_input* edges = nullptr, std::uint32_t count = 0) {
            const rm64_papa_frame_input frame{delta, 0, 836.26355, 645.6537, 298.7};
            rm64_papa_frame_output output{};
            CHECK(rm64_papa_step(session, &frame, edges, count, &output) == RM64_PAPA_OK && !output.ignored_inputs);
            CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK);
            return output;
        };
        for (int i = 0; i < 4; ++i) CHECK(!step(0).gameplay_updated);
        CHECK(step(4613).gameplay_updated && snap.stage_clock_ms == 4733);
        const rm64_papa_input button_down{RM64_PAPA_DOWN, 0, 918, 40};
        const rm64_papa_input button_up{RM64_PAPA_UP, 0, 918, 40};
        CHECK(step(16, &button_down, 1).gameplay_updated && snap.stage_clock_ms == 4749 && snap.score == 0);

        const std::uint32_t upper = holds_first ? 1 : 0;
        const std::uint32_t lower = upper + 1;
        const rm64_papa_input holds[]{{RM64_PAPA_DOWN, upper, 353, 260}, {RM64_PAPA_DOWN, lower, 610, 454}};
        if (holds_first) {
            // The native View's current GUI pointer changed before button_up.
            const rm64_papa_input batch[]{holds[0], holds[1], button_up};
            CHECK(step(16, batch, 3).gameplay_updated && snap.stage_clock_ms == 4765);
        } else {
            std::uint32_t ignored;
            CHECK(rm64_papa_dispatch_inputs(session, &button_up, 1, &ignored) == RM64_PAPA_OK && !ignored);
            CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE) == RM64_PAPA_OK);
            CHECK(!step(16, holds, 2).gameplay_updated && snap.stage_clock_ms == 4749 && snap.score == 0);
            rm64_papa_contact_state contacts[2]{};
            std::uint32_t count;
            CHECK(rm64_papa_read_contacts(session, 0, contacts, 2, &count) == RM64_PAPA_OK && count == 2);
            for (const auto& contact : contacts) {
                CHECK(!contact.has_matched_note && contact.down_clock_ms == 4749);
            }
            if (release_pending_upper) {
                const rm64_papa_input early_up{RM64_PAPA_UP, upper, 353, 260};
                CHECK(!step(16, &early_up, 1).gameplay_updated && snap.score == 0 && snap.miss == 0);
            }
            CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
            for (int picture : {2, 1, 0}) {
                const auto frame = step(1000);
                CHECK(!frame.gameplay_updated && frame.countdown_picture == picture);
                CHECK(snap.stage_clock_ms == 4749 && snap.score == 0);
            }
            CHECK(!step(16).gameplay_updated && snap.stage_clock_ms == 4749);
            CHECK(step(16).gameplay_updated && snap.stage_clock_ms == 4765);
        }

        const std::uint32_t head_count = release_pending_upper ? 1 : 2;
        CHECK(snap.amazing == head_count && snap.miss == 0 && snap.score == static_cast<int>(12 * head_count));
        rm64_papa_contact_state contacts[2]{};
        std::uint32_t count;
        CHECK(rm64_papa_read_contacts(session, 0, contacts, 2, &count) == RM64_PAPA_OK && count == head_count);
        for (std::uint32_t i = 0; i < count; ++i) {
            CHECK(contacts[i].has_matched_note && contacts[i].last_match_clock_ms == 4749);
            CHECK(contacts[i].matched_note_id == (contacts[i].id == upper ? 0 : 1));
        }
        if (release_pending_upper) {
            CHECK(step(185).gameplay_updated && snap.stage_clock_ms == 4950 && snap.miss == 0);
            const auto before = snap.latest_event_sequence;
            CHECK(step(1).gameplay_updated && snap.miss == 1);
            rm64_papa_event events[8]{};
            CHECK(rm64_papa_read_events(session, before, events, 8, &count) == RM64_PAPA_OK);
            const auto event = std::find_if(events, events + count, [](const auto& item) {
                return item.type == RM64_PAPA_EVENT_JUDGEMENT && item.value.judgement.note_id == 0;
            });
            CHECK(event != events + count && event->value.judgement.kind == RM64_PAPA_NOTE_TIMEOUT);
            CHECK(event->value.judgement.stage_clock_ms == 4950 && !event->value.judgement.has_contact);
        }
        std::printf("PASS_PAPA_184_PAUSE_HEAD case=%u head_count=%u miss=%u score=%d clock=%d\n",
                    scenario, head_count, snap.miss, snap.score, snap.stage_clock_ms);
        rm64_papa_destroy(session);
    }
}

void session_abi_view_cancel_pair(const std::string& bytes) {
    for (const auto first : {0u, 1u}) {
        const std::array<std::uint32_t, 2> order{first, 1u - first};
        auto setup = device_replay_setup();
        setup.role.miss_protection_8 = 0;
        rm64_papa_session* session = nullptr;
        CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
        CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
        rm64_papa_snapshot_data snap{};
        const auto step = [&](int delta, const rm64_papa_input* edges = nullptr, std::uint32_t count = 0) {
            const rm64_papa_frame_input frame{delta, 0, 836.26355, 645.6537, 298.7};
            rm64_papa_frame_output output{};
            CHECK(rm64_papa_step(session, &frame, edges, count, &output) == RM64_PAPA_OK && !output.ignored_inputs);
            CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK);
            return output;
        };
        rm64_papa_touch_slots mapper{};
        CHECK(rm64_papa_touch_slots_init(&mapper) == RM64_PAPA_OK);
        constexpr rm64_papa_view_pointer pointers[]{{17, 1020, 520}, {7, 1762, 908}};
        std::uint32_t count;
        for (int i = 0; i < 4; ++i) CHECK(!step(0).gameplay_updated);
        CHECK(step(3685).gameplay_updated && snap.stage_clock_ms == 3805);
        CHECK(step(944).gameplay_updated && snap.stage_clock_ms == 4749);
        rm64_papa_input down[2];
        CHECK(rm64_papa_touch_slots_route_motion_event(&mapper, 0, pointers, 1, 2772, 1280,
                                                      &down[0], 1, &count) == RM64_PAPA_OK && count == 1);
        CHECK(rm64_papa_touch_slots_route_motion_event(&mapper, 5 | (1 << 8), pointers, 2, 2772, 1280,
                                                      &down[1], 1, &count) == RM64_PAPA_OK && count == 1);
        CHECK(step(1, down, 2).gameplay_updated);
        while (snap.stage_clock_ms < 5274) CHECK(step(std::min(16, 5274 - snap.stage_clock_ms)).gameplay_updated);
        CHECK(snap.score == 192 && snap.life == 10000);
        CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE_FORCED) == RM64_PAPA_OK);
        CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK);
        const auto before = snap.latest_event_sequence;
        const rm64_papa_view_pointer cancelled[] = {pointers[order[0]], pointers[order[1]]};
        rm64_papa_input cancel[2];
        CHECK(rm64_papa_touch_slots_route_motion_event(&mapper, 3, cancelled, 2, 2772, 1280,
                                                      cancel, 2, &count) == RM64_PAPA_OK && count == 2);
        CHECK(!step(40, cancel, count).gameplay_updated && snap.stage_clock_ms == 5274);
        CHECK(snap.score == 192 && snap.miss == 2 && snap.life == 8100);
        std::array<rm64_papa_event, 8> events{};
        CHECK(rm64_papa_read_events(session, before, events.data(), events.size(), &count) == RM64_PAPA_OK);
        CHECK(count == snap.latest_event_sequence - before);
        std::size_t judged = 0;
        for (std::size_t i = 0; i < count; ++i) {
            const auto& event = events[i];
            if (event.type != RM64_PAPA_EVENT_JUDGEMENT) continue;
            CHECK(judged < order.size());
            const auto& j = event.value.judgement;
            CHECK(j.stage_clock_ms == 5274 && j.kind == RM64_PAPA_NOTE_EARLY_UP && j.segment == 7);
            CHECK(j.has_contact && j.contact_id == order[judged] && j.note_id == static_cast<int>(order[judged]));
            CHECK(j.raw_grade == 3 && j.candidate_grade == 3 && j.adjusted_grade == 3);
            std::printf("cancel\t%u\t%d\t%d\t%u\t%d\t%d\t%d\n",
                        first, j.stage_clock_ms, j.note_id, j.contact_id, j.segment, j.raw_grade, j.candidate_grade);
            ++judged;
        }
        CHECK(judged == order.size());
        rm64_papa_contact_state touch{};
        CHECK(rm64_papa_read_contacts(session, 0, &touch, 1, &count) == RM64_PAPA_OK && count == 0);
        rm64_papa_feedback_batch feedback{};
        CHECK(rm64_papa_feedback_get(session, &feedback) == RM64_PAPA_OK && feedback.count == 0);
        CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
        for (int i = 0; i < 4; ++i) CHECK(!step(1000).gameplay_updated && snap.stage_clock_ms == 5274);
        CHECK(step(8).gameplay_updated);
        CHECK(rm64_papa_feedback_get(session, &feedback) == RM64_PAPA_OK && feedback.count == order.size());
        for (std::size_t i = 0; i < order.size(); ++i) {
            CHECK(feedback.rows[i].note_id == static_cast<int>(order[i]) && feedback.rows[i].adjusted_grade == 3);
        }
        CHECK(snap.miss == 2 && snap.score == 192);
        rm64_papa_destroy(session);
    }
    std::puts("PASS_PAPA_184_VIEW_CANCEL_PAIR");
}

void session_abi_hud_trace(const std::string& bytes) {
    std::uint32_t mode;
    std::int32_t clock;
    while (std::scanf("%u %d", &mode, &clock) == 2) {
        rm64_papa_setup setup{64, mode, 117, clock - 120, {}, {10000, 38, 950, 0, 0}};
        rm64_papa_session* session = nullptr;
        CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
        CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
        rm64_papa_hud hud{};
        rm64_papa_frame_output update{};
        constexpr rm64_papa_frame_input frame{1, 0, 1920, 1280, 320};
        for (int i = 0; i < 4; ++i) {
            CHECK(rm64_papa_step(session, &frame, nullptr, 0, &update) == RM64_PAPA_OK);
            CHECK(!update.gameplay_updated);
        }
        CHECK(rm64_papa_hud_get(session, &hud) == RM64_PAPA_OK && hud.initialized && !hud.has_progress);
        CHECK(rm64_papa_step(session, &frame, nullptr, 0, &update) == RM64_PAPA_OK);
        CHECK(update.gameplay_updated && rm64_papa_hud_get(session, &hud) == RM64_PAPA_OK);
        CHECK(hud.has_progress && hud.stage_clock_ms == clock);
        std::printf("%u\t%d\t%d\t%d\t%u\t%08x\n", mode, clock, hud.score, hud.life, hud.stars, float_word(hud.progress));
        rm64_papa_destroy(session);
    }
}

void trace_replay_event(const rm64_papa_event& event, std::int32_t stage_ms, bool role_notices = false,
                        bool items = false) {
    switch (event.type) {
        case RM64_PAPA_EVENT_RESULT_SUMMARY:
            std::printf("P\t");
            for (auto byte : event.value.result_summary) std::printf("%02x", static_cast<unsigned>(byte));
            std::putchar('\n');
            break;
        case RM64_PAPA_EVENT_RESULT_STAGE:
            std::printf("R\t%u\n", event.value.result_stage);
            break;
        case RM64_PAPA_EVENT_NOTE_SOUND: {
            const auto& sound = event.value.note_sound;
            std::printf("S\t%d\t%d\t%u\t%u\n", sound.stage_clock_ms, sound.note_id, sound.action, sound.sound_id);
            break;
        }
        case RM64_PAPA_EVENT_ROLE_NOTICE: {
            const auto& notice = event.value.role_notice;
            if (role_notices) {
                std::printf("Q\t%d\t%d\t%d\t%u\n", notice.stage_clock_ms, notice.note_id, notice.segment, notice.code);
            }
            break;
        }
        case RM64_PAPA_EVENT_JUDGEMENT_ITEM:
            if (items) {
                const auto& item = event.value.judgement_item;
                std::printf("O\t%d\t%d\t%d\t%u\t%d\n", item.stage_clock_ms, item.note_id,
                            item.segment, item.effect_id, item.remaining);
            }
            break;
        case RM64_PAPA_EVENT_RUNTIME_MISS_IMMUNITY:
            if (items) {
                const auto& item = event.value.runtime_miss_immunity;
                std::printf("U\t%d\t%d\t%d\n", item.stage_clock_ms, item.note_id, item.segment);
            }
            break;
        case RM64_PAPA_EVENT_NO_MISS_NOTICE:
            std::printf("N\t%d\t%u\n", stage_ms, event.value.no_miss_notice);
            break;
        case RM64_PAPA_EVENT_MUSIC:
            if (event.value.music == RM64_PAPA_MUSIC_STOP || event.value.music == RM64_PAPA_MUSIC_PLAY_ALL_COMBO) {
                std::printf("M\t%u\n", event.value.music);
            }
            break;
        case RM64_PAPA_EVENT_JUDGEMENT: {
            const auto& note = event.value.judgement;
            std::printf("J\t%d\t%d\t%u\t%u\t%d\t%u\t%d\t%d\t%d\t%d\t%d\n", note.stage_clock_ms,
                        note.note_id, note.has_contact, note.contact_id, note.segment, note.kind,
                        note.raw_grade, note.candidate_grade, note.adjusted_grade, note.score, note.life);
            break;
        }
    }
}

void trace_replay_terminal(const rm64_papa_result& completed, const rm64_papa_session* details) {
    if (details) {
        const auto& terminal = completed.terminal;
        rm64_papa_timing_stats timing{};
        CHECK(rm64_papa_timing_stats_get(details, &timing) == RM64_PAPA_OK);
        std::printf("X\t%d\t%u\t%u\t%u\t%u\t%08x\t%08x\t%u\t%u", terminal.life, terminal.combo,
                    terminal.stars, terminal.perfect, terminal.great, float_word(completed.chart_hit_ratio),
                    float_word(completed.combo_ratio), completed.all_amazing_or_perfect,
                    completed.has_natural_summary);
        for (const auto count : timing.absolute_offset_hits) std::printf("\t%u", static_cast<unsigned>(count));
        std::putchar('\n');
    }
    std::printf("T\t%d\t%u\t%d\t%d\t%d\t%u\t%u\t%u\n", completed.terminal.stage_clock_ms,
                completed.outcome, completed.terminal.score, completed.finalized_score, completed.record_score,
                completed.terminal.max_combo, completed.terminal.amazing, completed.terminal.miss);
}

void trace_replay_feedback(const rm64_papa_session* session) {
    rm64_papa_feedback_batch batch{};
    CHECK(rm64_papa_feedback_get(session, &batch) == RM64_PAPA_OK);
    for (std::uint32_t i = 0; i < batch.count; ++i) {
        const auto& row = batch.rows[i];
        std::printf("B\t%u\t%d\t%d\t%d\t%d\t%d\t%u\t%u\t%u\t%u\n", i, row.note_id,
                    row.x, row.y, row.raw_grade, row.adjusted_grade,
                    row.has_contact, row.contact_id, row.combo_before, row.has_hit_actor);
    }
}

enum class CommandTrace { Ordinary, Feedback, RoleNoticesAndCharges, RoleCharges, Swipes, Items, ViewFeedback, ViewChart,
                          FilteredViewChart, FilteredViewChartRoleNotices, SplitInputFeedback, TimedRole, CapturedFrames };

void session_abi_replay_commands(const std::string& bytes, const rm64_papa_setup& setup,
                                 CommandTrace trace = CommandTrace::Ordinary,
                                 const rm64_papa_star_setup& stars = normal_184_stars,
                                 bool terminal_details = false) {
    const bool view_role_notices = trace == CommandTrace::FilteredViewChartRoleNotices;
    const bool filter_view = trace == CommandTrace::FilteredViewChart || view_role_notices;
    const bool chart_camera = filter_view || trace == CommandTrace::ViewChart;
    const bool view = chart_camera || trace == CommandTrace::ViewFeedback;
    const bool items = trace == CommandTrace::Items;
    const bool split_inputs = trace == CommandTrace::SplitInputFeedback;
    const bool timed_role = trace == CommandTrace::TimedRole;
    const bool captured = trace == CommandTrace::CapturedFrames;
    const bool feedback = (view && !view_role_notices) || items || trace == CommandTrace::Feedback ||
                          trace == CommandTrace::Swipes || split_inputs || timed_role || captured;
    const bool role_notices = trace == CommandTrace::RoleNoticesAndCharges || view_role_notices;
    const bool role_charges = role_notices || trace == CommandTrace::RoleCharges;
    rm64_papa_session* session = nullptr;
    CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
    struct TimingSamples {
        int active_reads = 0;
        unsigned reads = 0;
    } timing;
    if (timed_role) {
        const auto sample = [](void* context) -> std::uint32_t {
            auto& timings = *static_cast<TimingSamples*>(context);
            ++timings.reads;
            return timings.active_reads-- > 0 ? 1009u : 1010u;
        };
        CHECK(rm64_papa_configure_role_timing_lifetime(session, 1000, 10, sample, &timing) == RM64_PAPA_OK);
    }
    CHECK(rm64_papa_configure_stars(session, &stars) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    if (items) {
        std::uint16_t effects[RM64_PAPA_ITEM_EFFECTS_MAX];
        std::uint32_t count;
        CHECK(std::scanf("%u", &count) == 1 && count <= RM64_PAPA_ITEM_EFFECTS_MAX);
        for (std::uint32_t i = 0; i < count; ++i) CHECK(std::scanf("%hu", &effects[i]) == 1);
        CHECK(rm64_papa_apply_item_effects(session, effects, count) == RM64_PAPA_OK);
        rm64_papa_item_state item_state{};
        CHECK(rm64_papa_item_state_get(session, &item_state) == RM64_PAPA_OK);
        std::printf("V\t%d\t%d\t%u\t%08x\n", item_state.judgement_items.miss_to_great,
                    item_state.judgement_items.great_to_perfect, item_state.miss_immunity,
                    float_word(item_state.star_gain_per_hit));
    }
    constexpr rm64_papa_frame_input setup_frame{0, 0, 0, 0, 320};
    rm64_papa_frame_output update{};
    if (!captured) {
        for (int i = 0; i < 4; ++i) CHECK(rm64_papa_step(session, &setup_frame, nullptr, 0, &update) == RM64_PAPA_OK);
    }
    rm64_papa_snapshot_data snap{};
    CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK);
    auto sequence = snap.latest_event_sequence;
    std::uint32_t capture_frame = 0;
    const auto drain = [&](std::int32_t stage_ms) {
        for (;;) {
            rm64_papa_event event{};
            std::uint32_t written;
            CHECK(rm64_papa_read_events(session, sequence, &event, 1, &written) == RM64_PAPA_OK);
            if (written == 0) break;
            CHECK(event.sequence == ++sequence);
            if (captured && event.type == RM64_PAPA_EVENT_MUSIC && event.value.music == RM64_PAPA_MUSIC_RESUME) {
                std::printf("A\t%u\t%d\t%u\n", capture_frame, stage_ms, event.value.music);
            }
            trace_replay_event(event, stage_ms, role_notices, items);
        }
    };
    std::vector<rm64_papa_input> inputs;
    rm64_papa_frame_input frame{};
    std::int32_t now, width = 0, height = 0;
    std::uint32_t size;
    rm64_papa_touch_slots mapper{};
    rm64_papa_touch_dispatch dispatch{};
    if (view) {
        CHECK(std::scanf("%d %d", &width, &height) == 2 && width > 0 && height > 0);
        CHECK(rm64_papa_touch_slots_init(&mapper) == RM64_PAPA_OK);
    }
    std::optional<std::uint32_t> previous_capture_frame;
    for (;;) {
        std::int32_t expected_after{};
        std::uint32_t expected_update{}, expected_ignored{};
        if (captured) {
            const int fields = std::scanf("%u %d %d %u %d %u %u", &capture_frame, &now, &frame.delta_ms, &frame.gates,
                                          &expected_after, &expected_update, &expected_ignored);
            if (fields == EOF) break;
            CHECK(fields == 7 && (!previous_capture_frame || capture_frame == *previous_capture_frame + 1));
            previous_capture_frame = capture_frame;
        } else if (std::scanf("%d", &now) != 1) {
            break;
        }
        if (view) {
            std::uint32_t previous_ms, current_ms;
            CHECK(std::scanf("%u %u %u", &previous_ms, &current_ms, &frame.gates) == 3);
            frame.delta_ms = rm64_papa_android_frame_delta(previous_ms, current_ms);
        } else if (!captured) {
            CHECK(std::scanf("%d", &frame.delta_ms) == 1);
        }
        if (chart_camera) {
            CHECK(std::scanf("%u", &size) == 1);
            rm64_papa_timeline timeline{};
            CHECK(rm64_papa_timeline_get(session, &timeline) == RM64_PAPA_OK);
            frame.camera_x = timeline.camera.x;
            frame.camera_y = timeline.camera.y;
            frame.camera_size = timeline.camera.size;
        } else {
            CHECK(std::scanf("%lf %lf %lf %u", &frame.camera_x, &frame.camera_y, &frame.camera_size, &size) == 4);
        }
        CHECK(now == snap.stage_clock_ms);
        if (timed_role) CHECK(std::scanf("%d", &timing.active_reads) == 1);
        inputs.clear();
        std::printf("F\t%d\t%d\t%.17g\t%.17g\t%.17g\n", now, frame.delta_ms, frame.camera_x,
                    frame.camera_y, frame.camera_size);
        for (std::uint32_t i = 0; i < size; ++i) {
            rm64_papa_input input{};
            if (view) {
                std::uint32_t action, emitted;
                std::int32_t pointer, x, y;
                CHECK(std::scanf("%u %d %d %d", &action, &pointer, &x, &y) == 4);
                CHECK(rm64_papa_touch_slots_route_view(&mapper, action, pointer, x, y, width, height,
                                                     &input, &emitted) == RM64_PAPA_OK);
                if (!emitted) continue;
                if (filter_view) {
                    CHECK(rm64_papa_touch_dispatch_filter(&dispatch, &input, &emitted) == RM64_PAPA_OK);
                    if (!emitted) continue;
                }
            } else {
                CHECK(std::scanf("%u %u %hd %hd", &input.action, &input.id, &input.x, &input.y) == 4);
            }
            inputs.push_back(input);
            std::printf("I\t%u\t%u\t%d\t%d\n", input.action, input.id, input.x, input.y);
        }
        if (split_inputs && !inputs.empty()) {
            std::uint32_t ignored;
            CHECK(rm64_papa_dispatch_inputs(session, inputs.data(), static_cast<std::uint32_t>(inputs.size()),
                                           &ignored) == RM64_PAPA_OK && ignored == 0);
            drain(now);
            inputs.clear();
        }
        const auto count = static_cast<std::uint32_t>(inputs.size());
        const auto status = chart_camera
            ? rm64_papa_step_chart(session, frame.delta_ms, frame.gates, inputs.data(), count, &update)
            : rm64_papa_step(session, &frame, inputs.data(), count, &update);
        CHECK(status == RM64_PAPA_OK);
        CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK);
        if (captured) {
            CHECK(snap.stage_clock_ms == expected_after && update.gameplay_updated == expected_update &&
                  update.ignored_inputs == expected_ignored);
            std::printf("G\t%u\t%d\t%d\t%u\t%u\t%u\n", capture_frame, now, snap.stage_clock_ms,
                        frame.gates, update.gameplay_updated, update.ignored_inputs);
        } else {
            CHECK(!update.ignored_inputs);
        }
        drain(snap.stage_clock_ms);
        CHECK(sequence == snap.latest_event_sequence);
        if (feedback) trace_replay_feedback(session);
        if (timed_role) {
            std::printf("W\t%u\t%d\t%u\t%u\t%u\n", timing.reads, snap.score, snap.combo, snap.max_combo, snap.miss);
        }
        if (role_charges) {
            rm64_papa_role_charges charges{};
            CHECK(rm64_papa_role_charges_get(session, &charges) == RM64_PAPA_OK);
            std::printf("C\t%d\t%d\t%d\t%d\t%d\n", charges.property_8, charges.property_13,
                        charges.property_17, charges.property_9, charges.property_10);
        }
        rm64_papa_result result{};
        if (rm64_papa_result_get(session, &result) == RM64_PAPA_OK) {
            if (result.outcome == RM64_PAPA_FAILED) {
                CHECK(rm64_papa_step_chart(session, 16, 0, nullptr, 0, &update) == RM64_PAPA_BAD_STATE);
                CHECK(rm64_papa_control(session, RM64_PAPA_QUIT) == RM64_PAPA_BAD_STATE);
                rm64_papa_result frozen{};
                CHECK(rm64_papa_result_get(session, &frozen) == RM64_PAPA_OK);
                CHECK(frozen.outcome == result.outcome && frozen.record_score == result.record_score &&
                      frozen.finalized_score == result.finalized_score &&
                      frozen.terminal.stage_clock_ms == result.terminal.stage_clock_ms &&
                      frozen.terminal.latest_event_sequence == sequence);
            }
            rm64_papa_chart_info chart{};
            CHECK(rm64_papa_chart_info_get(session, &chart) == RM64_PAPA_OK);
            if (chart.note_count == 0) CHECK(float_word(result.chart_hit_ratio) == 0x7fc00000);
            if (trace == CommandTrace::Swipes) {
                rm64_papa_timing_stats timing{};
                CHECK(rm64_papa_timing_stats_get(session, &timing) == RM64_PAPA_OK);
                std::printf("H");
                for (const auto count : timing.absolute_offset_hits) {
                    std::printf("\t%u", static_cast<unsigned>(count));
                }
                std::putchar('\n');
            }
            trace_replay_terminal(result, terminal_details ? session : nullptr);
            if (timed_role) {
                std::printf("X\t%u\t%u\t%u\t%08x\t%08x\t%u\n",
                            result.terminal.perfect, result.terminal.great, result.terminal.stars,
                            float_word(result.chart_hit_ratio), float_word(result.combo_ratio),
                            result.all_amazing_or_perfect);
            }
            if (captured) CHECK(std::scanf("%d", &now) == EOF);
            rm64_papa_destroy(session);
            return;
        }
    }
    CHECK(!(timed_role || captured) || std::feof(stdin));
    rm64_papa_destroy(session);
    if (captured && previous_capture_frame) return;
    CHECK(timed_role && "replay inputs ran out before terminal stage");
}

enum class AutoReplayChart { Normal, Easy, Hard, HardProjected };

void catalog_duration_trace(const std::string& bytes) {
    // Actual Note catalogue and the two tables bundled in 1.8.4-personal.
    using Judgement = std::array<std::int64_t, 11>;
    std::vector<Judgement> reference;
    for (const auto seconds : {117, 120}) {
        auto setup = ordinary_replay_setup;
        setup.mode = RM64_PAPA_AUTO_REPLAY;
        setup.selected_song_seconds = seconds;
        rm64_papa_session* session = nullptr;
        CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
        CHECK(rm64_papa_configure_stars(session, &normal_184_stars) == RM64_PAPA_OK);
        CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);

        rm64_papa_snapshot_data view{};
        rm64_papa_frame_output frame{};
        CHECK(rm64_papa_snapshot(session, &view) == RM64_PAPA_OK);
        auto sequence = view.latest_event_sequence;
        std::vector<Judgement> judgements;
        const auto read_frame = [&](int delta) {
            CHECK(rm64_papa_step_chart(session, delta, 0, nullptr, 0, &frame) == RM64_PAPA_OK);
            CHECK(rm64_papa_snapshot(session, &view) == RM64_PAPA_OK);
            while (sequence < view.latest_event_sequence) {
                rm64_papa_event events[16]{};
                std::uint32_t written = 0;
                CHECK(rm64_papa_read_events(session, sequence, events, std::size(events), &written) == RM64_PAPA_OK);
                CHECK(written != 0);
                for (std::uint32_t i = 0; i < written; ++i) {
                    CHECK(events[i].sequence == ++sequence);
                    if (events[i].type != RM64_PAPA_EVENT_JUDGEMENT) continue;
                    const auto& j = events[i].value.judgement;
                    judgements.push_back({j.stage_clock_ms, j.note_id, j.segment, j.kind, j.has_contact,
                        j.contact_id, j.raw_grade, j.candidate_grade, j.adjusted_grade, j.score, j.life});
                }
            }
        };
        constexpr int chart_end_ms = 116976;
        // Keep the input generator within its original head timing window.
        for (int index = 0; view.stage_clock_ms < chart_end_ms && index < 7200; ++index) {
            const int delta = std::min(index % 3 == 0 ? 16 : 17, chart_end_ms - view.stage_clock_ms);
            read_frame(delta);
        }
        CHECK(view.stage_clock_ms == chart_end_ms);
        read_frame(0);
        rm64_papa_hud hud{};
        CHECK(rm64_papa_hud_get(session, &hud) == RM64_PAPA_OK && hud.has_progress);
        const unsigned progress = float_word(hud.progress);
        CHECK(progress == (seconds == 117 ? 0x3f7ff28fu : 0x3f798c7eu));

        // The notice is already shown. Supply the completed animation state (gate clear).
        const int last_live_ms = seconds * 1000 + 999;
        read_frame(last_live_ms - chart_end_ms);
        rm64_papa_result result{};
        CHECK(view.stage_clock_ms == last_live_ms);
        CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_NO_RESULT);
        read_frame(1);
        CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_OK);
        CHECK(result.terminal.stage_clock_ms == last_live_ms + 1 && result.outcome == RM64_PAPA_COMPLETED);
        CHECK(result.terminal.amazing == 375 && result.terminal.miss == 0 && result.record_score == 4810);
        CHECK(judgements.size() == 375);
        if (seconds == 117) reference = std::move(judgements);
        else CHECK(judgements == reference);
        std::printf("%d\t%08x\t%d\t%d\t%d\t%zu\n", seconds, progress, last_live_ms,
                    result.terminal.stage_clock_ms, result.record_score, reference.size());
        rm64_papa_destroy(session);
    }
}

struct AutoReplayFixture {
    std::uint32_t notes, judgements, cameras;
    std::int32_t directory_seconds, rating, score, notice_threshold;
    bool demonstration_finishes_first;
};

constexpr AutoReplayFixture auto_replay_fixtures[] = {
    {195, 375, 202, 117, 1, 4810, 116063, true},
    {103, 178, 136, 117, 1, 2446, 115827, true},
    {326, 754, 334, 133, 7, 9358, 132753, false},
    {326, 754, 334, 148, 7, 9358, 132753, true},
};

void session_abi_automatic_replay(const std::string& bytes, bool trace = false, bool feedback = false,
                                  bool trace_opening = false, AutoReplayChart sample = AutoReplayChart::Normal,
                                  bool stock_notice = false, std::uint64_t round_id = 60,
                                  bool single_session = false) {
    const auto& fixture = auto_replay_fixtures[static_cast<std::size_t>(sample)];
    constexpr rm64_papa_setup demo_setup{61, RM64_PAPA_DEMONSTRATION, 0, 0,
        {}, {10000, 38, 950, 0, 0}};
    rm64_papa_session* ordinary = nullptr;
    rm64_papa_session* demo = nullptr;
    auto setup = ordinary_replay_setup;
    setup.round_id = round_id;
    setup.selected_song_seconds = fixture.directory_seconds;
    if (single_session) setup.mode = RM64_PAPA_AUTO_REPLAY;
    auto stars = normal_184_stars;
    stars.selected_chart_level = fixture.rating;
    CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &ordinary) == RM64_PAPA_OK);
    CHECK(rm64_papa_configure_stars(ordinary, &stars) == RM64_PAPA_OK);
    if (!single_session) CHECK(rm64_papa_create(&demo_setup, bytes.data(), bytes.size(), &demo) == RM64_PAPA_OK);
    rm64_papa_snapshot_data new_round{};
    CHECK(rm64_papa_snapshot(ordinary, &new_round) == RM64_PAPA_OK);
    CHECK(new_round.round_id == round_id && new_round.stage_clock_ms == 120 &&
          new_round.latest_event_sequence == 0 && new_round.score == 0 && new_round.combo == 0);
    std::uint32_t initial_contacts = 0;
    rm64_papa_contact_state contact{};
    CHECK(rm64_papa_read_contacts(ordinary, 0, &contact, 1, &initial_contacts) == RM64_PAPA_OK &&
          initial_contacts == 0);
    CHECK(rm64_papa_control(ordinary, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    if (demo) CHECK(rm64_papa_control(demo, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    if (single_session) {
        const rm64_papa_input manual{RM64_PAPA_DOWN, 0, 480, 320};
        rm64_papa_frame_output update{};
        CHECK(rm64_papa_step_chart(ordinary, 1000, 0, &manual, 1, &update) == RM64_PAPA_BAD_STATE);
        CHECK(rm64_papa_snapshot(ordinary, &new_round) == RM64_PAPA_OK && new_round.stage_clock_ms == 120);
    }
    rm64_papa_chart_info info{};
    CHECK(rm64_papa_chart_info_get(ordinary, &info) == RM64_PAPA_OK);
    CHECK(info.note_count == fixture.notes);
    CHECK(info.judgement_count == fixture.judgements);
    CHECK(info.camera_key_count == fixture.cameras);
    std::vector<rm64_papa_input> touches;
    std::vector<std::int32_t> touch_origins;
    std::uint64_t ordinary_sequence = 0, demo_sequence = 0;
    std::uint32_t judgements = 0, downs = 0, ups = 0;
    std::array<std::uint32_t, 4> demo_guides{};
    bool demo_finished = false;
    std::vector<std::uint32_t> demonstration_exit_events;
    bool checked_pair = false;
    bool checked_auto_pause = false;
    int notice_shown_ms = 0;
    int notice_hidden_ms = 0;
    int notice_render_ms = 0;
    std::vector<std::uint32_t> cue_music;
    rm64_papa_result completed{};
    const auto drain = [](rm64_papa_session* session, std::uint64_t& sequence, const auto& consume) {
        std::array<rm64_papa_event, 8> events{};
        std::uint32_t count;
        do {
            CHECK(rm64_papa_read_events(session, sequence, events.data(), events.size(), &count) == RM64_PAPA_OK);
            for (std::uint32_t i = 0; i < count; ++i) {
                CHECK(events[i].sequence == ++sequence);
                consume(events[i]);
            }
        } while (count == events.size());
    };
    if (demo) drain(demo, demo_sequence, [](const rm64_papa_event&) {});
    drain(ordinary, ordinary_sequence, [&](const rm64_papa_event& event) {
        if (!trace_opening) return;
        if (event.type == RM64_PAPA_EVENT_MUSIC_VOLUME) {
            std::printf("A\tvolume\t%u\n", float_word(event.value.background_volume));
        } else {
            CHECK(event.type == RM64_PAPA_EVENT_MUSIC);
            std::printf("A\tmusic\t%u\n", event.value.music);
        }
    });
    if (trace_opening) {
        for (const auto& gate_frame : {rm64_papa_frame_input{3500, RM64_PAPA_GATE_ITEMS, 960, 640, 320},
                                       rm64_papa_frame_input{3000, RM64_PAPA_GATE_ROLE_MASK, 960, 640, 320}}) {
            for (auto* session : {ordinary, demo}) {
                if (!session) continue;
                rm64_papa_frame_output update{};
                CHECK(rm64_papa_step(session, &gate_frame, nullptr, 0, &update) == RM64_PAPA_OK);
                CHECK(!update.gameplay_updated && update.countdown_picture == -1);
            }
            rm64_papa_snapshot_data view{};
            CHECK(rm64_papa_snapshot(ordinary, &view) == RM64_PAPA_OK);
            CHECK(view.latest_event_sequence == ordinary_sequence);
            std::printf("G\t%d\t%u\t%d\t0\n", gate_frame.delta_ms, gate_frame.gates, view.stage_clock_ms);
        }
    }
    // The native demonstration only admits contacts within 9 ms of a head.
    // Sample the Hard replay at 120 Hz before forwarding its contacts to ordinary play.
    const bool high_refresh = sample == AutoReplayChart::Hard || sample == AutoReplayChart::HardProjected;
    const int frame_rate = high_refresh ? 120 : 60;
    const std::int32_t notice_poll_ms = high_refresh ? 9 : 17;
    for (int index = 0; index < (fixture.directory_seconds + 8) * frame_rate; ++index) {
        rm64_papa_timeline timeline{};
        CHECK(rm64_papa_timeline_get(ordinary, &timeline) == RM64_PAPA_OK);
        rm64_papa_snapshot_data before{};
        if (trace) CHECK(rm64_papa_snapshot(ordinary, &before) == RM64_PAPA_OK);
        const auto& camera = timeline.camera;
        const auto delta = high_refresh ? (index % 3 == 0 ? 9 : 8) : (index % 3 == 0 ? 16 : 17);
        // The stage polls the clips before this frame's scene update. The
        // scene begins advancing them in the same frame as NO_MISS_SHOW.
        const bool waiting_for_notice = stock_notice && notice_shown_ms != 0 &&
            notice_render_ms < 2730;
        const rm64_papa_frame_input frame{delta,
            waiting_for_notice ? static_cast<std::uint32_t>(RM64_PAPA_GATE_NO_MISS_NOTICE) : 0u,
            camera.x, camera.y, camera.size};
        touches.clear();
        touch_origins.clear();
        const auto observe_touch = [&](const rm64_papa_event& event) {
            const auto touch = event.value.demonstration.touch;
            if (touch.action == RM64_PAPA_DOWN) ++downs;
            if (touch.action == RM64_PAPA_UP) ++ups;
            touches.push_back(touch);
            if (trace) touch_origins.push_back(event.value.demonstration.origin_note_id);
        };
        if (demo && !demo_finished) {
            rm64_papa_frame_output update{};
            CHECK(rm64_papa_step_chart(demo, frame.delta_ms, frame.gates, nullptr, 0, &update) == RM64_PAPA_OK);
            drain(demo, demo_sequence, [&](const rm64_papa_event& event) {
                if (update.demonstration_exit_stage &&
                    (event.type == RM64_PAPA_EVENT_MUSIC || event.type == RM64_PAPA_EVENT_DEMO_EXIT)) {
                    demonstration_exit_events.push_back(event.type);
                }
                if (event.type == RM64_PAPA_EVENT_DEMO_EXIT) {
                    CHECK(event.value.demonstration_exit_stage == 0x26 &&
                          update.demonstration_exit_stage == event.value.demonstration_exit_stage);
                    demo_finished = true;
                }
                if (event.type == RM64_PAPA_EVENT_DEMO_GUIDE) {
                    const auto& guide = event.value.demonstration_guide;
                    CHECK(guide.kind >= RM64_PAPA_DEMO_BEFORE_TOUCH && guide.kind <= RM64_PAPA_DEMO_RELEASE);
                    CHECK(guide.stage_clock_ms == timeline.stage_clock_ms && guide.use_link_actor <= 1);
                    CHECK(guide.note_id >= 0 && static_cast<std::uint32_t>(guide.note_id) < info.note_count);
                    ++demo_guides[guide.kind - RM64_PAPA_DEMO_BEFORE_TOUCH];
                    if (guide.kind == RM64_PAPA_DEMO_FOLLOW) CHECK(!touches.empty() && touches.back().action == RM64_PAPA_MOVE);
                    if (guide.kind == RM64_PAPA_DEMO_RELEASE) {
                        CHECK(!touches.empty() && touches.back().action == RM64_PAPA_UP && guide.duration_ms == 200);
                    }
                }
                if (event.type != RM64_PAPA_EVENT_DEMO_TOUCH) return;
                observe_touch(event);
            });
        }
        rm64_papa_frame_output update{};
        CHECK(rm64_papa_step_chart(ordinary, frame.delta_ms, frame.gates, touches.data(),
                                   static_cast<std::uint32_t>(touches.size()), &update) == RM64_PAPA_OK);
        CHECK(update.ignored_inputs == 0);
        if (single_session) {
            auto probe_sequence = ordinary_sequence;
            drain(ordinary, probe_sequence, [&](const rm64_papa_event& event) {
                if (event.type == RM64_PAPA_EVENT_DEMO_TOUCH) observe_touch(event);
            });
            CHECK(update.demonstration_exit_stage == 0);
        }
        if (trace && update.gameplay_updated) {
            std::printf("F\t%d\t%d\t%.17g\t%.17g\t%.17g\n", before.stage_clock_ms, frame.delta_ms,
                        camera.x, camera.y, camera.size);
            for (std::size_t i = 0; i < touches.size(); ++i) {
                const auto& touch = touches[i];
                std::printf("I\t%u\t%u\t%d\t%d\t%d\n", touch.action, touch.id, touch.x, touch.y, touch_origins[i]);
            }
        }
        if (sample == AutoReplayChart::Normal && !checked_pair && downs == 2) {
            rm64_papa_snapshot_data view{};
            CHECK(rm64_papa_snapshot(ordinary, &view) == RM64_PAPA_OK);
            rm64_papa_pose_data pose_frame{};
            CHECK(rm64_papa_pose_snapshot(ordinary, &pose_frame) == RM64_PAPA_OK);
            CHECK(pose_frame.note_pose_clock_ms == view.stage_clock_ms + 50 && pose_frame.active_note_count == 2);
            std::array<rm64_papa_note_pose, 2> pair{};
            std::uint32_t count = 0;
            CHECK(rm64_papa_read_notes(ordinary, 0, pair.data(), pair.size(), &count) == RM64_PAPA_OK);
            CHECK(count == pair.size());
            std::array<rm64_papa_note_overlays, 2> overlays{};
            CHECK(rm64_papa_read_note_overlays(ordinary, 0, overlays.data(), overlays.size(), &count) == RM64_PAPA_OK);
            CHECK(count == pair.size());
            CHECK(overlays[0].id == pair[0].id && overlays[1].id == pair[1].id);
            CHECK(overlays[0].has_link && overlays[0].link_alpha == 255 && overlays[0].cue_factor == 1.0f);
            CHECK(overlays[0].link_offsets[2].x - overlays[0].link_offsets[0].x == 240.0);
            CHECK(overlays[0].link_offsets[2].y - overlays[0].link_offsets[0].y == 180.0);
            CHECK(!overlays[1].has_link && overlays[1].link_alpha == 0 && overlays[1].link_offsets[0].x == 0);
            rm64_papa_timeline current{};
            CHECK(rm64_papa_timeline_get(ordinary, &current) == RM64_PAPA_OK);
            const MdeCameraPose view_camera{{current.camera.x, current.camera.y}, current.camera.size};
            const auto anchor = project_note_for_touch({720, 700}, view_camera);
            CHECK(overlays[0].link_anchor_x == logical_pixel_coordinate(anchor.x));
            CHECK(overlays[0].link_anchor_y == logical_pixel_coordinate(anchor.y));
            CHECK(overlays[0].link_scale == 320.0f / static_cast<float>(current.camera.size));
            CHECK(rm64_papa_read_note_overlays(ordinary, 1, overlays.data(), 1, &count) == RM64_PAPA_OK && count == 1);
            CHECK(overlays[0].id == pair[1].id && !overlays[0].has_link);
            CHECK(rm64_papa_read_note_overlays(ordinary, 2, nullptr, 0, &count) == RM64_PAPA_OK && count == 0);
            for (std::uint32_t i = 0; i < pair.size(); ++i) {
                const auto& note = pair[i];
                CHECK(note.id == static_cast<int>(i) && note.kind == RM64_PAPA_POSE_HOLD);
                CHECK(note.state == RM64_PAPA_ACTOR_HELD && note.has_primary_contact && note.primary_contact == i);
                CHECK(note.path_sample_count == 54 && note.path_head.sample_index == 0);
                CHECK(note.path_outer.sample_index > 0 && note.path_outer.sample_index < note.path_sample_count);
                CHECK(note.center.x == note.path_head.position.x && note.center.y == note.path_head.position.y);
                rm64_papa_point first{}, last{};
                CHECK(rm64_papa_read_path(ordinary, note.id, 0, &first, 1, &count) == RM64_PAPA_OK && count == 1);
                CHECK(rm64_papa_read_path(ordinary, note.id, 53, &last, 1, &count) == RM64_PAPA_OK && count == 1);
                CHECK(first.x == note.center.x && first.y == note.center.y);
                CHECK(last.x == (i == 0 ? 1780 : -100) && last.y == first.y);
                CHECK(rm64_papa_read_path(ordinary, note.id, 54, &last, 1, &count) == RM64_PAPA_OK && count == 0);
                rm64_papa_ribbon_vertex vertex{};
                CHECK(rm64_papa_read_ribbon(ordinary, note.id, 2, &vertex, 1, &count) == RM64_PAPA_OK && count == 1);
                CHECK(vertex.x == (i == 0 ? 20.0f : -20.0f) && vertex.y == (i == 0 ? 10.0f : -10.0f));
                CHECK(vertex.u == 0.0f && vertex.v == 1.0f);
                const auto vertex_count = (note.path_sample_count - 1) * 6;
                CHECK(rm64_papa_read_ribbon(ordinary, note.id, vertex_count - 1, &vertex, 1, &count) ==
                      RM64_PAPA_OK && count == 1);
                CHECK(rm64_papa_read_ribbon(ordinary, note.id, vertex_count, &vertex, 1, &count) ==
                      RM64_PAPA_OK && count == 0);
                CHECK(rm64_papa_read_ribbon(ordinary, note.id, vertex_count + 1, &vertex, 1, &count) == RM64_PAPA_INVALID);
                constexpr std::uint32_t marker_vertices = 47 * 6; // 1.8.4 original first pair.
                rm64_papa_path_draw_ranges ranges{};
                CHECK(rm64_papa_path_draw_ranges_at(ordinary, i, &ranges) == RM64_PAPA_OK);
                CHECK(ranges.id == note.id && ranges.has_path == 1);
                CHECK(ranges.body.first == 0 && ranges.body.count == note.path_outer.sample_index * 6);
                CHECK(ranges.secondary.first == 0 && ranges.secondary_generated_vertices == marker_vertices);
                CHECK(rm64_papa_path_draw_ranges_at(ordinary, pose_frame.active_note_count, &ranges) == RM64_PAPA_INVALID);
                rm64_papa_point origin{};
                CHECK(rm64_papa_read_hold_markers(ordinary, note.id, 0, &vertex, 1, &count, &origin) ==
                      RM64_PAPA_OK && count == 1);
                CHECK(origin.x == (i == 0 ? 720 : 960) && origin.y == (i == 0 ? 700 : 520));
                CHECK(float_word(vertex.x) == (i == 0 ? 0x41015540u : 0xc1015540u));
                CHECK(vertex.y == (i == 0 ? -14.0f : 14.0f) && vertex.u == 0.0f && vertex.v == 0.0f);
                CHECK(rm64_papa_read_hold_markers(ordinary, note.id, marker_vertices - 1, &vertex, 1, &count, nullptr) ==
                      RM64_PAPA_OK && count == 1);
                CHECK(rm64_papa_read_hold_markers(ordinary, note.id, marker_vertices, &vertex, 1, &count, nullptr) ==
                      RM64_PAPA_OK && count == 0);
                CHECK(rm64_papa_read_hold_markers(ordinary, note.id, marker_vertices + 1, &vertex, 1, &count, nullptr) ==
                      RM64_PAPA_INVALID);
            }
            checked_pair = true;
        }
        std::uint32_t held_audio = 0;
        const bool held_opening = trace_opening && !update.gameplay_updated;
        drain(ordinary, ordinary_sequence, [&](const rm64_papa_event& event) {
            if (held_opening) {
                CHECK(event.type == RM64_PAPA_EVENT_MUSIC && held_audio == 0);
                held_audio = event.value.music;
            }
            CHECK(event.type != RM64_PAPA_EVENT_DEMO_GUIDE);
            if (trace) trace_replay_event(event, before.stage_clock_ms + frame.delta_ms);
            if (event.type == RM64_PAPA_EVENT_NO_MISS_NOTICE) {
                rm64_papa_snapshot_data view{};
                CHECK(rm64_papa_snapshot(ordinary, &view) == RM64_PAPA_OK);
                if (event.value.no_miss_notice == RM64_PAPA_NO_MISS_SHOW) {
                    CHECK(notice_shown_ms == 0);
                    notice_shown_ms = view.stage_clock_ms;
                } else {
                    CHECK(event.value.no_miss_notice == RM64_PAPA_NO_MISS_HIDE && notice_hidden_ms == 0);
                    notice_hidden_ms = view.stage_clock_ms;
                }
            }
            if (event.type == RM64_PAPA_EVENT_MUSIC && notice_shown_ms > 0) {
                cue_music.push_back(event.value.music);
            }
            if (event.type != RM64_PAPA_EVENT_JUDGEMENT) return;
            const auto& note = event.value.judgement;
            CHECK(note.raw_grade == 0 && note.adjusted_grade == 0 && note.has_contact);
            ++judgements;
        });
        if (held_opening) {
            rm64_papa_snapshot_data view{};
            CHECK(rm64_papa_snapshot(ordinary, &view) == RM64_PAPA_OK);
            std::printf("G\t%d\t%u\t%d\t%u\n", frame.delta_ms, frame.gates, view.stage_clock_ms, held_audio);
        }
        if (feedback && update.gameplay_updated) trace_replay_feedback(ordinary);
        if (rm64_papa_result_get(ordinary, &completed) == RM64_PAPA_OK) break;
        if (stock_notice && notice_shown_ms != 0 && notice_render_ms < 2730) {
            const float seconds = static_cast<float>(delta) / 1000.0f;
            notice_render_ms += static_cast<int>(seconds * 1000.0f);
        }
        if (single_session && !trace && checked_pair && !checked_auto_pause) {
            rm64_papa_snapshot_data frozen{};
            CHECK(rm64_papa_snapshot(ordinary, &frozen) == RM64_PAPA_OK);
            const auto drain_music = [&](std::uint32_t expected) {
                std::uint32_t music = 0;
                drain(ordinary, ordinary_sequence, [&](const rm64_papa_event& event) {
                    CHECK(event.type == RM64_PAPA_EVENT_MUSIC && music == 0);
                    music = event.value.music;
                });
                CHECK(music == expected);
            };
            const auto held_step = [&](std::int32_t delta, std::uint32_t gates, std::uint32_t music = 0) {
                rm64_papa_frame_output held{};
                CHECK(rm64_papa_step_chart(ordinary, delta, gates, nullptr, 0, &held) == RM64_PAPA_OK);
                CHECK(!held.gameplay_updated && held.ignored_inputs == 0);
                drain_music(music);
                rm64_papa_snapshot_data current{};
                CHECK(rm64_papa_snapshot(ordinary, &current) == RM64_PAPA_OK &&
                      current.stage_clock_ms == frozen.stage_clock_ms && current.score == frozen.score);
                std::array<rm64_papa_contact_state, 2> held_contacts{};
                std::uint32_t count = 0;
                CHECK(rm64_papa_read_contacts(ordinary, 0, held_contacts.data(), held_contacts.size(), &count) ==
                      RM64_PAPA_OK && count == 2);
                CHECK(held_contacts[0].matched_note_id == 0 && held_contacts[1].matched_note_id == 1);
                return held;
            };
            CHECK(rm64_papa_control(ordinary, RM64_PAPA_PAUSE_FORCED) == RM64_PAPA_OK);
            drain_music(RM64_PAPA_MUSIC_PAUSE);
            held_step(1000, 0);
            CHECK(rm64_papa_control(ordinary, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
            unsigned continue_sounds = 0;
            drain(ordinary, ordinary_sequence, [&](const rm64_papa_event& event) {
                CHECK(event.type == RM64_PAPA_EVENT_STAGE_SOUND && event.value.stage_sound.sound_id == 12);
                ++continue_sounds;
            });
            CHECK(continue_sounds == 1);
            for (int picture : {2, 1, 0}) CHECK(held_step(1000, 0).countdown_picture == picture);
            CHECK(held_step(8, RM64_PAPA_GATE_COUNTDOWN).withdraw_countdown);
            held_step(8, 0, RM64_PAPA_MUSIC_RESUME);
            checked_auto_pause = true;
        }
    }
    CHECK((sample != AutoReplayChart::Normal || checked_pair) && downs == info.note_count && ups == info.note_count);
    if (demo) {
        CHECK(demo_finished == fixture.demonstration_finishes_first);
        CHECK(std::all_of(demo_guides.begin(), demo_guides.end(), [](auto count) { return count > 0; }));
        if (demo_finished) {
            CHECK((demonstration_exit_events == std::vector<std::uint32_t>{
                RM64_PAPA_EVENT_MUSIC, RM64_PAPA_EVENT_DEMO_EXIT, RM64_PAPA_EVENT_MUSIC}));
        } else {
            CHECK(demonstration_exit_events.empty());
        }
        CHECK(rm64_papa_result_get(demo, &completed) == RM64_PAPA_NO_RESULT);
    }
    CHECK(rm64_papa_result_get(ordinary, &completed) == RM64_PAPA_OK);
    CHECK(completed.outcome == RM64_PAPA_COMPLETED && completed.record_score == fixture.score);
    CHECK(completed.terminal.round_id == round_id);
    CHECK(completed.chart_hit_ratio == 1.0f);
    rm64_papa_timing_stats timings{};
    CHECK(rm64_papa_timing_stats_get(ordinary, &timings) == RM64_PAPA_OK);
    CHECK(timings.absolute_offset_hits[0] == info.judgement_count);
    for (std::size_t bin = 1; bin < RM64_PAPA_TIMING_BUCKET_COUNT; ++bin) CHECK(timings.absolute_offset_hits[bin] == 0);
    CHECK(judgements == info.judgement_count && completed.terminal.amazing == judgements && completed.terminal.miss == 0);
    CHECK(notice_shown_ms > fixture.notice_threshold && notice_shown_ms <= fixture.notice_threshold + notice_poll_ms);
    CHECK(notice_hidden_ms == completed.terminal.stage_clock_ms);
    if (stock_notice) {
        const auto finish_boundary = std::max(notice_shown_ms + 2730, fixture.directory_seconds * 1000 + 1000);
        CHECK(notice_hidden_ms >= finish_boundary && notice_hidden_ms < finish_boundary + notice_poll_ms);
    }
    CHECK((cue_music == std::vector<std::uint32_t>{RM64_PAPA_MUSIC_STOP, RM64_PAPA_MUSIC_PLAY_ALL_COMBO}));
    if (trace) {
        trace_replay_terminal(completed);
    } else {
        std::printf("%s down=%u up=%u judgements=%u score=%d stage_ms=%d round=%llu\n",
                single_session ? "PASS_PAPA_184_C_ABI_SINGLE_AUTO_REPLAY" : "PASS_PAPA_184_C_ABI_AUTO_REPLAY",
                downs, ups, judgements, completed.record_score, completed.terminal.stage_clock_ms,
                static_cast<unsigned long long>(round_id));
        if (demo) std::printf("PASS_PAPA_184_C_ABI_DEMO_GUIDES before=%u follow=%u slide=%u release=%u\n",
                              demo_guides[0], demo_guides[1], demo_guides[2], demo_guides[3]);
        std::printf("PASS_PAPA_184_C_ABI_NO_MISS show=%d hide=%d music=stop,allcombo\n",
                notice_shown_ms, notice_hidden_ms);
    }
    rm64_papa_destroy(demo);
    rm64_papa_destroy(ordinary);
}

enum class CatalogTrace { Default, RecordedCadence, PathRanges, PausedRewind, PausedTempoRewind };

void trace_active_path_ranges(const rm64_papa_session* session, std::int32_t stage_ms) {
    rm64_papa_pose_data frame{};
    CHECK(rm64_papa_pose_snapshot(session, &frame) == RM64_PAPA_OK);
    for (std::uint32_t i = 0; i < frame.active_note_count; ++i) {
        rm64_papa_path_draw_ranges ranges{};
        CHECK(rm64_papa_path_draw_ranges_at(session, i, &ranges) == RM64_PAPA_OK);
        if (!ranges.has_path) continue;
        rm64_papa_long_note_frames sprites{};
        CHECK(rm64_papa_long_note_frames_at(session, i, &sprites) == RM64_PAPA_OK && sprites.has_long_frames);
        const bool hold = sprites.secondary.mode == 66;
        if (hold && ranges.secondary.count > 0 &&
            ranges.secondary.first + ranges.secondary.count / 2 >
            static_cast<std::int64_t>(ranges.secondary_generated_vertices)) {
            rm64_papa_ribbon_vertex vertex{};
            std::uint32_t written = 1;
            const auto end = static_cast<std::uint32_t>(ranges.secondary_generated_vertices);
            CHECK(rm64_papa_read_hold_markers(session, ranges.id, end, &vertex, 1, &written, nullptr) ==
                  RM64_PAPA_OK && written == 0);
            CHECK(rm64_papa_read_hold_markers(session, ranges.id, end + 1, &vertex, 1, &written, nullptr) ==
                  RM64_PAPA_INVALID);
        }
        std::printf("D\t%d\t%lld\t%d\t%u\t%lld\t%lld\t%lld\t%lld\t%llu\n", ranges.id,
                    static_cast<long long>(frame.note_pose_clock_ms), stage_ms, sprites.secondary.mode,
                    static_cast<long long>(ranges.body.first), static_cast<long long>(ranges.body.count),
                    static_cast<long long>(ranges.secondary.first), static_cast<long long>(ranges.secondary.count),
                    static_cast<unsigned long long>(ranges.secondary_generated_vertices));
    }
}

void rewind_automatic_pair(rm64_papa_session* session, rm64_papa_snapshot_data& view, std::uint64_t& sequence) {
    CHECK(view.stage_clock_ms == 5000 && view.score == 120 && view.amazing == 10);
    const int score_before = view.score;
    rm64_papa_pose_data poses{};
    CHECK(rm64_papa_pose_snapshot(session, &poses) == RM64_PAPA_OK && poses.note_pose_clock_ms == 5050);
    const auto check_held_pair = [&] {
        std::array<rm64_papa_contact_state, 2> contacts{};
        std::uint32_t count = 0;
        CHECK(rm64_papa_read_contacts(session, 0, contacts.data(), contacts.size(), &count) == RM64_PAPA_OK &&
              count == contacts.size());
        for (std::uint32_t i = 0; i < count; ++i) {
            const auto& contact = contacts[i];
            CHECK(contact.id == i && contact.active && contact.has_matched_note && contact.matched_note_id == int(i));
            CHECK(contact.last_match_clock_ms >= 4740 && contact.last_match_clock_ms <= 4758);
        }
    };
    check_held_pair();

    const auto expect_event = [&](std::uint32_t type, std::uint32_t value) {
        rm64_papa_event event{};
        std::uint32_t count = 0;
        CHECK(rm64_papa_read_events(session, sequence, &event, 1, &count) == RM64_PAPA_OK && count == 1);
        CHECK(event.sequence == ++sequence && event.type == type);
        CHECK((type == RM64_PAPA_EVENT_MUSIC ? event.value.music : event.value.stage_sound.sound_id) == value);
        CHECK(rm64_papa_read_events(session, sequence, &event, 1, &count) == RM64_PAPA_OK && count == 0);
    };
    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE_FORCED) == RM64_PAPA_OK);
    expect_event(RM64_PAPA_EVENT_MUSIC, RM64_PAPA_MUSIC_PAUSE);
    const auto edit = [&](int delta, bool accept, int wanted_offset, int wanted_clock) {
        struct Save { bool accept; int calls = 0; int value = 0; } save{accept};
        const auto persist = [](void* context, std::int32_t value) -> std::int32_t {
            auto& save = *static_cast<Save*>(context);
            ++save.calls;
            save.value = value;
            return save.accept;
        };
        const auto status = rm64_papa_adjust_paused_offset(session, delta, persist, &save);
        CHECK(status == (accept ? RM64_PAPA_OK : RM64_PAPA_OFFSET_NOT_SAVED));
        CHECK(save.calls == 1 && save.value == (accept ? wanted_offset : -1000));
        std::int32_t offset = 0;
        CHECK(rm64_papa_saved_offset_get(session, &offset) == RM64_PAPA_OK && offset == wanted_offset);
        CHECK(rm64_papa_snapshot(session, &view) == RM64_PAPA_OK && view.stage_clock_ms == wanted_clock &&
              view.score == score_before && view.latest_event_sequence == sequence);
        CHECK(rm64_papa_pose_snapshot(session, &poses) == RM64_PAPA_OK && poses.note_pose_clock_ms == 5050);
        check_held_pair();
        std::printf("W\tedit\t%d\t%d\t%d\t%d\t%d\n", delta, accept, offset, view.stage_clock_ms, view.score);
    };
    edit(-1000, false, 0, 5000);
    edit(-1000, true, -1000, 4000);
    edit(-230, true, -1230, 3770);

    CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
    expect_event(RM64_PAPA_EVENT_STAGE_SOUND, RM64_PAPA_STAGE_SOUND_CONTINUE);
    const auto held = [&](int delta, std::uint32_t gates) {
        rm64_papa_frame_output frame{};
        CHECK(rm64_papa_step_chart(session, delta, gates, nullptr, 0, &frame) == RM64_PAPA_OK && !frame.gameplay_updated);
        CHECK(rm64_papa_snapshot(session, &view) == RM64_PAPA_OK && view.stage_clock_ms == 3770 && view.score == score_before);
        check_held_pair();
        return frame;
    };
    for (const int picture : {2, 1, 0}) CHECK(held(1000, 0).countdown_picture == picture);
    CHECK(held(8, RM64_PAPA_GATE_COUNTDOWN).withdraw_countdown);
    held(8, 0);
    expect_event(RM64_PAPA_EVENT_MUSIC, RM64_PAPA_MUSIC_RESUME);
    CHECK(rm64_papa_pose_snapshot(session, &poses) == RM64_PAPA_OK && poses.note_pose_clock_ms == 5050);
    std::printf("W\tresume\t%d\t%d\n", view.stage_clock_ms, view.score);
}

void catalog_auto_trace(const std::string& bytes, int seconds, int rating, CatalogTrace trace = CatalogTrace::Default,
                        bool terminal_details = false) {
    const bool read_cadence = trace == CatalogTrace::RecordedCadence;
    const bool record_tempo = trace == CatalogTrace::PausedTempoRewind;
    const bool pause_rewind = trace == CatalogTrace::PausedRewind || record_tempo;
    auto setup = read_cadence || pause_rewind ? device_replay_setup() : ordinary_replay_setup;
    setup.mode = RM64_PAPA_AUTO_REPLAY;
    setup.selected_song_seconds = seconds;
    auto stars = normal_184_stars;
    stars.selected_chart_level = rating;
    rm64_papa_session* session = nullptr;
    CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_configure_stars(session, &stars) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    rm64_papa_frame_output frame{};
    for (int i = 0; i < 4; ++i) {
        CHECK(rm64_papa_step_chart(session, 0, 0, nullptr, 0, &frame) == RM64_PAPA_OK && !frame.gameplay_updated);
    }
    rm64_papa_snapshot_data view{};
    CHECK(rm64_papa_snapshot(session, &view) == RM64_PAPA_OK);
    auto sequence = view.latest_event_sequence;
    int notice_ms = 0;
    bool notice_started = false;
    bool rewound = false;
    for (int i = 0; i < (seconds + 8) * 120; ++i) {
        if (pause_rewind && !rewound && view.stage_clock_ms == 5000) {
            rewind_automatic_pair(session, view, sequence);
            rewound = true;
        }
        rm64_papa_timeline timeline{};
        CHECK(rm64_papa_timeline_get(session, &timeline) == RM64_PAPA_OK);
        const auto& camera = timeline.camera;
        if (record_tempo) {
            std::printf("K\t%d\t%d\t%08x\t%08x\t%08x\n", view.stage_clock_ms, timeline.stage_clock_ms,
                        float_word(timeline.bpm), float_word(timeline.beat_origin_ms), float_word(timeline.beat_scale));
        }
        int delta = i % 3 == 0 ? 9 : 8;
        if (read_cadence) CHECK(std::scanf("%d", &delta) == 1 && delta > 0);
        if (pause_rewind && !rewound) delta = std::min(delta, 5000 - view.stage_clock_ms);
        const auto gates = notice_started && notice_ms < 2730 ? RM64_PAPA_GATE_NO_MISS_NOTICE : 0u;
        std::printf("F\t%d\t%d\t%.17g\t%.17g\t%.17g\n", view.stage_clock_ms, delta, camera.x, camera.y, camera.size);
        CHECK(rm64_papa_step_chart(session, delta, gates, nullptr, 0, &frame) == RM64_PAPA_OK);
        CHECK(rm64_papa_snapshot(session, &view) == RM64_PAPA_OK);
        while (sequence < view.latest_event_sequence) {
            rm64_papa_event events[16]{};
            std::uint32_t written = 0;
            CHECK(rm64_papa_read_events(session, sequence, events, std::size(events), &written) == RM64_PAPA_OK);
            CHECK(written != 0);
            for (std::uint32_t event_index = 0; event_index < written; ++event_index) {
                const auto& event = events[event_index];
                CHECK(event.sequence == ++sequence);
                if (event.type == RM64_PAPA_EVENT_DEMO_TOUCH) {
                    const auto& input = event.value.demonstration;
                    std::printf("I\t%u\t%u\t%d\t%d\t%d\n", input.touch.action, input.touch.id,
                                input.touch.x, input.touch.y, input.origin_note_id);
                } else {
                    trace_replay_event(event, view.stage_clock_ms);
                }
                if (event.type == RM64_PAPA_EVENT_NO_MISS_NOTICE && event.value.no_miss_notice == RM64_PAPA_NO_MISS_SHOW) {
                    notice_started = true;
                }
            }
        }
        if (frame.gameplay_updated) {
            trace_replay_feedback(session);
            if (trace == CatalogTrace::PathRanges) trace_active_path_ranges(session, view.stage_clock_ms);
        }
        rm64_papa_result result{};
        const auto status = rm64_papa_result_get(session, &result);
        if (status == RM64_PAPA_OK) {
            if (pause_rewind) CHECK(rewound && result.outcome == RM64_PAPA_COMPLETED && result.has_natural_summary &&
                                    result.record_score == 4810 && result.terminal.amazing == 375 && result.terminal.miss == 0);
            trace_replay_terminal(result, terminal_details ? session : nullptr);
            rm64_papa_destroy(session);
            return;
        }
        CHECK(status == RM64_PAPA_NO_RESULT);
        if (notice_started && notice_ms < 2730) {
            const float seconds_delta = static_cast<float>(delta) / 1000.0f;
            notice_ms += static_cast<int>(seconds_delta * 1000.0f);
        }
    }
    CHECK(false && "catalog replay reached its frame limit");
}

void revive_fifo_trace(const std::string& bytes) {
    char name[24];
    CHECK(std::scanf("%23s", name) == 1);
    const std::string_view mode = name;
    CHECK(mode == "at_expiry" || mode == "after_expiry");
    auto setup = ordinary_replay_setup;
    setup.role = {1004, 80, 0, 0, 0, 0, 0, 0, 0, 0};
    setup.life = {1, 0, 1, 0, 0};
    rm64_papa_session* session = nullptr;
    CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
    const rm64_papa_revive_setup revival{{10, 0, 0, 0, 0}, 40};
    CHECK(rm64_papa_configure_revival(session, &revival) == RM64_PAPA_OK);
    CHECK(rm64_papa_configure_stars(session, &normal_184_stars) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);

    rm64_papa_snapshot_data state{};
    std::uint64_t cursor = 0;
    int frame_start = 0;
    const auto record_events = [&] {
        CHECK(rm64_papa_snapshot(session, &state) == RM64_PAPA_OK);
        while (cursor < state.latest_event_sequence) {
            rm64_papa_event event{};
            std::uint32_t written = 0;
            CHECK(rm64_papa_read_events(session, cursor, &event, 1, &written) == RM64_PAPA_OK && written == 1);
            CHECK(event.sequence == ++cursor);
            switch (event.type) {
                case RM64_PAPA_EVENT_REVIVE_OFFER:
                    std::printf("O\t%d\t%d\n", state.stage_clock_ms, event.value.revive_offer.price);
                    break;
                case RM64_PAPA_EVENT_PAID_REVIVE:
                    std::printf("V\t%d\t%d\n", event.value.paid_revival.stage_clock_ms,
                                event.value.paid_revival.restored_life);
                    break;
                case RM64_PAPA_EVENT_REVIVE_PROTECTION:
                    std::printf("%c\t%d\n", event.value.revive_protection == RM64_PAPA_PROTECTION_START ? 'B' : 'E',
                                frame_start);
                    break;
                case RM64_PAPA_EVENT_JUDGEMENT:
                case RM64_PAPA_EVENT_NOTE_SOUND:
                case RM64_PAPA_EVENT_RESULT_STAGE:
                    trace_replay_event(event, state.stage_clock_ms);
                    break;
            }
        }
    };
    const auto step = [&](int delta, std::initializer_list<rm64_papa_input> inputs = {}) {
        frame_start = state.stage_clock_ms;
        rm64_papa_frame_output output{};
        const rm64_papa_frame_input frame{delta, 0, 960, 640, 320};
        CHECK(rm64_papa_step(session, &frame, inputs.begin(), static_cast<std::uint32_t>(inputs.size()),
                             &output) == RM64_PAPA_OK);
        record_events();
    };
    record_events();
    for (int i = 0; i < 4; ++i) step(16);
    CHECK(state.stage_clock_ms == 120);
    step(3684);
    step(740);
    step(366, {{RM64_PAPA_DOWN, 7, 240, 260}, {RM64_PAPA_DOWN, 17, 480, 440}});
    step(16, {{RM64_PAPA_UP, 7, 240, 260}});
    CHECK(state.phase == RM64_PAPA_PHASE_PAUSED && state.stage_clock_ms == 4910);
    CHECK(rm64_papa_control(session, RM64_PAPA_REVIVE_ACCEPTED) == RM64_PAPA_OK);
    record_events();
    for (int i = 0; i < 3; ++i) step(1000);
    step(16);
    step(16);
    rm64_papa_result result{};
    if (mode == "at_expiry") {
        step(24, {{RM64_PAPA_UP, 17, 480, 440}});
        CHECK(state.phase == RM64_PAPA_PHASE_PLAYING);
        CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_NO_RESULT);
    } else {
        step(24);
        step(16, {{RM64_PAPA_UP, 17, 480, 440}});
        CHECK(state.phase == RM64_PAPA_PHASE_FINISHED);
        CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_OK && result.outcome == RM64_PAPA_FAILED);
        trace_replay_terminal(result);
    }
    std::printf("W\t%d\t%d\t%d\t%u\t%u\n", state.stage_clock_ms, state.life, state.score, state.combo, state.miss);
    rm64_papa_destroy(session);
}

void opening_receiver_trace(const std::string& bytes, std::optional<int> saved_offset = {}) {
    auto setup = ordinary_replay_setup;
    if (saved_offset) setup.saved_offset_ms = *saved_offset;
    rm64_papa_session* session = nullptr;
    CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    rm64_papa_snapshot_data state{};
    CHECK(rm64_papa_snapshot(session, &state) == RM64_PAPA_OK);
    auto cursor = state.latest_event_sequence;
    char phase[40];
    int delta;
    std::uint32_t gates, count;
    while (std::scanf("%39s %d %u %u", phase, &delta, &gates, &count) == 4) {
        std::vector<rm64_papa_input> inputs(count);
        for (auto& input : inputs) {
            CHECK(std::scanf("%u %u %hd %hd", &input.action, &input.id, &input.x, &input.y) == 4);
        }
        rm64_papa_frame_output output{};
        CHECK(rm64_papa_step_chart(session, delta, gates, inputs.data(), count, &output) == RM64_PAPA_OK);
        CHECK(rm64_papa_snapshot(session, &state) == RM64_PAPA_OK);
        unsigned resumed = 0;
        while (cursor < state.latest_event_sequence) {
            rm64_papa_event event{};
            std::uint32_t written = 0;
            CHECK(rm64_papa_read_events(session, cursor, &event, 1, &written) == RM64_PAPA_OK && written == 1);
            CHECK(event.sequence == ++cursor);
            if (event.type == RM64_PAPA_EVENT_MUSIC && event.value.music == RM64_PAPA_MUSIC_RESUME) ++resumed;
            if (saved_offset && event.type == RM64_PAPA_EVENT_JUDGEMENT) {
                const auto& j = event.value.judgement;
                std::printf("J\t%s\t%d\t%d\t%u\t%d\t%u\t%d\t%d\t%d\t%d\n", phase,
                            j.stage_clock_ms, j.note_id, j.contact_id, j.segment, j.kind,
                            j.raw_grade, j.candidate_grade, j.adjusted_grade, j.score);
            }
        }
        std::array<rm64_papa_contact_state, 10> contacts{};
        CHECK(rm64_papa_read_contacts(session, 0, contacts.data(), contacts.size(), &count) == RM64_PAPA_OK);
        std::printf("%s\t%d\t%u\t%u\t%u", phase, state.stage_clock_ms, output.gameplay_updated, resumed, count);
        for (std::uint32_t index = 0; index < count; ++index) {
            const auto& contact = contacts[index];
            CHECK(saved_offset || !contact.has_matched_note);
            std::printf("\t%u:%d:%d:%d", contact.id, contact.down_clock_ms, contact.x, contact.y);
            if (saved_offset && contact.has_matched_note) {
                std::printf(":%d:%d", contact.matched_note_id, contact.last_match_clock_ms);
            }
        }
        std::putchar('\n');
    }
    CHECK(std::feof(stdin));
    rm64_papa_destroy(session);
}

void paused_offset_trace(const std::string& bytes, bool trace) {
    struct SaveProbe {
        bool accept;
        unsigned calls = 0;
        int proposed = 0;
    };
    const auto persist = [](void* context, std::int32_t value) -> std::int32_t {
        auto& probe = *static_cast<SaveProbe*>(context);
        ++probe.calls;
        probe.proposed = value;
        return probe.accept;
    };
    if (trace) {
        int saved, delta, accept;
        while (std::scanf("%d %d %d", &saved, &delta, &accept) == 3) {
            auto setup = ordinary_replay_setup;
            setup.saved_offset_ms = saved;
            rm64_papa_session* session = nullptr;
            CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
            CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
            CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE) == RM64_PAPA_OK);
            SaveProbe probe{accept != 0};
            const auto status = rm64_papa_adjust_paused_offset(session, delta, persist, &probe);
            rm64_papa_snapshot_data snap{};
            CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK);
            int current_offset;
            CHECK(rm64_papa_saved_offset_get(session, &current_offset) == RM64_PAPA_OK);
            std::printf("A\t%d\t%u\t%d\t%d\t%d\n", status, probe.calls, probe.proposed,
                        current_offset, snap.stage_clock_ms);
            rm64_papa_destroy(session);
        }
        CHECK(std::feof(stdin));
    }

    struct Case { int paused_at, delta; bool accept; int clock, segment; };
    constexpr Case cases[]{{5274, 30, true, 5304, 7}, {5274, -70, true, 5204, 7},
                           {5274, 30, false, 5274, 7}, {8249, 10, true, 8259, -1}};
    for (const auto& sample : cases) {
        const auto setup = device_replay_setup();
        rm64_papa_session* session = nullptr;
        CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
        SaveProbe probe{sample.accept};
        CHECK(rm64_papa_adjust_paused_offset(session, sample.delta, persist, &probe) == RM64_PAPA_BAD_STATE);
        CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
        const auto step = [&](int delta, const rm64_papa_input* touches = nullptr, unsigned count = 0) {
            const rm64_papa_frame_input frame{delta, 0, 836.26355, 645.6537, 298.7};
            rm64_papa_frame_output out{};
            CHECK(rm64_papa_step(session, &frame, touches, count, &out) == RM64_PAPA_OK && !out.ignored_inputs);
            return out.gameplay_updated;
        };
        for (int i = 0; i < 4; ++i) CHECK(!step(0));
        CHECK(step(3685) && step(944));
        constexpr rm64_papa_input pair[]{{RM64_PAPA_DOWN, 7, 353, 260}, {RM64_PAPA_DOWN, 17, 610, 454}};
        CHECK(step(1, pair, 2));
        for (int clock = 4750; clock < sample.paused_at; clock += 16) CHECK(step(std::min(16, sample.paused_at - clock)));
        CHECK(rm64_papa_adjust_paused_offset(session, sample.delta, persist, &probe) == RM64_PAPA_BAD_STATE);
        CHECK(probe.calls == 0);
        CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE) == RM64_PAPA_OK);
        rm64_papa_timeline timeline{};
        CHECK(rm64_papa_timeline_get(session, &timeline) == RM64_PAPA_OK && timeline.stage_clock_ms == sample.paused_at);
        CHECK(rm64_papa_adjust_paused_offset(session, sample.delta, persist, &probe) ==
              (sample.accept ? RM64_PAPA_OK : RM64_PAPA_OFFSET_NOT_SAVED));
        CHECK(probe.calls == 1 && probe.proposed == sample.delta);
        CHECK(rm64_papa_timeline_get(session, &timeline) == RM64_PAPA_OK && timeline.stage_clock_ms == sample.paused_at);
        rm64_papa_snapshot_data snap{};
        CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK && snap.stage_clock_ms == sample.clock);
        rm64_papa_contact_state contacts[2]{};
        std::uint32_t count;
        CHECK(rm64_papa_read_contacts(session, 0, contacts, 2, &count) == RM64_PAPA_OK && count == 2);
        CHECK(contacts[0].id == 7 && contacts[0].matched_note_id == 0 && contacts[0].last_match_clock_ms == 4749);
        CHECK(contacts[1].id == 17 && contacts[1].matched_note_id == 1 && contacts[1].last_match_clock_ms == 4749);
        constexpr rm64_papa_input up{RM64_PAPA_UP, 7, 353, 260};
        auto sequence = snap.latest_event_sequence;
        CHECK(!step(100, &up, 1));
        CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK && snap.stage_clock_ms == sample.clock);
        unsigned releases = 0;
        while (sequence < snap.latest_event_sequence) {
            rm64_papa_event event{};
            CHECK(rm64_papa_read_events(session, sequence++, &event, 1, &count) == RM64_PAPA_OK && count == 1);
            if (event.type != RM64_PAPA_EVENT_JUDGEMENT) continue;
            const auto& judge = event.value.judgement;
            CHECK(judge.kind == RM64_PAPA_NOTE_EARLY_UP && judge.note_id == 0 && judge.contact_id == 7);
            CHECK(judge.stage_clock_ms == sample.clock && judge.segment == sample.segment && judge.raw_grade == 3);
            ++releases;
        }
        CHECK(releases == (sample.segment >= 0 ? 1u : 0u));
        if (trace) std::printf("H\t%d\t%d\t%d\t%d\n", sample.delta, sample.accept, sample.clock, sample.segment);
        CHECK(rm64_papa_read_contacts(session, 0, contacts, 2, &count) == RM64_PAPA_OK && count == 1);
        CHECK(contacts[0].id == 17 && contacts[0].has_matched_note && contacts[0].matched_note_id == 1);
        CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
        CHECK(!step(3000) && !step(16));
        CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK && snap.stage_clock_ms == sample.clock);
        CHECK(step(16));
        CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK && snap.stage_clock_ms == sample.clock + 16);
        rm64_papa_destroy(session);
    }
}

enum class PausedActor { Hold, LongSlide, ReleasedHold };

void paused_actor_clock_trace(const std::string& bytes, bool trace, PausedActor test = PausedActor::Hold) {
    const bool long_slide = test == PausedActor::LongSlide;
    const auto chart = read_mde(bytes);
    const int note_id = long_slide ? 143 : 20;
    const auto& hold = chart.notes.at(note_id);
    CHECK(hold.id == note_id);
    CHECK(long_slide ? hold.kind == MdeNoteKind::LongSlide
                     : hold.kind == MdeNoteKind::Hold && hold.tail->head_follow == true);
    const auto paused_clock = hold.tick_ms + 1;
    std::int32_t adjustment = long_slide ? 130 : 500;
    const MdeCameraPose camera{hold.position, 80};
    auto setup = device_replay_setup();
    rm64_papa_session* session = nullptr;
    CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    const auto step = [&](int delta, const rm64_papa_input* input = nullptr) {
        const rm64_papa_frame_input frame{delta, 0, camera.position.x, camera.position.y, camera.size};
        rm64_papa_frame_output out{};
        CHECK(rm64_papa_step(session, &frame, input, input != nullptr, &out) == RM64_PAPA_OK);
        return out.gameplay_updated;
    };
    auto find_actor = [&]() {
        rm64_papa_pose_data frame{};
        CHECK(rm64_papa_pose_snapshot(session, &frame) == RM64_PAPA_OK);
        for (std::uint32_t i = 0; i < frame.active_note_count; ++i) {
            rm64_papa_note_pose pose{};
            std::uint32_t written;
            CHECK(rm64_papa_read_notes(session, i, &pose, 1, &written) == RM64_PAPA_OK && written == 1);
            if (pose.id == hold.id) return std::pair{frame.note_pose_clock_ms, pose};
        }
        CHECK(false);
        return std::pair<std::int64_t, rm64_papa_note_pose>{};
    };
    for (int i = 0; i < 4; ++i) CHECK(!step(0));
    CHECK(step(hold.tick_ms - 120));
    const auto to_touch = [&](unsigned action, MdePoint position) {
        const auto screen = project_note_for_touch(position, camera);
        return rm64_papa_input{action, 17, static_cast<std::int16_t>(screen.x), static_cast<std::int16_t>(screen.y)};
    };
    const PapaHoldPath path(hold);
    const auto down = to_touch(RM64_PAPA_DOWN, path.head_at(hold, hold.tick_ms + 50));
    CHECK(step(1, &down));
    const auto [before_clock, before] = find_actor();
    CHECK(before_clock == paused_clock + 50 && before.has_primary_contact && before.primary_contact == 17);
    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE) == RM64_PAPA_OK);
    const auto save = [](void* expected, std::int32_t value) -> std::int32_t {
        return value == *static_cast<const std::int32_t*>(expected);
    };
    CHECK(rm64_papa_adjust_paused_offset(session, adjustment, save, &adjustment) == RM64_PAPA_OK);
    const auto [held_clock, held] = find_actor();
    if (trace) std::printf("P\t%lld\t%.9g\t%.9g\n", static_cast<long long>(held_clock), held.center.x, held.center.y);
    CHECK(held_clock == before_clock && held.center.x == before.center.x && held.center.y == before.center.y);
    if (test == PausedActor::ReleasedHold) {
        rm64_papa_snapshot_data snapshot{};
        rm64_papa_hud hud{};
        rm64_papa_feedback_batch batch{};
        CHECK(rm64_papa_snapshot(session, &snapshot) == RM64_PAPA_OK && snapshot.score == 12);
        const auto up = to_touch(RM64_PAPA_UP, {before.center.x, before.center.y});
        uint32_t ignored;
        CHECK(rm64_papa_dispatch_inputs(session, &up, 1, &ignored) == RM64_PAPA_OK && ignored == 0);
        std::array<rm64_papa_event, 8> events{};
        uint32_t count;
        CHECK(rm64_papa_read_events(session, snapshot.latest_event_sequence, events.data(), events.size(),
                                   &count) == RM64_PAPA_OK);
        unsigned releases = 0;
        for (uint32_t i = 0; i < count; ++i) {
            if (events[i].type != RM64_PAPA_EVENT_JUDGEMENT) continue;
            const auto& j = events[i].value.judgement;
            CHECK(j.kind == RM64_PAPA_NOTE_EARLY_UP && j.note_id == note_id && j.contact_id == 17);
            CHECK(j.stage_clock_ms == paused_clock + adjustment && j.raw_grade == 3 && j.adjusted_grade == 2);
            if (trace) trace_replay_event(events[i], j.stage_clock_ms, false, false);
            ++releases;
        }
        CHECK(releases == 1);
        CHECK(rm64_papa_feedback_get(session, &batch) == RM64_PAPA_OK && batch.count == 0);
        CHECK(rm64_papa_hud_get(session, &hud) == RM64_PAPA_OK && hud.score == 12);
        CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
        CHECK(rm64_papa_hud_get(session, &hud) == RM64_PAPA_OK && hud.score == 17);
        CHECK(!step(3000) && !step(16));
        CHECK(rm64_papa_feedback_get(session, &batch) == RM64_PAPA_OK && batch.count == 0);
        CHECK(step(16));
        CHECK(rm64_papa_feedback_get(session, &batch) == RM64_PAPA_OK && batch.count == 1);
        const auto& row = batch.rows[0];
        CHECK(row.note_id == note_id && row.raw_grade == 3 && row.adjusted_grade == 2);
        CHECK(row.has_contact && row.contact_id == 17 && row.combo_before == 1);
        const auto anchor = project_note_for_touch({before.center.x, before.center.y}, camera);
        CHECK(row.x == static_cast<int>(anchor.x) && row.y == static_cast<int>(anchor.y));
        if (trace) trace_replay_feedback(session);
        CHECK(step(16));
        CHECK(rm64_papa_feedback_get(session, &batch) == RM64_PAPA_OK && batch.count == 0);
        rm64_papa_destroy(session);
        return;
    }
    CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
    CHECK(!step(3000) && !step(16));
    const auto move = to_touch(RM64_PAPA_MOVE, {before.center.x, before.center.y});
    rm64_papa_snapshot_data snapshot{};
    CHECK(rm64_papa_snapshot(session, &snapshot) == RM64_PAPA_OK);
    auto sequence = snapshot.latest_event_sequence;
    CHECK(step(16, &move));
    CHECK(rm64_papa_snapshot(session, &snapshot) == RM64_PAPA_OK);
    std::size_t segments = 0;
    while (sequence < snapshot.latest_event_sequence) {
        rm64_papa_event event{};
        std::uint32_t written;
        CHECK(rm64_papa_read_events(session, sequence++, &event, 1, &written) == RM64_PAPA_OK && written == 1);
        if (event.type != RM64_PAPA_EVENT_JUDGEMENT || event.value.judgement.note_id != hold.id) continue;
        const auto& j = event.value.judgement;
        if (trace) std::printf("J\t%d\t%u\t%d\t%d\n", j.stage_clock_ms, j.kind, j.segment, j.raw_grade);
        CHECK(j.kind == RM64_PAPA_NOTE_SEGMENT && j.stage_clock_ms == paused_clock + adjustment);
        CHECK(j.segment == static_cast<int>(++segments) && j.raw_grade == 0);
    }
    CHECK(segments == (long_slide ? 2u : 7u));
    const auto [after_clock, after] = find_actor();
    if (trace) std::printf("P\t%lld\t%.9g\t%.9g\n", static_cast<long long>(after_clock), after.center.x, after.center.y);
    CHECK(after_clock == paused_clock + adjustment + 16 + 50 && after.has_primary_contact);
    CHECK(after.center.x != before.center.x || after.center.y != before.center.y);
    if (long_slide) {
        // The next frame sees the new actor center while the finger stays still.
        CHECK(step(16));
        CHECK(rm64_papa_snapshot(session, &snapshot) == RM64_PAPA_OK);
        unsigned outside = 0;
        while (sequence < snapshot.latest_event_sequence) {
            rm64_papa_event event{};
            std::uint32_t written;
            CHECK(rm64_papa_read_events(session, sequence++, &event, 1, &written) == RM64_PAPA_OK && written == 1);
            if (event.type != RM64_PAPA_EVENT_JUDGEMENT || event.value.judgement.note_id != hold.id) continue;
            const auto& j = event.value.judgement;
            CHECK(j.kind == RM64_PAPA_NOTE_OUTSIDE && j.stage_clock_ms == paused_clock + adjustment + 16);
            CHECK(j.has_contact && j.contact_id == 17 && j.segment == 2 && j.raw_grade == 3);
            if (trace) std::printf("J\t%d\t%u\t%d\t%d\n", j.stage_clock_ms, j.kind, j.segment, j.raw_grade);
            ++outside;
        }
        CHECK(outside == 1 && !find_actor().second.has_primary_contact);
        rm64_papa_contact_state contact{};
        std::uint32_t written;
        CHECK(rm64_papa_read_contacts(session, 0, &contact, 1, &written) == RM64_PAPA_OK && written == 1);
        CHECK(contact.id == 17 && !contact.active && !contact.has_matched_note);
        if (trace) std::printf("C\t%u\t%u\t%u\n", contact.id, contact.active, contact.has_matched_note);
        const auto up = to_touch(RM64_PAPA_UP, {before.center.x, before.center.y});
        const auto misses = snapshot.miss;
        CHECK(step(16, &up));
        CHECK(rm64_papa_snapshot(session, &snapshot) == RM64_PAPA_OK && snapshot.miss == misses);
        CHECK(rm64_papa_read_contacts(session, 0, &contact, 1, &written) == RM64_PAPA_OK && written == 0);
        if (trace) std::printf("U\t%u\n", written);
    }
    rm64_papa_destroy(session);
}

void paused_camera_clock_trace(const std::string& bytes, bool trace) {
    const auto chart = read_mde(bytes);
    constexpr std::int32_t paused_at = 5000, offset = -140;
    auto setup = device_replay_setup();
    rm64_papa_session* session = nullptr;
    CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    const auto step = [&](int delta, const rm64_papa_input* inputs = nullptr, std::uint32_t count = 0) {
        rm64_papa_frame_output out{};
        CHECK(rm64_papa_step_chart(session, delta, 0, inputs, count, &out) == RM64_PAPA_OK);
        CHECK(out.ignored_inputs == 0);
        return out.gameplay_updated;
    };
    const auto timeline = [&]() {
        rm64_papa_timeline value{};
        CHECK(rm64_papa_timeline_get(session, &value) == RM64_PAPA_OK);
        return value;
    };
    const auto observe = [&](const char* phase, int actor_clock, int score) {
        rm64_papa_snapshot_data view{};
        CHECK(rm64_papa_snapshot(session, &view) == RM64_PAPA_OK && view.score == score);
        const auto data = timeline();
        CHECK(data.stage_clock_ms == actor_clock);
        rm64_papa_pose_data pose{};
        CHECK(rm64_papa_pose_snapshot(session, &pose) == RM64_PAPA_OK);
        CHECK(pose.note_pose_clock_ms == actor_clock + 50 && pose.active_note_count == 2);
        const auto& camera = data.camera;
        if (trace) std::printf("%s\t%d\t%d\t%08x\t%08x\t%08x\t%d\n", phase, view.stage_clock_ms, actor_clock,
                               float_word(static_cast<float>(camera.x)), float_word(static_cast<float>(camera.y)),
                               float_word(static_cast<float>(camera.size)), view.score);
        return data;
    };
    for (int i = 0; i < 4; ++i) CHECK(!step(0));
    CHECK(step(3684) && step(945)); // 120 → 3804 → 4749.
    const auto start = timeline();
    const MdeCameraPose camera{{start.camera.x, start.camera.y}, start.camera.size};
    std::array<rm64_papa_input, 2> pair{};
    for (std::uint32_t id = 0; id < pair.size(); ++id) {
        CHECK(chart.notes[id].id == static_cast<int>(id));
        const auto screen = project_note_for_touch(chart.notes[id].position, camera);
        pair[id] = {RM64_PAPA_DOWN, id, static_cast<std::int16_t>(screen.x), static_cast<std::int16_t>(screen.y)};
    }
    CHECK(step(1, pair.data(), pair.size()));
    for (int clock = 4750; clock < paused_at; clock += 16) CHECK(step(std::min(16, paused_at - clock)));
    const auto before = observe("before", paused_at, 120);
    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE) == RM64_PAPA_OK);
    const auto save = [](void*, std::int32_t proposed) -> std::int32_t { return proposed == offset; };
    CHECK(rm64_papa_adjust_paused_offset(session, offset, save, nullptr) == RM64_PAPA_OK);
    const auto held = observe("held", paused_at, 120);
    CHECK(before.camera.x == held.camera.x && before.camera.y == held.camera.y && before.camera.size == held.camera.size);
    CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
    CHECK(!step(3000) && !step(16));
    observe("resume", paused_at, 120);
    CHECK(step(16));
    const auto after = observe("updated", paused_at + offset + 16, 120);
    rm64_papa_camera_pose independent{};
    CHECK(rm64_papa_camera_at(session, after.stage_clock_ms, &independent) == RM64_PAPA_OK);
    CHECK(after.camera.size != independent.size);
    if (trace) std::printf("stateless\t%d\t%08x\t%08x\t%08x\n", after.stage_clock_ms,
                           float_word(static_cast<float>(independent.x)), float_word(static_cast<float>(independent.y)),
                           float_word(static_cast<float>(independent.size)));
    rm64_papa_destroy(session);
}

void rewound_pair_admission_contract(const std::string& bytes) {
    auto setup = device_replay_setup();
    setup.role.miss_protection_8 = 0;
    setup.role.grade_protection_17 = 0;
    rm64_papa_session* session = nullptr;
    CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);

    const auto step = [&](int delta, const rm64_papa_input* inputs = nullptr, std::uint32_t count = 0) {
        rm64_papa_frame_output out{};
        CHECK(rm64_papa_step_chart(session, delta, 0, inputs, count, &out) == RM64_PAPA_OK);
        CHECK(!out.ignored_inputs);
        return out.gameplay_updated;
    };
    const auto check_pair = [&](int clock, int miss) {
        rm64_papa_snapshot_data view{};
        CHECK(rm64_papa_snapshot(session, &view) == RM64_PAPA_OK);
        CHECK(view.stage_clock_ms == clock && view.score == 24 && view.amazing == 2 && view.miss == miss);
        std::array<rm64_papa_contact_state, 2> slots{};
        std::uint32_t count;
        CHECK(rm64_papa_read_contacts(session, 0, slots.data(), slots.size(), &count) == RM64_PAPA_OK && count == 2);
        CHECK(slots[0].id == 7 && slots[0].has_matched_note == (miss == 0));
        CHECK(slots[1].id == 17 && slots[1].has_matched_note && slots[1].matched_note_id == 1);
    };

    for (int i = 0; i < 4; ++i) CHECK(!step(0));
    CHECK(step(3684) && step(945));
    constexpr rm64_papa_input pair[]{{RM64_PAPA_DOWN, 7, 353, 260}, {RM64_PAPA_DOWN, 17, 610, 454}};
    CHECK(step(1, pair, 2));
    check_pair(4750, 0);
    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE) == RM64_PAPA_OK);
    const auto save = [](void*, std::int32_t value) -> std::int32_t { return value == -1000; };
    CHECK(rm64_papa_adjust_paused_offset(session, -1000, save, nullptr) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
    CHECK(!step(3000) && !step(16));
    constexpr rm64_papa_input outside{RM64_PAPA_MOVE, 7, 0, 0};
    CHECK(step(53, &outside, 1));
    check_pair(3803, 0);
    CHECK(step(1));
    check_pair(3804, 0);
    CHECK(step(1));
    check_pair(3805, 1);
    rm64_papa_destroy(session);
}

void rewound_pending_pair_contract(const std::string& bytes) {
    auto setup = device_replay_setup();
    setup.role.miss_protection_8 = 0;
    rm64_papa_session* session = nullptr;
    CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    const auto step = [&](int delta, const rm64_papa_input* input = nullptr) {
        rm64_papa_frame_output frame{};
        CHECK(rm64_papa_step_chart(session, delta, 0, input, input != nullptr, &frame) == RM64_PAPA_OK);
        CHECK(!frame.ignored_inputs);
        return frame.gameplay_updated;
    };
    const auto contacts = [&] {
        std::array<rm64_papa_contact_state, 2> states{};
        std::uint32_t count;
        CHECK(rm64_papa_read_contacts(session, 0, states.data(), states.size(), &count) == RM64_PAPA_OK);
        CHECK(count == 2 && states[0].id == 17 && states[1].id == 7);
        CHECK(states[0].has_matched_note && states[0].matched_note_id == 1 && states[0].last_match_clock_ms == 4749);
        CHECK(states[1].down_clock_ms == 4819);
        return states[1];
    };

    for (int i = 0; i < 4; ++i) CHECK(!step(0));
    CHECK(step(3684) && step(945));
    constexpr rm64_papa_input lower{RM64_PAPA_DOWN, 17, 610, 454};
    constexpr rm64_papa_input pending{RM64_PAPA_DOWN, 7, 0, 0};
    CHECK(step(70, &lower) && step(0, &pending));
    CHECK(!contacts().has_matched_note);
    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE) == RM64_PAPA_OK);
    const auto save = [](void*, std::int32_t value) -> std::int32_t { return value == -90; };
    CHECK(rm64_papa_adjust_paused_offset(session, -90, save, nullptr) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
    CHECK(!step(3000) && !step(16));
    CHECK(!contacts().has_matched_note);

    rm64_papa_snapshot_data snapshot{};
    CHECK(rm64_papa_snapshot(session, &snapshot) == RM64_PAPA_OK);
    CHECK(snapshot.stage_clock_ms == 4729 && snapshot.score == 24);
    auto cursor = snapshot.latest_event_sequence;
    constexpr rm64_papa_input move{RM64_PAPA_MOVE, 7, 353, 260};
    CHECK(step(120, &move));
    const auto upper = contacts();
    CHECK(upper.has_matched_note && upper.matched_note_id == 0 && upper.last_match_clock_ms == 4729);
    std::array<rm64_papa_event, 8> events{};
    std::uint32_t count;
    CHECK(rm64_papa_read_events(session, cursor, events.data(), events.size(), &count) == RM64_PAPA_OK);
    CHECK(count == 2 && events[1].type == RM64_PAPA_EVENT_JUDGEMENT);
    const auto& judgement = events[1].value.judgement;
    CHECK(judgement.stage_clock_ms == 4729 && judgement.note_id == 0 && judgement.contact_id == 7);
    CHECK(judgement.kind == RM64_PAPA_NOTE_HEAD && judgement.raw_grade == 0 && judgement.candidate_grade == 1);
    CHECK(rm64_papa_snapshot(session, &snapshot) == RM64_PAPA_OK && snapshot.score == 36 && snapshot.amazing == 3);
    CHECK(step(0)); // The next update consumes only the unseen segments after the rewind.
    CHECK(rm64_papa_snapshot(session, &snapshot) == RM64_PAPA_OK && snapshot.score == 72 && snapshot.amazing == 6);
    rm64_papa_destroy(session);
}

void rewound_retired_pair_contract(const std::string& bytes) {
    auto setup = device_replay_setup();
    setup.role.miss_protection_8 = 0;
    rm64_papa_session* session = nullptr;
    CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    const auto step = [&](int delta, const rm64_papa_input* inputs = nullptr, std::uint32_t count = 0) {
        rm64_papa_frame_output frame{};
        CHECK(rm64_papa_step_chart(session, delta, 0, inputs, count, &frame) == RM64_PAPA_OK);
        CHECK(frame.ignored_inputs == 0);
        return frame.gameplay_updated;
    };
    const auto only_next_tap = [&] {
        rm64_papa_note_pose note{};
        rm64_papa_pose_data pose{};
        std::uint32_t count = 0;
        CHECK(rm64_papa_pose_snapshot(session, &pose) == RM64_PAPA_OK && pose.active_note_count == 1);
        CHECK(rm64_papa_read_notes(session, 0, &note, 1, &count) == RM64_PAPA_OK && count == 1);
        CHECK(note.id == 2 && note.kind == RM64_PAPA_POSE_TAP && note.state == RM64_PAPA_ACTOR_OPEN);
    };
    for (int i = 0; i < 4; ++i) CHECK(!step(0));
    for (const auto delta : {3684, 945, 201, 3578, 1, 1, 0}) CHECK(step(delta));
    only_next_tap();
    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE) == RM64_PAPA_OK);
    const auto save = [](void*, std::int32_t value) -> std::int32_t { return value == -1000; };
    CHECK(rm64_papa_adjust_paused_offset(session, -1000, save, nullptr) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
    CHECK(!step(3000) && !step(16));

    constexpr rm64_papa_input pressed[]{{RM64_PAPA_DOWN, 7, 353, 260}, {RM64_PAPA_DOWN, 17, 610, 454}};
    constexpr rm64_papa_input released[]{{RM64_PAPA_UP, 7, 353, 260}, {RM64_PAPA_UP, 17, 610, 454}};
    CHECK(step(998, pressed, 2)); // 7530 → 8528, where the retired pair used to be active.
    only_next_tap();
    CHECK(step(2, released, 2));
    only_next_tap();
    rm64_papa_snapshot_data view{};
    CHECK(rm64_papa_snapshot(session, &view) == RM64_PAPA_OK);
    CHECK(view.stage_clock_ms == 8530 && view.miss == 2 && view.score == 0);

    CHECK(step(943)); // The later Tap remains playable with a fresh contact.
    rm64_papa_timeline timeline{};
    CHECK(rm64_papa_timeline_get(session, &timeline) == RM64_PAPA_OK);
    const MdeCameraPose camera{{timeline.camera.x, timeline.camera.y}, timeline.camera.size};
    const auto tap = read_mde(bytes).notes.at(2);
    const auto point = project_note_for_touch(tap.position, camera);
    const rm64_papa_input down{RM64_PAPA_DOWN, 7, static_cast<int16_t>(point.x), static_cast<int16_t>(point.y)};
    CHECK(step(1, &down, 1));
    CHECK(rm64_papa_snapshot(session, &view) == RM64_PAPA_OK);
    CHECK(view.stage_clock_ms == 9474 && view.miss == 2 && view.amazing == 1 && view.score == 12);
    rm64_papa_destroy(session);
}

void android_lifecycle_trace(const std::string& bytes, std::uint32_t mode, const char* label) {
    auto setup = ordinary_replay_setup;
    setup.mode = mode;
    rm64_papa_session* session = nullptr;
    CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_APP_FOREGROUND) == RM64_PAPA_BAD_STATE);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    const auto step = [&](int delta, const rm64_papa_input* inputs = nullptr, std::uint32_t count = 0) {
        rm64_papa_frame_output out{};
        CHECK(rm64_papa_step_chart(session, delta, 0, inputs, count, &out) == RM64_PAPA_OK);
        CHECK(out.ignored_inputs == (mode == RM64_PAPA_DEMONSTRATION ? count : 0));
        return out;
    };
    for (int i = 0; i < 4; ++i) CHECK(!step(16).gameplay_updated);
    CHECK(step(16).gameplay_updated);

    rm64_papa_snapshot_data snap{};
    CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK && snap.stage_clock_ms == 136);
    auto cursor = snap.latest_event_sequence;
    constexpr rm64_papa_input pair[]{{RM64_PAPA_DOWN, 0, 354, 261}, {RM64_PAPA_DOWN, 1, 611, 454}};
    const auto observe = [&](const char* phase, int clock, bool paused, unsigned resume, unsigned expected_contacts) {
        CHECK(rm64_papa_snapshot(session, &snap) == RM64_PAPA_OK);
        CHECK(snap.stage_clock_ms == clock && (snap.phase == RM64_PAPA_PHASE_PAUSED) == paused);
        unsigned resumed = 0;
        while (cursor < snap.latest_event_sequence) {
            rm64_papa_event event{};
            std::uint32_t written;
            CHECK(rm64_papa_read_events(session, cursor, &event, 1, &written) == RM64_PAPA_OK && written == 1);
            CHECK(event.sequence == ++cursor);
            if (event.type == RM64_PAPA_EVENT_MUSIC && event.value.music == RM64_PAPA_MUSIC_RESUME) ++resumed;
        }
        rm64_papa_contact_state contacts[2]{};
        std::uint32_t count;
        CHECK(rm64_papa_read_contacts(session, 0, contacts, 2, &count) == RM64_PAPA_OK);
        CHECK(count == expected_contacts && resumed == resume);
        for (std::uint32_t i = 0; i < count; ++i) {
            CHECK(!contacts[i].has_matched_note && contacts[i].down_clock_ms == 136);
            CHECK(contacts[i].id == pair[i].id && contacts[i].x == pair[i].x && contacts[i].y == pair[i].y);
        }
        std::printf("%s\t%s\t%d\t%d\t%u\t%u\n", label, phase, snap.stage_clock_ms,
                    snap.phase == RM64_PAPA_PHASE_PAUSED, resumed, count);
    };

    CHECK(rm64_papa_control(session, RM64_PAPA_PAUSE_FORCED) == RM64_PAPA_OK);
    observe("background", 136, true, 0, 0);
    CHECK(rm64_papa_control(session, RM64_PAPA_APP_FOREGROUND) == RM64_PAPA_OK);
    observe("foreground", 136, mode != RM64_PAPA_DEMONSTRATION, 0, 0);
    if (mode != RM64_PAPA_DEMONSTRATION) CHECK(rm64_papa_control(session, RM64_PAPA_CONTINUE) == RM64_PAPA_OK);
    observe("continue_ready", 136, false, 0, 0);
    CHECK(step(1000).countdown_picture == 2);
    observe("hold_1", 136, false, 0, 0);
    CHECK(step(1000).countdown_picture == 1);
    observe("hold_2", 136, false, 0, 0);
    const auto drain = mode == RM64_PAPA_AUTO_REPLAY ? step(1001) : step(1001, pair, 2);
    CHECK(drain.countdown_picture == 0 && !drain.gameplay_updated);
    const unsigned contact_count = mode == RM64_PAPA_ORDINARY ? 2 : 0;
    observe("drain", 136, false, 0, contact_count);
    CHECK(!step(16).gameplay_updated);
    observe("resume_audio", 136, false, 1, contact_count);
    CHECK(step(16).gameplay_updated);
    observe("first_active", 152, false, 0, contact_count);
    rm64_papa_destroy(session);
}

void automatic_replay_window(const std::string& bytes, bool trace = false) {
    auto setup = ordinary_replay_setup;
    setup.mode = RM64_PAPA_AUTO_REPLAY;
    struct Case { int first, second; unsigned early, late, timeouts; };
    constexpr Case cases[]{{4740, 4759, 2, 0, 0}, {4739, 4758, 0, 2, 0}, {4739, 4759, 0, 0, 2}};
    for (const auto& sample : cases) {
        rm64_papa_session* session = nullptr;
        CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
        CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
        rm64_papa_snapshot_data state{};
        CHECK(rm64_papa_snapshot(session, &state) == RM64_PAPA_OK);
        auto cursor = state.latest_event_sequence;
        const auto step = [&](int delta, bool gameplay) {
            rm64_papa_frame_output update{};
            CHECK(rm64_papa_step_chart(session, delta, 0, nullptr, 0, &update) == RM64_PAPA_OK);
            CHECK(update.gameplay_updated == gameplay && update.ignored_inputs == 0);
            CHECK(rm64_papa_snapshot(session, &state) == RM64_PAPA_OK);
            std::pair<unsigned, unsigned> counts{};
            while (cursor < state.latest_event_sequence) {
                rm64_papa_event event{};
                std::uint32_t written = 0;
                CHECK(rm64_papa_read_events(session, cursor, &event, 1, &written) == RM64_PAPA_OK && written == 1);
                CHECK(event.sequence == ++cursor);
                if (event.type == RM64_PAPA_EVENT_DEMO_TOUCH && event.value.demonstration.touch.action == RM64_PAPA_DOWN) {
                    CHECK(event.value.demonstration.origin_note_id < 2);
                    ++counts.first;
                }
                if (event.type == RM64_PAPA_EVENT_JUDGEMENT && event.value.judgement.kind == RM64_PAPA_NOTE_TIMEOUT) {
                    const auto& note = event.value.judgement;
                    CHECK(note.note_id >= 0 && note.note_id < 2 && note.stage_clock_ms == 4950 && note.raw_grade == 3);
                    ++counts.second;
                }
            }
            return counts;
        };
        for (int i = 0; i < 4; ++i) CHECK(step(0, false).first == 0);
        CHECK(state.stage_clock_ms == 120 && step(sample.first - 120, true).first == 0);
        CHECK(state.stage_clock_ms == sample.first && step(sample.second - sample.first, true).first == sample.early);
        CHECK(state.stage_clock_ms == sample.second && step(4950 - sample.second, true).first == sample.late);
        CHECK(step(0, true).second == sample.timeouts);
        if (trace) std::printf("%d\t%d\t%u\t%u\t%u\n", sample.first, sample.second, sample.early, sample.late, sample.timeouts);
        rm64_papa_destroy(session);
    }
}

void demonstration_exit_trace(const std::string& bytes) {
    constexpr rm64_papa_setup setup{62, RM64_PAPA_DEMONSTRATION, 0, 0,
        {}, {10000, 38, 950, 0, 0}};
    rm64_papa_session* session = nullptr;
    CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
    CHECK(rm64_papa_control(session, RM64_PAPA_ENTER) == RM64_PAPA_OK);
    const auto chart = read_mde(bytes);
    const auto boundary = static_cast<std::int32_t>(static_cast<float>(chart.length_seconds) * 1000.0f);
    constexpr rm64_papa_frame_input zero{0, 0, 0, 0, 320};
    rm64_papa_frame_output update{};
    for (int i = 0; i < 4; ++i) {
        CHECK(rm64_papa_step(session, &zero, nullptr, 0, &update) == RM64_PAPA_OK);
    }
    rm64_papa_snapshot_data snapshot{};
    CHECK(rm64_papa_snapshot(session, &snapshot) == RM64_PAPA_OK);
    std::printf("chart\tstage_ms\tfinish_events\n");
    for (const auto target : {boundary - 1, boundary, boundary + 1}) {
        const rm64_papa_frame_input frame{target - snapshot.stage_clock_ms, 0, 0, 0, 320};
        const auto after = snapshot.latest_event_sequence;
        CHECK(rm64_papa_step(session, &frame, nullptr, 0, &update) == RM64_PAPA_OK);
        CHECK(rm64_papa_snapshot(session, &snapshot) == RM64_PAPA_OK && snapshot.stage_clock_ms == target);
        CHECK(snapshot.phase == (target > boundary ? RM64_PAPA_PHASE_FINISHED : RM64_PAPA_PHASE_PLAYING));
        std::array<rm64_papa_event, 4> events{};
        std::uint32_t count = 0;
        CHECK(rm64_papa_read_events(session, after, events.data(), events.size(), &count) == RM64_PAPA_OK);
        std::printf("%s\t%d\t", chart.song_name.c_str(), target);
        if (target > boundary) {
            CHECK(count == 3 && update.demonstration_exit_stage == 0x26);
            CHECK(events[0].type == RM64_PAPA_EVENT_MUSIC && events[0].value.music == RM64_PAPA_MUSIC_STOP);
            CHECK(events[1].type == RM64_PAPA_EVENT_DEMO_EXIT);
            CHECK(events[1].value.demonstration_exit_stage == update.demonstration_exit_stage);
            CHECK(events[2].type == RM64_PAPA_EVENT_MUSIC &&
                  events[2].value.music == RM64_PAPA_MUSIC_PLAY_TITLE_BGM);
            std::printf("stop,stage%u,song/title_bgm.mp3", events[1].value.demonstration_exit_stage);
        } else {
            CHECK(count == 0 && update.demonstration_exit_stage == 0);
        }
        rm64_papa_result result{};
        CHECK(rm64_papa_result_get(session, &result) == RM64_PAPA_NO_RESULT);
        std::putchar('\n');
    }
    CHECK(rm64_papa_step(session, &zero, nullptr, 0, &update) == RM64_PAPA_BAD_STATE);
    rm64_papa_destroy(session);
}

void normal_chart(const MdeChart& chart) {
    CHECK(chart.song_name == "zuixuanminzufeng");
    CHECK(chart.start_delay_seconds == 0.025f && chart.length_seconds == 116.976f);
    CHECK(chart.bpm == 127 && chart.tempo.empty());
    CHECK(chart.judgement_count == 375);
    CHECK(chart.notes.size() == 195 && chart.camera.size() == 202);
    const std::array<unsigned, 4> expected{177, 9, 7, 2};
    CHECK(count_types(chart) == expected);
    CHECK(chart.camera[1].tick_ms == 3804 && chart.camera[2].tick_ms == 4749);
    CHECK(chart.camera[2].size == 298.7f);
    for (std::size_t i = 0; i < 2; ++i) {
        const auto& note = chart.notes[i];
        CHECK(note.kind == MdeNoteKind::Hold && note.id == static_cast<int>(i));
        CHECK(note.tick_ms == 4749 && note.show_tick_ms == 3804 && note.grid == 240);
        CHECK(note.tail && note.tail->end_tick_ms == 8528 && note.tail->end_grid == 432);
        CHECK(note.tail->judgement_count == 49 && note.tail->head_follow == false);
        CHECK(note.tail->points.size() == 2);
        original_hold_release_positions(note);
    }
    CHECK(chart.notes[0].tail->points[1].x == 1800);
    CHECK(chart.notes[1].tail->points[1].x == -120);
    const auto slide = std::find_if(chart.notes.begin(), chart.notes.end(),
                                   [](const MdeNote& note) { return note.id == 35; });
    CHECK(slide != chart.notes.end() && slide->slide_direction == "Right" && !slide->tail);
    const auto long_slide = std::find_if(chart.notes.begin(), chart.notes.end(),
                                        [](const MdeNote& note) { return note.id == 143; });
    CHECK(long_slide != chart.notes.end() && long_slide->kind == MdeNoteKind::LongSlide);
    CHECK(long_slide->tail && long_slide->tail->circle && long_slide->tail->clockwise);
    CHECK(long_slide->tail->points.size() == 3 && !long_slide->tail->head_follow);
    original_projection(chart);
    original_camera_motion(chart);
    original_fixed_head_holds(chart);
    fixed_hold_round_contract(chart);
    tap_round_contract(chart);
    follow_hold_contract(chart, false);
    follow_hold_contract(chart, true);
    slide_round_contract(chart, false);
    whole_chart_timeout_contract(chart);
    tap_sequence_contract(chart);
    fixed_hold_score_replay(chart, false);
    session_real_chart(chart);
    demonstrate_chart(chart, true);
    demonstrate_chart(chart, true, true);
}

void tutorial_chart(const MdeChart& chart) {
    CHECK(chart.song_name == "xinshoujiaoxue");
    CHECK(chart.notes.size() == 14 && chart.judgement_count == 62);
    CHECK(chart.camera.empty() && chart.tempo.empty() && !chart.background_path);
    const std::array<unsigned, 4> expected{8, 2, 2, 2};
    CHECK(count_types(chart) == expected);
    demonstrate_chart(chart);
}

} // namespace

int main(int argc, char** argv) {
    const bool terminal_details = argc > 3 && std::string_view(argv[argc - 1]) == "--terminal-details";
    if (terminal_details) --argc;
    if (argc == 2 && std::string_view(argv[1]) == "--short-note-layout-trace") {
        short_note_layout_trace();
        return 0;
    }
    if (argc == 2 && std::string_view(argv[1]) == "--role-life-config-trace") {
        role_life_config_trace();
        return 0;
    }
    if (argc == 2 && std::string_view(argv[1]) == "--note-link-trace") {
        note_link_trace();
        return 0;
    }
    if (argc == 2 && std::string_view(argv[1]) == "--feedback-trace") {
        session_feedback_contract(true);
        return 0;
    }
    if (argc == 2 && std::string_view(argv[1]) == "--hit-fx-routing-trace") {
        hit_fx_routing_trace();
        return 0;
    }
    if (argc == 2 && std::string_view(argv[1]) == "--circle-path-trace") {
        circle_path_trace(false);
        return 0;
    }
    if (argc == 2 && std::string_view(argv[1]) == "--clip-path-trace") {
        circle_path_trace(true);
        return 0;
    }
    if (argc == 2 && std::string_view(argv[1]) == "--demonstration-touches") {
        demonstration_touch_contract(true);
        return 0;
    }
    if (argc == 2 && std::string_view(argv[1]) == "--demonstration-guides") {
        demonstration_touch_contract(false, true);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--demo-pointer-reuse-trace") {
        demo_pointer_reuse_contract(read_fixture(argv[2]), true);
        return 0;
    }
    if (argc == 2 && std::string_view(argv[1]) == "--session-playback-trace") {
        session_playback_contract(true);
        return 0;
    }
    if (argc == 2 && std::string_view(argv[1]) == "--role-revival-clock-trace") {
        role_revival_clock_contract(true);
        return 0;
    }
    if (argc == 2 && std::string_view(argv[1]) == "--slide-direction-trace") {
        slide_direction_trace();
        return 0;
    }
    if (argc == 2 && std::string_view(argv[1]) == "--judgement-item-trace") {
        judgement_item_trace();
        return 0;
    }
    if (argc == 2 && std::string_view(argv[1]) == "--hit-timing-trace") {
        hit_timing_trace();
        return 0;
    }
    if (argc == 2 && std::string_view(argv[1]) == "--active-queue-trace") {
        active_queue_trace();
        return 0;
    }
    if (argc == 2 && std::string_view(argv[1]) == "--item-effect-reply-trace") {
        session_abi_contract(AbiTrace::ItemEffectReply);
        return 0;
    }
    if (argc == 2 && std::string_view(argv[1]) == "--contact-markers-trace") {
        session_abi_contract(AbiTrace::ContactMarkers);
        return 0;
    }
    if (argc == 2 && std::string_view(argv[1]) == "--continue-sound-trace") {
        session_abi_contract(AbiTrace::ContinueSound);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--catalog-duration-trace") {
        catalog_duration_trace(fixture_bytes(argv[2]));
        return 0;
    }
    if (argc == 4 && (std::string_view(argv[1]) == "--stock-allcombo-sequence" ||
                      std::string_view(argv[1]) == "--single-auto-sequence")) {
        const bool single = std::string_view(argv[1]) == "--single-auto-sequence";
        const auto normal = fixture_bytes(argv[2]);
        const auto easy = fixture_bytes(argv[3]);
        session_abi_automatic_replay(normal, false, false, false, AutoReplayChart::Normal, true, 60, single);
        session_abi_automatic_replay(easy, false, false, false, AutoReplayChart::Easy, true, 61, single);
        session_abi_automatic_replay(normal, false, false, false, AutoReplayChart::Normal, true, 62, single);
        if (single) automatic_replay_window(normal);
        std::puts("PASS_PAPA_184_C_ABI_ROUND_SEQUENCE normal,easy,normal");
        return 0;
    }
    if (argc == 4 && std::string_view(argv[1]) == "--single-auto-allcombo-trace") {
        const auto difficulty = std::string_view(argv[2]);
        CHECK(difficulty == "normal" || difficulty == "easy" || difficulty == "hard");
        const auto chart = difficulty == "hard" ? AutoReplayChart::Hard :
                           difficulty == "easy" ? AutoReplayChart::Easy : AutoReplayChart::Normal;
        session_abi_automatic_replay(fixture_bytes(argv[3]), true, true, false, chart, true, 60, true);
        return 0;
    }
    if (argc == 5 && std::string_view(argv[1]) == "--catalog-auto-trace") {
        catalog_auto_trace(fixture_bytes(argv[4]), std::atoi(argv[2]), std::atoi(argv[3]), CatalogTrace::Default,
                           terminal_details);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--auto-cadence-trace") {
        catalog_auto_trace(fixture_bytes(argv[2]), 117, 1, CatalogTrace::RecordedCadence);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--auto-paused-rewind-trace") {
        catalog_auto_trace(fixture_bytes(argv[2]), 117, 1, CatalogTrace::PausedRewind);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--auto-paused-tempo-trace") {
        catalog_auto_trace(fixture_bytes(argv[2]), 117, 1, CatalogTrace::PausedTempoRewind);
        return 0;
    }
    if (argc == 5 && std::string_view(argv[1]) == "--auto-path-ranges-trace") {
        catalog_auto_trace(fixture_bytes(argv[4]), std::atoi(argv[2]), std::atoi(argv[3]), CatalogTrace::PathRanges);
        return 0;
    }
    if (argc == 4 && std::string_view(argv[1]) == "--android-lifecycle-trace") {
        const auto normal = fixture_bytes(argv[2]);
        android_lifecycle_trace(normal, RM64_PAPA_ORDINARY, "ordinary");
        android_lifecycle_trace(fixture_bytes(argv[3]), RM64_PAPA_DEMONSTRATION, "tutorial");
        android_lifecycle_trace(normal, RM64_PAPA_AUTO_REPLAY, "auto_replay");
        return 0;
    }
    if (argc == 4 && std::string_view(argv[1]) == "--long-note-layout-trace") {
        long_note_layout_trace(read_fixture(argv[2]), read_fixture(argv[3]));
        return 0;
    }
    if (argc == 2 && std::string_view(argv[1]) == "--long-note-frames-trace") {
        short_hold_path_contract(true);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--opening-offset-trace") {
        int offset = 0;
        CHECK(std::scanf("%d", &offset) == 1);
        opening_receiver_trace(fixture_bytes(argv[2]), offset);
        return 0;
    }
    CHECK(argc == 1 || argc == 3);
    if (argc == 3 && std::string_view(argv[1]) == "--opening-receiver-trace") {
        opening_receiver_trace(fixture_bytes(argv[2]));
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--paused-offset-trace") {
        paused_offset_trace(fixture_bytes(argv[2]), true);
        return 0;
    }
    if (argc == 3 && (std::string_view(argv[1]) == "--paused-actor-clock-trace" ||
                      std::string_view(argv[1]) == "--paused-slide-clock-trace")) {
        const auto test = std::string_view(argv[1]) == "--paused-slide-clock-trace" ?
            PausedActor::LongSlide : PausedActor::Hold;
        paused_actor_clock_trace(fixture_bytes(argv[2]), true, test);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--paused-moving-feedback-trace") {
        paused_actor_clock_trace(fixture_bytes(argv[2]), true, PausedActor::ReleasedHold);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--paused-camera-clock-trace") {
        paused_camera_clock_trace(fixture_bytes(argv[2]), true);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--single-auto-input-window") {
        automatic_replay_window(fixture_bytes(argv[2]), true);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--hud-ratio-trace") {
        session_abi_hud_trace(fixture_bytes(argv[2]));
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--mde-reader-summary") {
        const auto bytes = fixture_bytes(argv[2]);
        const auto chart = read_mde(bytes);
        rm64_papa_session* session = nullptr;
        const auto setup = device_replay_setup();
        const auto status = rm64_papa_create(&setup, bytes.data(), bytes.size(), &session);
        if (status != RM64_PAPA_OK) {
            CHECK(!session);
            std::fprintf(stderr, "rm64_papa_create status=%d\n", status);
            return 1;
        }
        rm64_papa_chart_info info{};
        CHECK(rm64_papa_chart_info_get(session, &info) == RM64_PAPA_OK);
        CHECK(info.note_count == chart.notes.size() && info.camera_key_count == chart.camera.size());
        rm64_papa_destroy(session);
        std::printf("%zu\t%zu\t%zu\t", chart.notes.size(), chart.tempo.size(), chart.camera.size());
        std::size_t points = 0;
        for (std::size_t i = 0; i < chart.notes.size(); ++i) {
            const auto& note = chart.notes[i];
            std::printf("%s%d", i == 0 ? "" : ",", note.id);
            if (note.tail) points += note.tail->points.size();
        }
        std::printf("\t%zu\n", points);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--mde-gameplay-fields") {
        const auto chart = read_fixture(argv[2]);
        const auto word = [](double value) { return float_word(static_cast<float>(value)); };
        std::printf("root\t%08x\t%08x\t%08x\t%08x\t%08x\t%d\n",
                    word(chart.length_seconds), word(chart.start_delay_seconds), word(chart.bpm),
                    word(chart.canvas_size.x), word(chart.canvas_size.y), chart.judgement_count);
        for (const auto& note : chart.notes) {
            std::printf("note\t%d\t%d\t%d\t%d\t%08x\t%08x\t%08x\t%08x\t%d\t%08x\t%d\t%d\t%08x\t%08x\t%d\t%d\n",
                        static_cast<int>(note.kind), note.id, note.tick_ms, note.show_tick_ms,
                        word(note.position.x), word(note.position.y),
                        word(note.start_position.x), word(note.start_position.y), note.draw_arrow,
                        word(note.arrow_rotation), note.draw_link, note.link_note_id,
                        word(note.link_position.x), word(note.link_position.y),
                        note.in_curve, note.same_position_previous_id);
            if (note.slide_direction) {
                const auto direction = std::find(mde_slide_directions.begin(), mde_slide_directions.end(),
                                                 *note.slide_direction) - mde_slide_directions.begin();
                std::printf("direction\t%d\t%d\n", note.id, static_cast<int>(direction));
            }
            if (!note.tail) continue;
            const auto& tail = *note.tail;
            // Direction contributes to path construction only with two circle controls.
            const PapaHoldPath path(note);
            std::printf("tail\t%d\t%d\t%d\t%08x\t%d\t%d\t%d\n", note.id,
                        tail.end_tick_ms, tail.judgement_count, word(path.length()), tail.circle,
                        tail.circle && tail.points.size() == 2 && tail.clockwise,
                        note.kind == MdeNoteKind::Hold && tail.head_follow == true);
            for (const auto& point : tail.points) {
                std::printf("point\t%d\t%08x\t%08x\n", note.id, word(point.x), word(point.y));
            }
        }
        for (const auto& key : chart.camera) {
            std::printf("camera\t%08x\t%08x\t%08x\t%08x\n", word(key.tick_ms),
                        word(key.position.x), word(key.position.y), word(key.size));
        }
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--mde-effective-fields") {
        const auto bytes = fixture_bytes(argv[2]);
        const auto chart = read_mde(bytes);
        rm64_papa_session* session = nullptr;
        const auto setup = device_replay_setup();
        CHECK(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session) == RM64_PAPA_OK);
        rm64_papa_chart_info info{};
        CHECK(rm64_papa_chart_info_get(session, &info) == RM64_PAPA_OK);
        CHECK(info.default_camera_size == papa_default_camera_size);
        CHECK(info.note_count == chart.notes.size());
        rm64_papa_destroy(session);
        std::printf("%08x\t%08x\t%08x\t%08x\t%08x\t%d\t%u\n",
                    float_word(static_cast<float>(chart.length_seconds)),
                    float_word(static_cast<float>(chart.start_delay_seconds)), float_word(static_cast<float>(chart.bpm)),
                    float_word(static_cast<float>(chart.canvas_size.x)), float_word(static_cast<float>(chart.canvas_size.y)),
                    chart.judgement_count, static_cast<unsigned>(chart.song_name.empty()));
        for (const auto& note : chart.notes) {
            const auto direction = note.slide_direction
                ? static_cast<int>(std::find(mde_slide_directions.begin(), mde_slide_directions.end(),
                                            *note.slide_direction) - mde_slide_directions.begin()) : -1;
            std::printf("%d\t%u\t%d\n", note.id, static_cast<unsigned>(note.draw_link), direction);
        }
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--mde-native-value-trace") {
        const auto bytes = fixture_bytes(argv[2]);
        rm64_papa_session* session = nullptr;
        const auto setup = device_replay_setup();
        const auto status = rm64_papa_create(&setup, bytes.data(), bytes.size(), &session);
        if (status != RM64_PAPA_OK) {
            std::fprintf(stderr, "MDE create status=%d\n", status);
            return 1;
        }
        rm64_papa_chart_info info{};
        CHECK(rm64_papa_chart_info_get(session, &info) == RM64_PAPA_OK);
        const auto chart = read_mde(bytes);
        const auto& hold = chart.notes.at(0);
        CHECK(hold.kind == MdeNoteKind::Hold && hold.tail);
        rm64_papa_camera_pose pose{};
        CHECK(rm64_papa_camera_at(session, hold.tick_ms, &pose) == RM64_PAPA_OK);
        std::printf("root\t%a\t%a\t%a\t%u\n", info.length_seconds, info.canvas_width,
                    info.canvas_height, info.judgement_count);
        std::printf("camera\t%a\t%a\t%a\n", pose.x, pose.y, pose.size);
        std::printf("hold\t%d\t%d\t%d\t%d\t%d\t%a\t%a\n", hold.id, hold.tick_ms, hold.show_tick_ms,
                    hold.tail->end_tick_ms, hold.tail->judgement_count, hold.position.x, hold.position.y);
        rm64_papa_destroy(session);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--demonstration-finish") {
        demonstration_exit_trace(fixture_bytes(argv[2]));
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--result-c-abi-trace") {
        session_abi_real_chart(fixture_bytes(argv[2]), true);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--hold-score-trace") {
        fixed_hold_score_replay(read_fixture(argv[2]), true);
        return 0;
    }
    if (argc == 3 && (std::string_view(argv[1]) == "--session-interruption-trace" ||
                      std::string_view(argv[1]) == "--session-interlocks-trace")) {
        const bool interlocks = std::string_view(argv[1]) == "--session-interlocks-trace";
        session_abi_interruptions(fixture_bytes(argv[2]), true, interlocks);
        return 0;
    }
    if (argc == 3 && (std::string_view(argv[1]) == "--session-device-pause-pair" ||
                      std::string_view(argv[1]) == "--session-device-pause-pair-trace" ||
                      std::string_view(argv[1]) == "--session-device-pause-pair-late-up-trace")) {
        const std::string_view mode(argv[1]);
        session_abi_device_pause_pair(fixture_bytes(argv[2]), mode != "--session-device-pause-pair",
                                      mode == "--session-device-pause-pair-late-up-trace");
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--session-device-view-cancel-pair") {
        session_abi_view_cancel_pair(fixture_bytes(argv[2]));
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--session-pause-at-pair-head") {
        session_abi_pause_at_pair_head(fixture_bytes(argv[2]));
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--ordinary-replay-trace") {
        session_abi_automatic_replay(fixture_bytes(argv[2]), true);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--ordinary-opening-trace") {
        session_abi_automatic_replay(fixture_bytes(argv[2]), true, true, true);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--ordinary-feedback-trace") {
        session_abi_automatic_replay(fixture_bytes(argv[2]), true, true);
        return 0;
    }
    if (argc == 3 && (std::string_view(argv[1]) == "--ordinary-allcombo-trace" ||
                      std::string_view(argv[1]) == "--easy-allcombo-trace")) {
        const auto chart = std::string_view(argv[1]) == "--easy-allcombo-trace"
            ? AutoReplayChart::Easy : AutoReplayChart::Normal;
        session_abi_automatic_replay(fixture_bytes(argv[2]), true, true, false, chart, true);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--easy-feedback-trace") {
        session_abi_automatic_replay(fixture_bytes(argv[2]), true, true, false, AutoReplayChart::Easy);
        return 0;
    }
    if (argc == 3 && (std::string_view(argv[1]) == "--hard-allcombo-trace" ||
                      std::string_view(argv[1]) == "--hard-projected-allcombo-trace")) {
        const auto chart = std::string_view(argv[1]) == "--hard-allcombo-trace"
            ? AutoReplayChart::Hard : AutoReplayChart::HardProjected;
        session_abi_automatic_replay(fixture_bytes(argv[2]), true, true, false, chart, true);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--hard-catalogue-rounds") {
        const auto bytes = fixture_bytes(argv[2]);
        mixed_long_note_retirement(bytes);
        session_abi_automatic_replay(bytes, false, false, false, AutoReplayChart::Hard, true);
        session_abi_automatic_replay(bytes, false, false, false, AutoReplayChart::HardProjected, true, 61, true);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--role-intro-trace") {
        role_intro_trace(fixture_bytes(argv[2]));
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--revive-fifo-trace") {
        revive_fifo_trace(fixture_bytes(argv[2]));
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--link-readmission-trace") {
        session_long_slide_link_readmission(fixture_bytes(argv[2]));
        return 0;
    }
    if (argc == 3 && (std::string_view(argv[1]) == "--session-slide-uv-trace" ||
                     std::string_view(argv[1]) == "--session-slide-uv-rewind-trace")) {
        session_slide_uv_trace(fixture_bytes(argv[2]), std::string_view(argv[1]) == "--session-slide-uv-rewind-trace");
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--ordinary-feedback-commands") {
        session_abi_replay_commands(fixture_bytes(argv[2]), ordinary_replay_setup, CommandTrace::Feedback,
                                    normal_184_stars, terminal_details);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--hard-feedback-commands") {
        auto setup = ordinary_replay_setup;
        setup.selected_song_seconds = 148;
        auto stars = normal_184_stars;
        stars.selected_chart_level = 7;
        session_abi_replay_commands(fixture_bytes(argv[2]), setup, CommandTrace::Feedback, stars);
        return 0;
    }
    if (argc == 3 && (std::string_view(argv[1]) == "--pair-failure-commands" ||
                      std::string_view(argv[1]) == "--pair-failure-held-commands")) {
        const int life = std::string_view(argv[1]) == "--pair-failure-held-commands" ? 950 : 1500;
        const rm64_papa_setup setup{60, RM64_PAPA_ORDINARY, 117, 0, {1002}, {life, 38, 950, 0, 0}};
        session_abi_replay_commands(fixture_bytes(argv[2]), setup, CommandTrace::Feedback);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--ordinary-swipe-commands") {
        session_abi_replay_commands(fixture_bytes(argv[2]), ordinary_replay_setup, CommandTrace::Swipes);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--dream-feedback-commands") {
        session_abi_replay_commands(fixture_bytes(argv[2]), dream_replay_setup, CommandTrace::Feedback,
                                    normal_184_stars, terminal_details);
        return 0;
    }
    if (argc == 3 && (std::string_view(argv[1]) == "--device-feedback-commands" ||
                      std::string_view(argv[1]) == "--device-split-input-commands")) {
        const auto trace = std::string_view(argv[1]) == "--device-split-input-commands"
            ? CommandTrace::SplitInputFeedback : CommandTrace::Feedback;
        session_abi_replay_commands(fixture_bytes(argv[2]), device_replay_setup(), trace, normal_184_stars,
                                    terminal_details);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--device-view-feedback-commands") {
        session_abi_replay_commands(fixture_bytes(argv[2]), device_replay_setup(), CommandTrace::ViewFeedback);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--device-captured-frame-commands") {
        session_abi_replay_commands(fixture_bytes(argv[2]), device_replay_setup(), CommandTrace::CapturedFrames,
                                    normal_184_stars, terminal_details);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--device-no-role-feedback-commands") {
        auto setup = device_replay_setup();
        setup.role = {};
        CHECK(rm64_papa_setup_role_life(&setup, 0, 0, 0) == RM64_PAPA_OK);
        session_abi_replay_commands(fixture_bytes(argv[2]), setup, CommandTrace::Feedback, normal_184_stars,
                                    terminal_details);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--timed-role-commands") {
        session_abi_replay_commands(fixture_bytes(argv[2]), device_replay_setup(), CommandTrace::TimedRole);
        return 0;
    }
    if (argc == 3 && (std::string_view(argv[1]) == "--device-view-chart-commands" ||
                      std::string_view(argv[1]) == "--device-filtered-view-chart-commands")) {
        const auto trace = std::string_view(argv[1]) == "--device-view-chart-commands"
            ? CommandTrace::ViewChart : CommandTrace::FilteredViewChart;
        session_abi_replay_commands(fixture_bytes(argv[2]), device_replay_setup(), trace);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--dream-filtered-view-chart-commands") {
        session_abi_replay_commands(fixture_bytes(argv[2]), dream_replay_setup,
                                    CommandTrace::FilteredViewChartRoleNotices);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--ordinary-replay-commands") {
        session_abi_replay_commands(fixture_bytes(argv[2]), ordinary_replay_setup);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--ordinary-item-commands") {
        session_abi_replay_commands(fixture_bytes(argv[2]), ordinary_replay_setup, CommandTrace::Items);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--dream-replay-commands") {
        session_abi_replay_commands(fixture_bytes(argv[2]), dream_replay_setup);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--dream-role-notices-commands") {
        session_abi_replay_commands(fixture_bytes(argv[2]), dream_replay_setup, CommandTrace::RoleNoticesAndCharges);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--ordinary-role-charges-commands") {
        session_abi_replay_commands(fixture_bytes(argv[2]), ordinary_replay_setup, CommandTrace::RoleCharges);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--device-replay-commands") {
        session_abi_replay_commands(fixture_bytes(argv[2]), device_replay_setup());
        return 0;
    }
    if (argc == 3 && (std::string_view(argv[1]) == "--hold-native-trace" ||
                      std::string_view(argv[1]) == "--hold-sound-native-trace" ||
                      std::string_view(argv[1]) == "--hold-ownership-native-trace" ||
                      std::string_view(argv[1]) == "--follow-native-trace" ||
                      std::string_view(argv[1]) == "--follow-ownership-native-trace")) {
        const std::string_view mode(argv[1]);
        const bool follow = mode == "--follow-native-trace" || mode == "--follow-ownership-native-trace";
        const bool ownership = mode == "--hold-ownership-native-trace" || mode == "--follow-ownership-native-trace";
        hold_native_trace(read_fixture(argv[2]), follow,
                          mode == "--hold-ownership-native-trace" || mode == "--hold-sound-native-trace", ownership);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--hold-path-trace") {
        follow_hold_pose_trace(read_fixture(argv[2]), false);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--chart-path-geometry-trace") {
        chart_path_geometry_trace(read_fixture(argv[2]));
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--chart-draw-ranges-trace") {
        chart_path_geometry_trace(read_fixture(argv[2]), true);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--chart-ribbon-trace") {
        chart_ribbon_trace(read_fixture(argv[2]));
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--chart-markers-trace") {
        chart_ribbon_trace(read_fixture(argv[2]), true);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--note-pose-trace") {
        note_pose_trace(read_fixture(argv[2]));
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--same-position-trace") {
        same_position_trace(read_fixture(argv[2]));
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--background-timeline-trace") {
        background_timeline_trace(read_fixture(argv[2]));
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--native-timeline-trace") {
        native_timeline_trace(read_fixture(argv[2]));
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--long-slide-path-trace") {
        follow_hold_pose_trace(read_fixture(argv[2]), true);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--slide-trace") {
        slide_round_contract(read_fixture(argv[2]), true);
        return 0;
    }
    if (argc == 3 && std::string_view(argv[1]) == "--session-score-trace") {
        session_real_chart(read_fixture(argv[2]), true);
        return 0;
    }
    reader_contract();
    hold_release_contract();
    fixed_head_geometry_contract();
    same_position_cue_contract();
    note_link_lifecycle_contract();
    short_hold_path_contract();
    note_sound_ids_contract();
    slide_direction_contract();
    live_score_contract();
    result_ledger_contract();
    result_star_contract();
    session_feedback_contract();
    session_stage_gate_contract();
    session_playback_contract();
    role_revival_clock_contract();
    role_life_config_contract();
    demonstration_touch_contract();
    demonstration_coordinate_contract();
    session_abi_contract();
    session_paid_revival_contract();
    session_runtime_miss_immunity_contract();
    if (argc == 3) {
        const auto normal = fixture_bytes(argv[1]);
        const auto chart = read_mde(normal);
        normal_chart(chart);
        demo_pointer_reuse_contract(chart);
        session_abi_interruptions(normal, false);
        session_abi_device_pause_pair(normal);
        paused_offset_trace(normal, false);
        paused_actor_clock_trace(normal, false);
        paused_actor_clock_trace(normal, false, PausedActor::LongSlide);
        paused_actor_clock_trace(normal, false, PausedActor::ReleasedHold);
        paused_camera_clock_trace(normal, false);
        rewound_pair_admission_contract(normal);
        rewound_pending_pair_contract(normal);
        rewound_retired_pair_contract(normal);
        session_abi_real_chart(normal);
        session_abi_automatic_replay(normal);
        tutorial_chart(read_fixture(argv[2]));
        std::puts("PASS_PAPA_MDE_184_NORMAL_AND_TUTORIAL");
    }
}
