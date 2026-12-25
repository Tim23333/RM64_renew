#include <jni.h>
#include <android/log.h>
#include <rm64/papa_session_abi.h>

#include <algorithm>
#include <array>
#include <cmath>
#include <locale>
#include <memory>
#include <sstream>
#include <stdexcept>
#include <vector>

namespace {
rm64_papa_session* session = nullptr;
rm64_papa_touch_slots slots{};
rm64_papa_touch_dispatch dispatch{};
uint64_t sequence = 0;
uint64_t frame_number = 0;
bool trace_opening = false;
int32_t life_capacity = 0;

void checked(int rc) {
    if (rc != RM64_PAPA_OK) throw std::runtime_error("PaPa ABI status " + std::to_string(rc));
}

void configure_selected_role(rm64_papa_setup& setup, uint32_t role,
                             const std::array<jint, 21>& properties) {
    setup.role.id = role;
    setup.role.timing_property_1 = properties[1];
    setup.role.miss_protection_8 = properties[8];
    setup.role.great_upgrade_9 = properties[9];
    setup.role.long_fill_10 = properties[10];
    setup.role.tail_fill_13 = properties[13];
    setup.role.revive_cooldown_seconds_16 = properties[16];
    setup.role.grade_protection_17 = properties[17];
    // The PaPa core applies the personal APK's 1012 and 1017 hooks.
    setup.role.dream_protection_19 = properties[19];
    setup.role.dream_long_fill_20 = properties[20];
    checked(rm64_papa_setup_role_life(&setup, properties[2], properties[4], properties[5]));
}

std::vector<jint> integers(JNIEnv* env, jintArray input) {
    std::vector<jint> values(env->GetArrayLength(input));
    if (!values.empty()) env->GetIntArrayRegion(input, 0, values.size(), values.data());
    return values;
}

std::vector<rm64_papa_input> edges(const std::vector<jint>& packets) {
    std::vector<rm64_papa_input> result;
    for (size_t i = 0; i < packets.size();) {
        const auto action = packets.at(i++);
        const auto width = packets.at(i++);
        const auto height = packets.at(i++);
        const auto count = packets.at(i++);
        std::vector<rm64_papa_view_pointer> pointers;
        for (int p = 0; p < count; ++p) {
            pointers.push_back({packets.at(i), packets.at(i + 1), packets.at(i + 2)});
            i += 3;
        }
        std::vector<rm64_papa_input> routed(pointers.size());
        uint32_t written = 0;
        checked(rm64_papa_touch_slots_route_motion_event(&slots, action, pointers.data(),
            pointers.size(), width, height, routed.data(), routed.size(), &written));
        for (uint32_t e = 0; e < written; ++e) {
            uint32_t emitted = 0;
            checked(rm64_papa_touch_dispatch_filter(&dispatch, &routed[e], &emitted));
            if (emitted) result.push_back(routed[e]);
        }
    }
    return result;
}

void log_inputs(const std::vector<rm64_papa_input>& input, const rm64_papa_snapshot_data& s) {
    for (const auto& e : input) {
        __android_log_print(ANDROID_LOG_INFO, "RM64Papa",
            "RM64_PAPA_INPUT round=%llu stage=%d action=%u slot=%u x=%d y=%d",
            static_cast<unsigned long long>(s.round_id), s.stage_clock_ms, e.action, e.id, e.x, e.y);
    }
}

void append_events(std::ostringstream& out, uint64_t round) {
    out << ",\"events\":[";
    bool first = true;
    std::array<rm64_papa_event, 32> events;
    uint32_t n = 0;
    do {
        checked(rm64_papa_read_events(session, sequence, events.data(), events.size(), &n));
        for (uint32_t i = 0; i < n; ++i) {
            const auto& event = events[i];
            sequence = event.sequence;
            double a = 0;
            int b = 0;
            int c = 0;
            switch (event.type) {
            case RM64_PAPA_EVENT_MUSIC: a = event.value.music; break;
            case RM64_PAPA_EVENT_MUSIC_VOLUME: a = event.value.background_volume; break;
            case RM64_PAPA_EVENT_NOTE_SOUND:
                a = event.value.note_sound.action;
                b = event.value.note_sound.note_id;
                c = event.value.note_sound.sound_id;
                break;
            case RM64_PAPA_EVENT_STAGE_SOUND: a = event.value.stage_sound.sound_id; break;
            case RM64_PAPA_EVENT_NO_MISS_NOTICE: a = event.value.no_miss_notice; break;
            case RM64_PAPA_EVENT_RESULT_STAGE: a = event.value.result_stage; break;
            case RM64_PAPA_EVENT_DEMO_TOUCH: a = event.value.demonstration.touch.action; break;
            case RM64_PAPA_EVENT_JUDGEMENT: {
                const auto& j = event.value.judgement;
                __android_log_print(ANDROID_LOG_INFO, "RM64Papa",
                    "RM64_PAPA_JUDGE round=%llu seq=%llu stage=%d note=%d segment=%d kind=%u contact=%d raw=%d candidate=%d grade=%d score=%d life=%d",
                    static_cast<unsigned long long>(round), static_cast<unsigned long long>(sequence),
                    j.stage_clock_ms, j.note_id, j.segment, j.kind,
                    j.has_contact ? static_cast<int>(j.contact_id) : -1,
                    j.raw_grade, j.candidate_grade, j.adjusted_grade, j.score, j.life);
                continue;
            }
            default: break;
            }
            if (!first) out << ',';
            first = false;
            out << '[' << event.type << ',' << a << ',' << b << ',' << c << ']';
        }
    } while (n == events.size());
    out << ']';
}

void append_feedback(std::ostringstream& out, bool updated) {
    rm64_papa_feedback_batch feedback{};
    if (updated) checked(rm64_papa_feedback_get(session, &feedback));
    out << ",\"feedback\":[";
    for (uint32_t i = 0; i < feedback.count; ++i) {
        if (i != 0) out << ',';
        const auto& row = feedback.rows[i];
        out << "{\"ordinal\":" << i << ",\"noteId\":" << row.note_id
            << ",\"x\":" << row.x << ",\"y\":" << row.y << ",\"raw\":" << row.raw_grade
            << ",\"grade\":" << row.adjusted_grade << ",\"contact\":";
        if (row.has_contact) out << row.contact_id;
        else out << "null";
        out << ",\"comboBefore\":" << row.combo_before << ",\"hit\":";
        rm64_papa_hit_fx fx{};
        checked(rm64_papa_hit_fx_get(session, i, &fx));
        if (fx.resource_uid == 0) out << "null";
        else out << "{\"uid\":" << fx.resource_uid << ",\"scale\":" << fx.scale
            << ",\"rotation\":" << fx.rotation_degrees << ",\"repeatAfterMs\":" << fx.repeat_after_ms << '}';
        out << '}';
    }
    out << ']';
}

std::string packet(const rm64_papa_frame_output& f) {
    rm64_papa_snapshot_data s{};
    checked(rm64_papa_snapshot(session, &s));
    rm64_papa_hud hud{};
    checked(rm64_papa_hud_get(session, &hud));
    int32_t star_points = 0;
    checked(rm64_papa_hud_star_points_get(session, &star_points));
    int32_t offset_ms = 0;
    checked(rm64_papa_saved_offset_get(session, &offset_ms));
    std::ostringstream out;
    out.imbue(std::locale::classic());
    out << "{\"round\":\"" << s.round_id << "\",\"stage\":" << s.stage_clock_ms
        << ",\"phase\":" << s.phase << ",\"score\":" << s.score << ",\"life\":" << s.life
        << ",\"combo\":" << s.combo << ",\"stars\":" << s.stars << ",\"countdown\":" << f.countdown_picture
        << ",\"withdraw\":" << f.withdraw_countdown << ",\"updated\":" << f.gameplay_updated
        << ",\"offsetMs\":" << offset_ms;
    out << ",\"hud\":{\"life\":" << hud.life << ",\"capacity\":" << life_capacity
        << ",\"score\":" << hud.score << ",\"stars\":" << hud.stars << ",\"starPoints\":" << star_points;
    if (hud.has_progress) out << ",\"progress\":" << hud.progress;
    out << '}';
    append_events(out, s.round_id);
    append_feedback(out, f.gameplay_updated != 0);
    if (s.phase == RM64_PAPA_PHASE_FINISHED) {
        rm64_papa_result r{};
        checked(rm64_papa_result_get(session, &r));
        rm64_papa_role_feedback role{};
        checked(rm64_papa_role_feedback_get(session, &role));
        out << ",\"result\":{\"outcome\":" << r.outcome << ",\"recordScore\":" << r.record_score
            << ",\"score\":" << r.finalized_score << ",\"amazing\":" << r.terminal.amazing
            << ",\"perfect\":" << r.terminal.perfect << ",\"great\":" << r.terminal.great
            << ",\"miss\":" << r.terminal.miss << ",\"maxCombo\":" << r.terminal.max_combo
            << ",\"stars\":" << r.terminal.stars << ",\"hitPercent\":"
            << (std::isfinite(r.chart_hit_ratio) ? static_cast<int>(r.chart_hit_ratio * 100.f) : 0)
            << ",\"perfectAdded\":" << role.perfect_added << ",\"missReduced\":" << role.miss_reduced
            << ",\"summary\":" << r.has_natural_summary << '}';
    }
    out << '}';
    return out.str();
}

void append_sprite(std::ostringstream& out, rm64_papa_sprite_frame frame, rm64_papa_sprite_placement place,
                   uint32_t alpha, float rotation, rm64_papa_sprite_placement pivot) {
    out << "{\"mode\":" << frame.mode << ",\"frame\":" << frame.frame
        << ",\"x\":" << place.x << ",\"y\":" << place.y << ",\"scale\":" << place.scale
        << ",\"alpha\":" << alpha << ",\"rotation\":" << rotation
        << ",\"pivotX\":" << pivot.x << ",\"pivotY\":" << pivot.y << '}';
}

enum class Mesh { Body, SlideOverlay, HoldMarkers };

void append_mesh(std::ostringstream& out, const rm64_papa_note_pose& note, rm64_papa_sprite_frame frame,
                 rm64_papa_sprite_placement place, rm64_papa_vertex_range range, int64_t available, Mesh mesh) {
    out << "{\"mode\":" << frame.mode << ",\"frame\":" << frame.frame
        << ",\"first\":" << range.first << ",\"count\":" << range.count << ",\"vertices\":[";
    if (range.first >= 0 && range.first < available && range.count > 0) {
        std::vector<rm64_papa_ribbon_vertex> vertices(static_cast<size_t>(std::min(range.count, available - range.first)));
        uint32_t written = 0;
        const auto first = static_cast<uint32_t>(range.first);
        const auto count = static_cast<uint32_t>(vertices.size());
        switch (mesh) {
        case Mesh::Body:
            checked(rm64_papa_read_ribbon(session, note.id, first, vertices.data(), count, &written));
            break;
        case Mesh::SlideOverlay:
            checked(rm64_papa_read_slide_overlay(session, note.id, first, vertices.data(), count, &written));
            break;
        case Mesh::HoldMarkers:
            checked(rm64_papa_read_hold_markers(session, note.id, first, vertices.data(), count, &written, nullptr));
            break;
        }
        for (uint32_t i = 0; i < written; ++i) {
            const auto& v = vertices[i];
            if (i != 0) out << ',';
            // Core ribbon and marker vertices already use screen-down local Y.
            out << place.x + v.x * place.scale << ',' << place.y + v.y * place.scale << ',' << v.u << ',' << v.v;
        }
    }
    out << "]}";
}

std::string presentation_packet() {
    rm64_papa_snapshot_data state{};
    rm64_papa_pose_data pose{};
    checked(rm64_papa_snapshot(session, &state));
    checked(rm64_papa_pose_snapshot(session, &pose));
    std::vector<rm64_papa_note_pose> notes(pose.active_note_count);
    std::vector<rm64_papa_note_overlays> overlays(pose.active_note_count);
    uint32_t count = 0, overlay_count = 0;
    checked(rm64_papa_read_notes(session, 0, notes.data(), notes.size(), &count));
    checked(rm64_papa_read_note_overlays(session, 0, overlays.data(), overlays.size(), &overlay_count));
    std::ostringstream out;
    out.imbue(std::locale::classic());
    out << "{\"round\":\"" << state.round_id << "\",\"stage\":" << state.stage_clock_ms << ",\"notes\":[";
    bool first = true;
    for (uint32_t i = 0; i < count; ++i) {
        const auto& note = notes[i];
        const auto& overlay = overlays[i];
        if (note.draw_factor == 0 && !overlay.has_link) continue;
        if (!first) out << ',';
        first = false;
        out << "{\"id\":" << note.id << ",\"kind\":" << note.kind << ",\"state\":" << note.state;
        if (note.path_sample_count) {
            rm64_papa_long_note_layout layout{};
            rm64_papa_long_note_frames frames{};
            rm64_papa_path_draw_ranges ranges{};
            checked(rm64_papa_long_note_layout_at(session, i, &layout));
            checked(rm64_papa_long_note_frames_at(session, i, &frames));
            checked(rm64_papa_path_draw_ranges_at(session, i, &ranges));
            out << ",\"head\":";
            append_sprite(out, frames.head, layout.head, layout.head_alpha, 0, layout.head);
            out << ",\"outer\":";
            append_sprite(out, frames.outer_marker, layout.outer_marker, layout.head_alpha, 0, layout.outer_marker);
            out << ",\"body\":";
            const auto body_vertices = (static_cast<int64_t>(note.path_sample_count) - 1) * 6;
            append_mesh(out, note, frames.body, layout.body, ranges.body, body_vertices, Mesh::Body);
            out << ",\"secondary\":";
            append_mesh(out, note, frames.secondary, layout.body, ranges.secondary, ranges.secondary_generated_vertices,
                        note.kind == RM64_PAPA_POSE_LONG_SLIDE ? Mesh::SlideOverlay : Mesh::HoldMarkers);
        } else {
            rm64_papa_short_note_layout layout{};
            checked(rm64_papa_short_note_layout_at(session, i, &layout));
            out << ",\"head\":";
            append_sprite(out, layout.head_frame, layout.head, layout.alpha, layout.rotation_degrees, layout.head);
            out << ",\"approach\":";
            append_sprite(out, layout.approach_frame, layout.approach, layout.alpha, layout.rotation_degrees, layout.head);
            if (layout.arrow_visible) {
                out << ",\"arrow\":";
                append_sprite(out, layout.arrow_frame, layout.chart_arrow, layout.alpha, layout.arrow_rotation_degrees, layout.head);
            }
        }
        if (overlay.has_link) {
            out << ",\"link\":{\"alpha\":" << overlay.link_alpha << ",\"x\":" << overlay.link_anchor_x
                << ",\"y\":" << overlay.link_anchor_y << ",\"scale\":" << overlay.link_scale << ",\"vertices\":[";
            for (uint32_t v = 0; v < RM64_PAPA_NOTE_LINK_VERTEX_COUNT; ++v) {
                if (v != 0) out << ',';
                out << overlay.link_offsets[v].x << ',' << overlay.link_offsets[v].y;
            }
            out << "]}";
        }
        out << '}';
    }
    out << "]}";
    return out.str();
}

void close() {
    rm64_papa_destroy(session);
    session = nullptr;
}

template <class Action>
jstring call(JNIEnv* env, Action action) {
    try {
        return env->NewStringUTF(action().c_str());
    } catch (const std::exception& error) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
        return nullptr;
    }
}
} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_cocos_game_Rm64Papa_inspectNative(JNIEnv* env, jclass, jbyteArray chart) {
    return call(env, [&] {
        std::vector<jbyte> bytes(env->GetArrayLength(chart));
        env->GetByteArrayRegion(chart, 0, bytes.size(), bytes.data());
        rm64_papa_setup setup{};
        // The read-only probe has no catalog selection yet. This mode obtains length from the MDE.
        setup.mode = RM64_PAPA_DEMONSTRATION;
        checked(rm64_papa_setup_role_life(&setup, 0, 0, 0));
        rm64_papa_session* inspected = nullptr;
        checked(rm64_papa_create(&setup, bytes.data(), bytes.size(), &inspected));
        std::unique_ptr<rm64_papa_session, decltype(&rm64_papa_destroy)> owner(inspected, rm64_papa_destroy);
        rm64_papa_chart_info info{};
        checked(rm64_papa_chart_info_get(owner.get(), &info));
        return "{\"seconds\":" + std::to_string(static_cast<int>(std::ceil(info.length_seconds))) +
            ",\"notes\":" + std::to_string(info.note_count) +
            ",\"judgements\":" + std::to_string(info.judgement_count) + "}";
    });
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_cocos_game_Rm64Papa_startNative(JNIEnv* env, jclass, jbyteArray chart, jlong round,
                                      jboolean automatic, jint seconds, jint difficulty,
                                      jint rating, jint role, jint level, jintArray role_properties,
                                      jint offset) {
    return call(env, [&] {
        close();
        sequence = 0;
        frame_number = 0;
        trace_opening = !automatic;
        dispatch = {};
        checked(rm64_papa_touch_slots_init(&slots));
        std::vector<jbyte> bytes(env->GetArrayLength(chart));
        env->GetByteArrayRegion(chart, 0, bytes.size(), bytes.data());
        rm64_papa_setup setup{};
        setup.round_id = static_cast<uint64_t>(round);
        setup.mode = automatic ? RM64_PAPA_AUTO_REPLAY : RM64_PAPA_ORDINARY;
        setup.selected_song_seconds = seconds;
        setup.saved_offset_ms = offset;
        if (automatic) {
            setup.role.id = 1004;
            setup.role.timing_property_1 = 100;
            checked(rm64_papa_setup_role_life(&setup, 150, 60, 0));
        } else {
            std::array<jint, 21> properties{};
            if (env->GetArrayLength(role_properties) != static_cast<jsize>(properties.size())) {
                throw std::invalid_argument("Invalid PaPa role property table size");
            }
            env->GetIntArrayRegion(role_properties, 0, properties.size(), properties.data());
            configure_selected_role(setup, static_cast<uint32_t>(role), properties);
        }
        checked(rm64_papa_create(&setup, bytes.data(), bytes.size(), &session));
        life_capacity = setup.life.life_capacity;
        const rm64_papa_star_setup stars{rating, 3, 72, 18};
        checked(rm64_papa_configure_stars(session, &stars));
        checked(rm64_papa_control(session, RM64_PAPA_ENTER));
        rm64_papa_chart_info info{};
        checked(rm64_papa_chart_info_get(session, &info));
        __android_log_print(ANDROID_LOG_INFO, "RM64Papa",
            "RM64_PAPA_CONFIG abi=%u round=%lld auto=%d role=%u mode=1 keys=0 difficulty=%d seconds=%d notes=%u judgements=%u roleLevel=%d",
            rm64_papa_get_abi_version(), static_cast<long long>(round), automatic, setup.role.id,
            difficulty, seconds, info.note_count, info.judgement_count, level);
        return packet({-1, 0, 0, 0, 0});
    });
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_cocos_game_Rm64Papa_stepNative(JNIEnv* env, jclass, jint ms, jint gates, jintArray input) {
    return call(env, [&] {
        auto events = edges(integers(env, input));
        rm64_papa_snapshot_data before{};
        checked(rm64_papa_snapshot(session, &before));
        rm64_papa_timeline timeline{};
        const bool trace = trace_opening && before.stage_clock_ms < 9500;
        if (trace) checked(rm64_papa_timeline_get(session, &timeline));
        log_inputs(events, before);
        rm64_papa_frame_output out{};
        checked(rm64_papa_step_chart(session, ms, gates, events.data(), events.size(), &out));
        ++frame_number;
        if (trace) {
            rm64_papa_snapshot_data after{};
            checked(rm64_papa_snapshot(session, &after));
            __android_log_print(ANDROID_LOG_INFO, "RM64Papa",
                "RM64_PAPA_FRAME frame=%llu before=%d delta=%d gates=%d after=%d updated=%u ignored=%u camera=%.17g,%.17g,%.17g inputs=%zu",
                static_cast<unsigned long long>(frame_number), before.stage_clock_ms, ms, gates,
                after.stage_clock_ms, out.gameplay_updated, out.ignored_inputs,
                timeline.camera.x, timeline.camera.y, timeline.camera.size, events.size());
        }
        if (before.stage_clock_ms == 120 && out.gameplay_updated) {
            __android_log_print(ANDROID_LOG_INFO, "RM64Papa", "RM64_PAPA_FIRST_PLAY stage=120 delta=%d", ms);
        }
        return packet(out);
    });
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_cocos_game_Rm64Papa_dispatchNative(JNIEnv* env, jclass, jintArray input) {
    return call(env, [&] {
        const auto events = edges(integers(env, input));
        rm64_papa_snapshot_data before{};
        checked(rm64_papa_snapshot(session, &before));
        log_inputs(events, before);
        uint32_t ignored = 0;
        checked(rm64_papa_dispatch_inputs(session, events.data(), events.size(), &ignored));
        return packet({-1, 0, 0, ignored, 0});
    });
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_cocos_game_Rm64Papa_controlNative(JNIEnv* env, jclass, jint action) {
    return call(env, [&] {
        checked(rm64_papa_control(session, action));
        return packet({-1, 0, 0, 0, 0});
    });
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_cocos_game_Rm64Papa_adjustPausedOffsetNative(JNIEnv* env, jclass owner, jint delta_ms) {
    struct OffsetSave {
        JNIEnv* env;
        jclass owner;
        jmethodID method;
    } save{env, owner, env->GetStaticMethodID(owner, "savePausedOffset", "(I)V")};
    if (env->ExceptionCheck()) return nullptr;
    const auto persist = [](void* context, int32_t proposed) -> int32_t {
        const auto& target = *static_cast<OffsetSave*>(context);
        target.env->CallStaticVoidMethod(target.owner, target.method, static_cast<jint>(proposed));
        return !target.env->ExceptionCheck();
    };
    const auto rc = rm64_papa_adjust_paused_offset(session, delta_ms, persist, &save);
    if (env->ExceptionCheck()) return nullptr;
    return call(env, [&] {
        checked(rc);
        return packet({-1, 0, 0, 0, 0});
    });
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_cocos_game_Rm64Papa_presentationNative(JNIEnv* env, jclass) {
    return call(env, presentation_packet);
}

extern "C" JNIEXPORT void JNICALL
Java_com_cocos_game_Rm64Papa_closeNative(JNIEnv*, jclass) {
    close();
}
