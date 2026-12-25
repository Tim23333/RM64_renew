#include <jni.h>
#include <rm64/classic/imd_reader.h>
#include <rm64/classic/timeline_session.h>
#include <rm64/classic_session_abi.h>

#include <array>
#include <exception>
#include <new>
#include <optional>

namespace {

using Metrics = std::array<jlong, 2>;

std::optional<Metrics> imd_metrics(JNIEnv* env, jbyteArray data, jint keys, jint difficulty) {
    if (!data) return std::nullopt;
    try {
        const auto size = env->GetArrayLength(data);
        std::vector<std::uint8_t> bytes(static_cast<std::size_t>(size));
        env->GetByteArrayRegion(data, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
        if (env->ExceptionCheck()) return std::nullopt;
        using namespace rm64::classic;
        const auto parsed = readImd(bytes, {keys, static_cast<Difficulty>(difficulty)});
        const auto* chart = std::get_if<ChartData>(&parsed);
        if (!chart) return std::nullopt;
        return Metrics{chart->duration_us(), static_cast<jlong>(chart->notes().size())};
    } catch (const std::bad_alloc&) {
        if (const auto error = env->FindClass("java/lang/OutOfMemoryError")) {
            env->ThrowNew(error, "Classic IMD inspection allocation failed");
        }
    } catch (const std::exception&) {
        if (const auto error = env->FindClass("java/lang/IllegalStateException")) {
            env->ThrowNew(error, "Classic IMD inspection failed");
        }
    }
    return std::nullopt;
}
} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_cocos_game_Rm64ClassicProbe_abiVersion(JNIEnv *, jclass) {
    return static_cast<jint>(rm64_classic_abi_version());
}

extern "C" JNIEXPORT jint JNICALL
Java_com_cocos_game_Rm64ClassicProbe_presetTravelUs(JNIEnv*, jclass, jint speed) {
    return rm64::classic::preset_travel_us(speed);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_cocos_game_Rm64ClassicProbe_customTravelUs(JNIEnv*, jclass, jfloat speed) {
    return rm64::classic::custom_travel_us(speed);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_cocos_game_Rm64ClassicProbe_admitsImd(JNIEnv* env, jclass, jbyteArray data,
                                              jint keys, jint difficulty) {
    return imd_metrics(env, data, keys, difficulty).has_value();
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_com_cocos_game_Rm64ClassicProbe_imdMetrics(JNIEnv* env, jclass, jbyteArray data,
                                               jint keys, jint difficulty) {
    const auto metrics = imd_metrics(env, data, keys, difficulty);
    if (!metrics) return nullptr;
    const auto result = env->NewLongArray(metrics->size());
    if (result) env->SetLongArrayRegion(result, 0, metrics->size(), metrics->data());
    return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_cocos_game_Rm64ClassicProbe_scanImdNotes(JNIEnv* env, jclass, jobject buffer, jint length,
                                                 jint keys, jintArray totals, jboolean last) {
    if (!buffer || length < 0 || length > env->GetDirectBufferCapacity(buffer) ||
        !totals || env->GetArrayLength(totals) != 3) {
        return env->NewStringUTF("invalid_play_imd");
    }
    const auto* records = static_cast<const std::uint8_t*>(env->GetDirectBufferAddress(buffer));
    jint counts[3];
    env->GetIntArrayRegion(totals, 0, 3, counts);
    if (env->ExceptionCheck()) return nullptr;
    rm64::classic::ImdNoteScan scan{static_cast<std::uint32_t>(counts[0]),
                                   static_cast<std::uint32_t>(counts[1]), counts[2] != 0};
    if (scan.update(records, static_cast<std::size_t>(length), keys)) return env->NewStringUTF("invalid_play_imd");
    if (last && !scan.balanced()) return env->NewStringUTF("invalid_play_imd_link");
    const jint result[] = {static_cast<jint>(scan.heads), static_cast<jint>(scan.tails), scan.has_middle};
    env->SetIntArrayRegion(totals, 0, 3, result);
    return nullptr;
}
