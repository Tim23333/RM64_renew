#include "bindings/jswrapper/SeApi.h"
#include "platform/java/jni/JniHelper.h"

#include <cmath>
#include <cstdint>

namespace {
bool positive_id(const se::Value &value, jlong &out) {
    if (!value.isNumber()) return false;
    const double id = value.toDouble();
    if (!(id >= 1 && id <= 9007199254740991.0 && std::trunc(id) == id)) return false;
    out = static_cast<jlong>(id);
    return true;
}

bool copy_video_frame(se::State &state) {
    state.rval().setBoolean(false);
    const auto &args = state.args();
    jlong round = 0, sequence = 0;
    if (args.size() != 3 || !positive_id(args[0], round) || !positive_id(args[1], sequence)
        || !args[2].isObject() || !args[2].toObject()->isTypedArray()) return true;
    std::uint8_t *bytes = nullptr;
    size_t length = 0;
    if (!args[2].toObject()->getTypedArrayData(&bytes, &length) || !bytes
        || length == 0 || length > 8U * 1024 * 1024) return true;

    cc::JniMethodInfo method;
    if (!cc::JniHelper::getStaticMethodInfo(method, "com/cocos/game/Rm64ClassicRound",
            "copyBackgroundVideo", "(JJLjava/nio/ByteBuffer;)Z")) return true;
    auto *env = method.env;
    auto buffer = env->NewDirectByteBuffer(bytes, static_cast<jlong>(length));
    jboolean copied = JNI_FALSE;
    if (buffer) {
        copied = env->CallStaticBooleanMethod(method.classID, method.methodID, round, sequence, buffer);
        env->DeleteLocalRef(buffer);
    }
    env->DeleteLocalRef(method.classID);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        copied = JNI_FALSE;
    }
    state.rval().setBoolean(copied == JNI_TRUE);
    return true;
}
SE_BIND_FUNC(copy_video_frame)
} // namespace

bool registerRm64VideoTexture(se::Object *global) {
    return global->defineFunction("rm64CopyVideoFrame", _SE(copy_video_frame));
}
