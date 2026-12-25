#include <jni.h>
#include <rm64/classic/role.h>
#include <rm64/classic_session_abi.h>

#include <algorithm>
#include <array>
#include <cstdio>
#include <locale>
#include <memory>
#include <mutex>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

// Packet contract (ABI enum values are passed through unchanged):
// roundId is a decimal STRING, preserving all positive Java long identities in JS.
// generation, times, counters, status and other enum fields are JSON numbers.
// rate is the playback multiplier (ABI numerator / 2); normal play is 1.
// notes: [id, chartUs, holdDurationUs, kind, chain, lane, slideTarget, state,
//         originalFlag, previousId, nextId, hiddenAfterHoldCompletion, hiddenAfterTapHit, hiddenByFold, grayNote].
// Absent chain links are -1.
// Stock window: [judgeUs - 300000, judgeUs + 2200000]. Custom travel can extend it.
// a Hold whose body crosses the window is retained. IDs are core IDs, never
// renumbered to match this view. Each tuple contains the current core state.
// holdEffects: [noteId, lane, startedUs], at most one active working Hold per lane.
// highlightLanes: accepted chain lanes plus physical lanes for other contacts.
// foldKeyLanes: static green keys for accepted nonterminal folds.
// events: [sequence, chartUs, noteId, phase, rawGrade, secondaryGrade, finalGrade,
//          rawDistanceMs, lane, contactId, segment, flags, carrierFlag,
//          sourceStampUs, sourceOrdinal, consumedSkills, hitLane]. Absent contact/source fields are -1;
// flags remain authoritative (a real source timestamp can be zero).
// events are drained through the C cursor, committed only after NewStringUTF
// succeeds. Snapshot command 0 drains events but never advances the timeline.
// result is null until frozen, then contains final score/grades plus base/final
// stats. Top-level stats remain the live core stats (before terminal adjustment).
// Commands 5..8 use the last advanced core time, as specified by ABI 3. Call 2
// with an empty batch first if the host needs to settle time before that action.
// Null/null arrays mean no input; otherwise both arrays must be present, with
// edges.length == stamps.length * 3. Only command 2 accepts nonempty arrays.
// prepare never replaces an existing handle, even for the same roundId. The
// owner must explicitly close it. close also validates identity; duplicate or
// stale close throws, so a delayed cleanup cannot destroy a later round.

namespace {
using Session = std::unique_ptr<rm64_classic_session, decltype(&rm64_classic_close)>;
std::mutex round_mutex;
Session session(nullptr, rm64_classic_close);
uint64_t event_cursor = 0;
jint custom_travel_us = 0;

class NativeError final : public std::runtime_error {
public:
    bool argument;
    NativeError(const std::string& message, bool is_argument)
        : std::runtime_error(message), argument(is_argument) {}
};

[[noreturn]] void fail(const char* operation, rm64_classic_status code,
                       jlong requested, uint32_t imd_error = 0, uint64_t offset = 0) {
    rm64_classic_snapshot current{};
    if (session) (void)rm64_classic_get_snapshot(session.get(), &current);
    std::ostringstream message;
    message.imbue(std::locale::classic());
    message << "Classic " << operation << ": code=" << code
            << " requestedRoundId=" << requested << " currentRoundId=" << current.context.round_id
            << " generation=" << current.context.timeline_generation << " phase=" << current.phase
            << " hostUs=" << current.host_us << " chartUs=" << current.chart_us
            << " imdError=" << imd_error << " imdOffset=" << offset;
    throw NativeError(message.str(), code == RM64_CLASSIC_INVALID_ARGUMENT ||
        code == RM64_CLASSIC_INVALID_IMD || code == RM64_CLASSIC_UNSUPPORTED_CHART);
}

void checked(const char* operation, rm64_classic_status code, jlong round) {
    if (code != RM64_CLASSIC_OK) fail(operation, code, round);
}

rm64_classic_snapshot current(jlong round) {
    if (round <= 0) fail("roundId must be positive", RM64_CLASSIC_INVALID_ARGUMENT, round);
    if (!session) fail("no active session", RM64_CLASSIC_INVALID_STATE, round);
    rm64_classic_snapshot value{};
    checked("snapshot", rm64_classic_get_snapshot(session.get(), &value), round);
    if (value.context.round_id != static_cast<uint64_t>(round))
        fail("round identity mismatch", RM64_CLASSIC_STALE_CONTEXT, round);
    return value;
}

void grades(std::ostream& out, const uint32_t (&values)[6]) {
    out << '[';
    for (unsigned i = 0; i < 6; ++i) {
        if (i) out << ',';
        out << values[i];
    }
    out << ']';
}

void stats(std::ostream& out, const rm64_classic_stats& s) {
    out << "{\"score\":" << s.score << ",\"life\":" << s.life << ",\"quota\":" << s.quota
        << ",\"maximum\":" << s.maximum_score << ",\"maxCombo\":" << s.max_combo
        << ",\"combo\":" << s.combo << ",\"maxLife\":" << s.max_life << ",\"grades\":";
    grades(out, s.grades);
    out << '}';
}

void result_stats(std::ostream& out, const rm64_classic_result_stats& r) {
    out << "{\"stats\":";
    stats(out, r.stats);
    out << ",\"accuracy\":" << r.accuracy << ",\"qualityRatio\":" << r.quality_ratio
        << ",\"quality\":" << r.quality << ",\"rating\":" << r.rating << '}';
}

void role_skills(std::ostream& out, rm64_classic_session* handle, uint32_t role_id, jlong round) {
    using namespace rm64::classic;
    const auto& definition = classic_role_definition(static_cast<RoleId>(role_id));
    rm64_classic_role_quotas quota{};
    checked("role quotas", rm64_classic_get_role_quotas(handle, &quota), round);
    const std::array<uint32_t, 18> counts = [&] {
        std::array<uint32_t, 18> values{};
        values[8] = quota.miss_cancels;
        values[9] = quota.great_cancels;
        values[10] = quota.hold_repairs;
        values[13] = quota.miss_preventions;
        values[17] = quota.grade_protections;
        return values;
    }();
    out << ",\"roleSkills\":[";
    auto skill = [&](int id, uint32_t remaining) {
        out << "{\"id\":" << id << ",\"remaining\":" << remaining << '}';
    };
    if (role_id == static_cast<uint32_t>(RoleId::dream_girl)) {
        skill(19, quota.grade_protections);
        out << ',';
        skill(20, quota.hold_repairs);
    } else {
        int count = 0;
        for (const auto& slot : definition.skills) {
            if (slot.id != 8 && slot.id != 9 && slot.id != 10 && slot.id != 13 && slot.id != 17) continue;
            if (count != 0) out << ',';
            skill(slot.id, counts[slot.id]);
            if (++count == 3) break;
        }
    }
    out << ']';
}

int64_t link(uint32_t id) {
    return id == UINT32_MAX ? -1 : static_cast<int64_t>(id);
}

std::string packet(rm64_classic_session* handle, rm64_classic_status status, uint64_t& cursor, jint travel_us) {
    rm64_classic_snapshot s{};
    checked("packet snapshot", rm64_classic_get_snapshot(handle, &s), 0);
    const auto round = static_cast<jlong>(s.context.round_id);
    int64_t judge_us = 0;
    int32_t offset_ms = 0;
    checked("judge clock", rm64_classic_get_judge_clock(handle, &judge_us, &offset_ms), round);
    std::ostringstream out;
    out.imbue(std::locale::classic());
    out.precision(9);
    out << "{\"roundId\":\"" << s.context.round_id << "\",\"generation\":" << s.context.timeline_generation
        << ",\"status\":" << status << ",\"statusName\":\""
        << (status == RM64_CLASSIC_NOT_READY ? "NOT_READY" : "OK") << "\""
        << ",\"phase\":" << s.phase << ",\"ending\":" << s.ending
        << ",\"hostUs\":" << s.host_us << ",\"chartUs\":" << s.chart_us
        << ",\"judgeUs\":" << judge_us
        << ",\"durationUs\":" << s.duration_us << ",\"finalNoteEndUs\":" << s.final_note_end_us
        << ",\"rate\":" << s.rate / 2.0 << ",\"rateNumerator\":" << s.rate << ",\"keys\":" << s.keys
        << ",\"difficulty\":" << s.difficulty << ",\"roleId\":" << s.role_id
        << ",\"roleLevel\":" << s.role_level << ",\"failureReason\":" << s.failure_reason
        << ",\"stats\":";
    stats(out, s.stats);
    role_skills(out, handle, s.role_id, round);
    int64_t refill_us = 0;
    const auto refill = rm64_classic_get_life_refill(handle, &refill_us);
    if (refill != RM64_CLASSIC_NOT_READY) {
        checked("life refill", refill, round);
        out << ",\"lifeEffect\":{\"kind\":\"refill\",\"source\":\"item\",\"sourceId\":2,\"startedChartUs\":"
            << refill_us << ",\"durationUs\":660000}";
    }
    out << ",\"st\":{\"mode\":" << s.super_time_mode << ",\"charge\":" << s.super_time_charge << ",\"target\":" << s.super_time_target
        << ",\"ready\":" << (s.super_time_ready ? "true" : "false")
        << ",\"remainingUs\":" << s.super_time_remaining_us << ",\"starts\":" << s.super_time_starts
        << ",\"protections\":" << s.super_time_protections << '}';

    out << ",\"result\":";
    rm64_classic_result result{};
    const auto result_status = rm64_classic_get_result(handle, &result);
    if (result_status == RM64_CLASSIC_NOT_READY) {
        out << "null";
    } else {
        checked("result", result_status, round);
        out << "{\"outcome\":" << result.outcome
            << ",\"eligible\":" << (result.eligible_for_local_record ? "true" : "false")
            << ",\"score\":" << result.final.stats.score << ",\"roleId\":" << result.role_id
            << ",\"roleLevel\":" << result.role_level << ",\"keys\":" << result.keys
            << ",\"difficulty\":" << result.difficulty << ",\"chartUs\":" << result.chart_us
            << ",\"failureReason\":" << result.failure_reason << ",\"scoreAdjustment\":" << result.score_adjustment
            << ",\"adjustmentRule\":" << result.adjustment_rule << ",\"maxCombo\":" << result.final.stats.max_combo
            << ",\"grades\":";
        grades(out, result.final.stats.grades);
        out << ",\"base\":";
        result_stats(out, result.base);
        out << ",\"final\":";
        result_stats(out, result.final);
        if (result.role_id != 0) {
            uint32_t perfect_added = 0, miss_reduced = 0;
            checked("result role contributions",
                rm64_classic_get_result_role_contributions(handle, &perfect_added, &miss_reduced), round);
            out << ",\"roleContribution\":{\"perfectAdded\":" << perfect_added
                << ",\"missReduced\":" << miss_reduced << '}';
        }
        out << '}';
    }

    out << ",\"holdEffects\":[";
    rm64_classic_hold_effects holds{};
    checked("hold effects", rm64_classic_get_hold_effects(handle, &holds), round);
    for (uint32_t i = 0; i < holds.count; ++i) {
        const auto& hold = holds.effects[i];
        if (i != 0) out << ',';
        out << '[' << hold.note_id << ',' << hold.lane << ',' << hold.started_us << ']';
    }
    // Java consumes the metadata above and forwards the rendering payload
    // verbatim. The newline is JSON whitespace and marks the split for ClassicFrame.
    out << "],\n\"notes\":[";
    bool first = true;
    std::array<rm64_classic_note, 128> page{};
    std::vector<rm64_classic_note> visible;
    const auto left = judge_us - std::max(300000, travel_us / 5);
    const auto right = judge_us + std::max(2200000, travel_us);
    uint32_t time_cursor = 0, written = 0;
    do {
        checked("visible notes", rm64_classic_read_visible_notes(handle, left, right, &time_cursor,
            page.data(), page.size(), &written), round);
        visible.insert(visible.end(), page.begin(), page.begin() + written);
    } while (written == page.size());
    // A connector consumes its predecessor's pose in file order, including out-of-order timestamps.
    std::sort(visible.begin(), visible.end(), [](const auto& a, const auto& b) { return a.note_id < b.note_id; });
    for (const auto& n : visible) {
        if (!first) out << ',';
        first = false;
        uint32_t hidden_tail = 0, hidden_tap = 0, hidden_fold = 0, gray = 0;
        if (n.kind == RM64_CLASSIC_HOLD && n.next == UINT32_MAX) {
            checked("completed hold", rm64_classic_get_natural_hold_tail_complete(handle, n.note_id, &hidden_tail), round);
        }
        if (n.kind == RM64_CLASSIC_TAP && n.state == RM64_CLASSIC_FINISHED)
            checked("tap hit", rm64_classic_get_tap_hit_hidden(handle, n.note_id, &hidden_tap), round);
        if (n.chain != RM64_CLASSIC_SINGLE)
            checked("fold prefix", rm64_classic_get_fold_prefix_hidden(handle, n.note_id, &hidden_fold), round);
        if (n.kind != RM64_CLASSIC_TAP)
            checked("gray note", rm64_classic_get_note_gray(handle, n.note_id, &gray), round);
        out << '[' << n.note_id << ',' << n.chart_us << ',' << n.hold_duration_us
            << ',' << n.kind << ',' << n.chain << ',' << n.lane << ',' << n.slide_target
            << ',' << n.state << ',' << n.original_flag << ',' << link(n.previous) << ',' << link(n.next)
            << ',' << (hidden_tail ? "true" : "false") << ',' << (hidden_tap ? "true" : "false")
            << ',' << (hidden_fold ? "true" : "false") << ',' << (gray ? "true" : "false") << ']';
    }
    const auto write_lanes = [&out, &s](uint32_t mask) {
        out << '[';
        for (uint32_t lane = 0; lane < s.keys; ++lane) {
            const uint32_t bit = 1u << lane;
            if (!(mask & bit)) continue;
            if (mask & (bit - 1)) out << ',';
            out << lane;
        }
        out << ']';
    };
    out << "],\"highlightLanes\":";
    uint32_t lane_mask = 0;
    checked("highlight lanes", rm64_classic_get_highlight_lane_mask(handle, &lane_mask), round);
    write_lanes(lane_mask);
    out << ",\"foldKeyLanes\":";
    checked("fold key lanes", rm64_classic_get_fold_key_lane_mask(handle, &lane_mask), round);
    write_lanes(lane_mask);
    out << ",\"events\":[";
    first = true;
    std::array<rm64_classic_event, 128> events{};
    while (cursor < s.latest_event) {
        rm64_classic_event_page page{};
        checked("events", rm64_classic_read_events(handle, s.context, cursor,
            events.data(), events.size(), &page), round);
        if (page.next_cursor <= cursor) fail("events made no progress", RM64_CLASSIC_INTERNAL_ERROR, round);
        cursor = page.next_cursor;
        for (uint32_t i = 0; i < page.written; ++i) {
            const auto& e = events[i];
            uint32_t skills = 0;
            checked("event skill mask", rm64_classic_get_event_skill_mask(handle, s.context, e.sequence, &skills), round);
            // A linked terminal Slide scores on its carrier lane, but flashes at
            // the MOVE destination. Read the mirrored chart by stable ID even
            // when the note has left this frame's visible window.
            int32_t hit_lane = e.lane;
            if (e.phase == RM64_CLASSIC_EVENT_SLIDE && e.raw_grade >= 0 && e.raw_grade < 5) {
                rm64_classic_note note{};
                uint32_t count = 0;
                checked("slide destination", rm64_classic_read_notes(handle, e.note_id, &note, 1, &count), round);
                if (count != 1 || note.kind != RM64_CLASSIC_SLIDE)
                    fail("slide note", RM64_CLASSIC_INTERNAL_ERROR, round);
                hit_lane = note.slide_target;
            }
            if (!first) out << ',';
            first = false;
            out << '[' << e.sequence << ',' << e.chart_us << ',' << e.note_id << ',' << e.phase
                << ',' << e.raw_grade << ',' << e.secondary_grade << ',' << e.final_grade
                << ',' << e.raw_distance_ms << ',' << e.lane << ','
                << ((e.flags & RM64_CLASSIC_EVENT_HAS_CONTACT) ? static_cast<int64_t>(e.contact_id) : -1)
                << ',' << e.segment << ',' << e.flags << ',' << e.carrier_flag << ','
                << ((e.flags & RM64_CLASSIC_EVENT_HAS_SOURCE) ? e.source_stamp_us : -1)
                << ',' << link(e.source_ordinal) << ',' << skills << ',' << hit_lane << ']';
        }
    }
    out << "],\"eventCursor\":" << cursor << ",\"latestEvent\":" << s.latest_event << '}';
    return out.str();
}

void throw_java(JNIEnv* env, const char* type, const char* message) {
    // Preserve an existing JNI exception, notably failed region copies or OOM.
    if (env->ExceptionCheck()) return;
    jclass exception = env->FindClass(type);
    if (exception) {
        env->ThrowNew(exception, message);
        env->DeleteLocalRef(exception);
    }
}

template <class Action>
void guarded(JNIEnv* env, jlong round, Action action) {
    std::lock_guard<std::mutex> lock(round_mutex);
    try {
        action();
    } catch (const NativeError& error) {
        throw_java(env, error.argument ? "java/lang/IllegalArgumentException" : "java/lang/IllegalStateException", error.what());
    } catch (...) {
        // No allocations here: this boundary also handles std::bad_alloc. Keep
        // native exceptions inside JNI and report actual state in ASCII.
        rm64_classic_snapshot s{};
        if (session) (void)rm64_classic_get_snapshot(session.get(), &s);
        char message[384];
        std::snprintf(message, sizeof(message),
            "Classic native exception: code=8 requestedRoundId=%lld currentRoundId=%llu "
            "generation=%llu phase=%u hostUs=%lld chartUs=%lld imdError=0 imdOffset=0",
            static_cast<long long>(round), static_cast<unsigned long long>(s.context.round_id),
            static_cast<unsigned long long>(s.context.timeline_generation), s.phase,
            static_cast<long long>(s.host_us), static_cast<long long>(s.chart_us));
        throw_java(env, "java/lang/IllegalStateException", message);
    }
}
} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_cocos_game_Rm64ClassicProbe_roleDefinitionNative(JNIEnv* env, jclass, jint id) {
    using namespace rm64::classic;
    jstring output = nullptr;
    guarded(env, 0, [&] {
        if (id == 0 || !classic_role_supported(static_cast<uint32_t>(id))) {
            fail("role definition", RM64_CLASSIC_INVALID_ARGUMENT, 0);
        }
        const auto& role = classic_role_definition(static_cast<RoleId>(id));
        std::ostringstream out;
        out.imbue(std::locale::classic());
        out << "{\"level\":" << role.level << ",\"skills\":[";
        bool first = true;
        for (const auto& skill : role.skills) {
            if (skill.id == 0) break;
            if (!first) out << ',';
            first = false;
            out << "{\"id\":" << skill.id << ",\"value\":" << skill.value << '}';
        }
        out << "]}";
        output = env->NewStringUTF(out.str().c_str());
    });
    return output;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_cocos_game_Rm64ClassicRound_prepareNative(JNIEnv* env, jclass, jbyteArray imd,
    jlong round, jint keys, jint difficulty, jint role, jint super_time, jboolean mirror, jint travel_us) {
    jstring output = nullptr;
    guarded(env, round, [&] {
        if (round <= 0 || !imd || keys < 4 || keys > 6 || difficulty < RM64_CLASSIC_EASY || difficulty > RM64_CLASSIC_SPECIAL ||
            !rm64::classic::classic_role_supported(static_cast<uint32_t>(role)) ||
            super_time < RM64_CLASSIC_ST_OFF || super_time > RM64_CLASSIC_ST_MANUAL ||
            (travel_us != 0 && (travel_us < 250000 || travel_us > 5000000)))
            fail("prepare arguments", RM64_CLASSIC_INVALID_ARGUMENT, round);
        if (session) fail("prepare requires explicit close", RM64_CLASSIC_INVALID_STATE, round);
        if (rm64_classic_abi_version() != 3)
            fail("requires ABI 3", RM64_CLASSIC_INVALID_STATE, round);
        const auto length = env->GetArrayLength(imd);
        if (length == 0) fail("empty IMD", RM64_CLASSIC_INVALID_ARGUMENT, round);
        std::vector<uint8_t> bytes(static_cast<size_t>(length));
        env->GetByteArrayRegion(imd, 0, length, reinterpret_cast<jbyte*>(bytes.data()));
        if (env->ExceptionCheck()) return;
        rm64_classic_round_config config{};
        config.round_id = static_cast<uint64_t>(round);
        config.keys = static_cast<uint32_t>(keys);
        config.difficulty = static_cast<uint32_t>(difficulty);
        config.role_id = static_cast<uint32_t>(role);
        config.super_time_mode = static_cast<uint32_t>(super_time);
        config.mirror = mirror == JNI_TRUE ? 1u : 0u;
        rm64_classic_session* raw = nullptr;
        rm64_classic_prepare_error error{};
        const auto code = rm64_classic_prepare(&config, bytes.data(), bytes.size(), &raw, &error);
        Session prepared(raw, rm64_classic_close);
        if (code != RM64_CLASSIC_OK) fail("prepare", code, round, error.imd_error, error.byte_offset);
        uint64_t cursor = 0;
        const auto json = packet(prepared.get(), RM64_CLASSIC_OK, cursor, travel_us);
        output = env->NewStringUTF(json.c_str());
        if (!output) return;
        session = std::move(prepared);
        custom_travel_us = travel_us;
        event_cursor = cursor;
    });
    return output;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_cocos_game_Rm64ClassicRound_startPrerollNative(JNIEnv* env, jclass, jlong round,
    jlong host_us, jint delay_ms) {
    jstring output = nullptr;
    guarded(env, round, [&] {
        const auto s = current(round);
        checked("start silent preroll", rm64_classic_start_with_preroll(session.get(), s.context,
            host_us, static_cast<int64_t>(delay_ms) * 1000), round);
        auto cursor = event_cursor;
        const auto json = packet(session.get(), RM64_CLASSIC_OK, cursor, custom_travel_us);
        output = env->NewStringUTF(json.c_str());
        if (output) event_cursor = cursor;
    });
    return output;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_cocos_game_Rm64ClassicRound_stepNative(JNIEnv* env, jclass, jlong round,
    jlong host_us, jint command, jintArray edges, jlongArray stamps) {
    jstring output = nullptr;
    guarded(env, round, [&] {
        const auto s = current(round);
        if (host_us < 0 || command < 0 || command > 8 || ((edges == nullptr) != (stamps == nullptr)))
            fail("step arguments", RM64_CLASSIC_INVALID_ARGUMENT, round);
        const jsize edge_count = edges ? env->GetArrayLength(edges) : 0;
        const jsize stamp_count = stamps ? env->GetArrayLength(stamps) : 0;
        if (edge_count % 3 != 0 || edge_count / 3 != stamp_count || (command != 2 && command != 4 && edge_count != 0))
            fail("input array shape or command", RM64_CLASSIC_INVALID_ARGUMENT, round);
        std::vector<rm64_classic_input> inputs;
        if (stamp_count) {
            std::vector<jint> triples(static_cast<size_t>(edge_count));
            std::vector<jlong> times(static_cast<size_t>(stamp_count));
            env->GetIntArrayRegion(edges, 0, edge_count, triples.data());
            if (env->ExceptionCheck()) return;
            env->GetLongArrayRegion(stamps, 0, stamp_count, times.data());
            if (env->ExceptionCheck()) return;
            inputs.reserve(static_cast<size_t>(stamp_count));
            auto previous = s.host_us;
            for (jsize i = 0; i < stamp_count; ++i) {
                const auto contact = triples[3 * i];
                const auto action = triples[3 * i + 1];
                const auto lane = triples[3 * i + 2];
                if (contact < 0 || action < 0 || action > 3 || lane < -1 || lane >= static_cast<int32_t>(s.keys))
                    fail("input contact/action/lane", RM64_CLASSIC_INVALID_ARGUMENT, round);
                if (times[i] < previous || times[i] > host_us)
                    fail("input stamp outside ordered frame", RM64_CLASSIC_CLOCK_ORDER, round);
                previous = times[i];
                inputs.push_back({times[i], static_cast<uint32_t>(contact), lane, static_cast<uint32_t>(action)});
            }
        }
        rm64_classic_status code = RM64_CLASSIC_OK;
        switch (command) {
        case 0: break;
        case 1: code = rm64_classic_start(session.get(), s.context, host_us); break;
        case 2:
            // Validate the frame's projection before submitting any inputs. ABI 3
            // limits chart time to int32 milliseconds (normal rate in this adapter).
            if (host_us < s.host_us) fail("advance clock", RM64_CLASSIC_CLOCK_ORDER, round);
            if (host_us - s.host_us > static_cast<int64_t>(INT32_MAX) * 1000 - s.chart_us)
                fail("advance exceeds chart clock range", RM64_CLASSIC_INVALID_ARGUMENT, round);
            if (!inputs.empty()) {
                code = rm64_classic_submit_inputs(session.get(), s.context, inputs.data(), inputs.size());
                if (code != RM64_CLASSIC_OK) break;
            }
            code = rm64_classic_advance(session.get(), s.context, host_us);
            break;
        case 3: code = rm64_classic_pause_with_holds(session.get(), s.context, host_us); break;
        case 4: code = rm64_classic_resume_with_holds(session.get(), s.context, host_us, inputs.data(),
            static_cast<uint32_t>(inputs.size())); break;
        case 5: code = rm64_classic_request_super_time(session.get(), s.context); break;
        case 6: code = rm64_classic_acknowledge_full_combo(session.get(), s.context); break;
        case 7: code = rm64_classic_quit(session.get(), s.context); break;
        case 8: code = rm64_classic_fail(session.get(), s.context, RM64_CLASSIC_FAILURE_MEDIA); break;
        }
        if (command == 2 && code == RM64_CLASSIC_INVALID_STATE) {
            rm64_classic_result result{};
            if (rm64_classic_get_result(session.get(), &result) == RM64_CLASSIC_OK &&
                result.outcome == RM64_CLASSIC_OUTCOME_COMPLETE) code = RM64_CLASSIC_OK;
        }
        if (!(command == 5 && code == RM64_CLASSIC_NOT_READY)) checked("step command", code, round);
        auto cursor = event_cursor;
        const auto json = packet(session.get(), code, cursor, custom_travel_us);
        output = env->NewStringUTF(json.c_str());
        if (output) event_cursor = cursor;
    });
    return output;
}

extern "C" JNIEXPORT void JNICALL
Java_com_cocos_game_Rm64ClassicRound_closeNative(JNIEnv* env, jclass, jlong round) {
    guarded(env, round, [&] {
        (void)current(round);
        session.reset();
        event_cursor = 0;
    });
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_cocos_game_Rm64ClassicRound_configureItemsNative(JNIEnv* env, jclass, jlong round, jintArray items) {
    jstring output = nullptr;
    guarded(env, round, [&] {
        const auto s = current(round);
        if (items == nullptr || env->GetArrayLength(items) > 16)
            fail("invalid Classic items", RM64_CLASSIC_INVALID_ARGUMENT, round);
        const auto count = env->GetArrayLength(items);
        jint input[16]{};
        uint32_t ids[16]{};
        if (count > 0) env->GetIntArrayRegion(items, 0, count, input);
        for (jsize i = 0; i < count; ++i) ids[i] = static_cast<uint32_t>(input[i]);
        checked("configure items", rm64_classic_configure_items(session.get(), s.context, ids, count), round);
        auto cursor = event_cursor;
        const auto json = packet(session.get(), RM64_CLASSIC_OK, cursor, custom_travel_us);
        output = env->NewStringUTF(json.c_str());
        if (output) event_cursor = cursor;
    });
    return output;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_cocos_game_Rm64ClassicRound_setJudgeOffsetNative(JNIEnv* env, jclass, jlong round, jint offset_ms) {
    jstring output = nullptr;
    guarded(env, round, [&] {
        const auto s = current(round);
        checked("set judge offset", rm64_classic_set_judge_offset(session.get(), s.context, s.host_us, offset_ms), round);
        auto cursor = event_cursor;
        const auto json = packet(session.get(), RM64_CLASSIC_OK, cursor, custom_travel_us);
        output = env->NewStringUTF(json.c_str());
        if (output) event_cursor = cursor;
    });
    return output;
}
