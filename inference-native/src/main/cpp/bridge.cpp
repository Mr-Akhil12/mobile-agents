#include "runtime.h"
#include "omni.h"
#include <jni.h>
#include <codecvt>
#include <locale>
#include <stdexcept>

static Runtime runtime;
static OmniRuntime omni;
static std::string utf8(JNIEnv * env, jstring s) {
    const jchar * chars = env->GetStringChars(s, nullptr);
    std::u16string value(reinterpret_cast<const char16_t *>(chars), env->GetStringLength(s));
    env->ReleaseStringChars(s, chars);
    return std::wstring_convert<std::codecvt_utf8_utf16<char16_t>, char16_t>().to_bytes(value);
}
static jstring java_string(JNIEnv * env, const std::string & s) {
    auto value = std::wstring_convert<std::codecvt_utf8_utf16<char16_t>, char16_t>().from_bytes(s);
    return env->NewString(reinterpret_cast<const jchar *>(value.data()), static_cast<jsize>(value.size()));
}
static void fail(JNIEnv * env, const std::exception & e) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
}
extern "C" JNIEXPORT void JNICALL Java_dev_lfm_nativebridge_NativeInference_load(JNIEnv * env, jobject, jstring path) {
    try { runtime.load(utf8(env, path)); } catch (const std::exception & e) { fail(env, e); }
}
/** Forwards native progress to an optional Kotlin NativeInference.ProgressListener; a no-op when it is null. */
struct ProgressBridge {
    JNIEnv * env; jobject target; jmethodID on_progress = nullptr; jmethodID on_reasoning = nullptr;
    ProgressBridge(JNIEnv * e, jobject t) : env(e), target(t) {
        if (!target) return;
        auto cls = env->GetObjectClass(target);
        on_progress = env->GetMethodID(cls, "onProgress", "(III)V");
        on_reasoning = env->GetMethodID(cls, "onReasoning", "(Ljava/lang/String;)V");
        env->DeleteLocalRef(cls);
        if (!on_progress || !on_reasoning) throw std::runtime_error("Missing progress listener");
    }
    ProgressFn progress() {
        if (!target) return {};
        return [this](Phase phase, size_t done, size_t total) {
            env->CallVoidMethod(target, on_progress, static_cast<jint>(phase), static_cast<jint>(done), static_cast<jint>(total));
            if (env->ExceptionCheck()) throw std::runtime_error("Progress callback failed");
        };
    }
    TextFn reasoning() {
        if (!target) return {};
        return [this](const std::string & text) {
            jstring value = nullptr;
            try { value = java_string(env, text); } catch (const std::range_error &) { return; }
            env->CallVoidMethod(target, on_reasoning, value);
            env->DeleteLocalRef(value);
            if (env->ExceptionCheck()) throw std::runtime_error("Reasoning callback failed");
        };
    }
};
extern "C" JNIEXPORT jstring JNICALL Java_dev_lfm_nativebridge_NativeInference_generateWithProgress(JNIEnv * env, jobject, jstring messages, jstring tools, jstring settings, jobject listener, jobject progress) {
    try {
        auto cls = env->GetObjectClass(listener);
        auto method = env->GetMethodID(cls, "onContent", "(Ljava/lang/String;)V");
        if (!method) throw std::runtime_error("Missing stream listener");
        const auto json = common_json::parse(utf8(env, settings));
        GenerationOptions options;
        options.temperature = json.value("temperature", 0.1f);
        options.max_tokens = json.value("maxTokens", 512);
        options.top_k = json.value("topK", 50);
        options.repeat_penalty = json.value("repeatPenalty", 1.1f);
        options.thinking = json.value("thinking", false);
        ProgressBridge bridge(env, progress);
        auto result = runtime.generate(utf8(env, messages), utf8(env, tools), [&](const std::string & content) {
            jstring text = nullptr;
            try { text = java_string(env, content); } catch (const std::range_error &) { return; }
            env->CallVoidMethod(listener, method, text);
            env->DeleteLocalRef(text);
            if (env->ExceptionCheck()) throw std::runtime_error("Stream callback failed");
        }, options, bridge.progress(), bridge.reasoning());
        env->DeleteLocalRef(cls);
        return java_string(env, result);
    } catch (const std::exception & e) { if (!env->ExceptionCheck()) fail(env, e); return nullptr; }
}
extern "C" JNIEXPORT void JNICALL Java_dev_lfm_nativebridge_NativeInference_cancel(JNIEnv *, jobject) { runtime.cancel(); }
extern "C" JNIEXPORT void JNICALL Java_dev_lfm_nativebridge_NativeInference_warmWithProgress(JNIEnv * env, jobject, jstring messages, jstring tools, jboolean thinking, jobject progress) {
    try {
        ProgressBridge bridge(env, progress);
        runtime.warm(utf8(env, messages), utf8(env, tools), thinking == JNI_TRUE, bridge.progress());
    } catch (const std::exception & e) { if (!env->ExceptionCheck()) fail(env, e); }
}
extern "C" JNIEXPORT void JNICALL Java_dev_lfm_nativebridge_NativeInference_stopWarm(JNIEnv *, jobject) { runtime.stop_warm(); }
extern "C" JNIEXPORT void JNICALL Java_dev_lfm_nativebridge_NativeInference_unload(JNIEnv *, jobject) { runtime.unload(); }

extern "C" JNIEXPORT jboolean JNICALL Java_dev_lfm_nativebridge_NativeInference_supportsThinking(JNIEnv * env, jobject) {
    try { return runtime.supports_thinking(); }
    catch (const std::exception & e) { fail(env, e); return JNI_FALSE; }
}

extern "C" JNIEXPORT void JNICALL Java_dev_lfm_nativebridge_NativeOmni_load(JNIEnv * env, jobject, jstring model, jstring projector) {
    try { omni.load(utf8(env, model), utf8(env, projector)); } catch (const std::exception & e) { fail(env, e); }
}
extern "C" JNIEXPORT jint JNICALL Java_dev_lfm_nativebridge_NativeOmni_sampleRate(JNIEnv * env, jobject) {
    try { return omni.sample_rate(); } catch (const std::exception & e) { fail(env, e); return 0; }
}
extern "C" JNIEXPORT jstring JNICALL Java_dev_lfm_nativebridge_NativeOmni_transcribe(JNIEnv * env, jobject, jfloatArray input, jint rate) {
    try {
        const auto count = env->GetArrayLength(input);
        if (rate <= 0 || rate > 48000 || count < rate / 4 || count > rate * 20) throw std::runtime_error("Invalid voice audio length/rate");
        std::vector<float> samples(count); env->GetFloatArrayRegion(input, 0, count, samples.data());
        if (env->ExceptionCheck()) return nullptr;
        return java_string(env, omni.transcribe(samples, rate));
    } catch (const std::exception & e) { if (!env->ExceptionCheck()) fail(env, e); return nullptr; }
}
extern "C" JNIEXPORT void JNICALL Java_dev_lfm_nativebridge_NativeOmni_cancel(JNIEnv *, jobject) { omni.cancel(); }
extern "C" JNIEXPORT void JNICALL Java_dev_lfm_nativebridge_NativeOmni_unload(JNIEnv *, jobject) { omni.unload(); }
