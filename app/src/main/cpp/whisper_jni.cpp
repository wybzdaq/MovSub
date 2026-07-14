#include <jni.h>
#include <string>
#include <vector>
#include <mutex>

#include "whisper.h"

namespace {
std::mutex g_mutex;
whisper_context* g_context = nullptr;

std::string jstring_to_string(JNIEnv* env, jstring value) {
    if (value == nullptr) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    std::string result = chars == nullptr ? std::string() : std::string(chars);
    if (chars != nullptr) {
        env->ReleaseStringUTFChars(value, chars);
    }
    return result;
}

std::vector<float> shorts_to_floats(JNIEnv* env, jshortArray samples) {
    const jsize count = env->GetArrayLength(samples);
    std::vector<jshort> pcm16(count);
    env->GetShortArrayRegion(samples, 0, count, pcm16.data());

    std::vector<float> pcmf32(count);
    for (jsize i = 0; i < count; ++i) {
        pcmf32[i] = static_cast<float>(pcm16[i]) / 32768.0f;
    }
    return pcmf32;
}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_lzz_movsub_speech_WhisperNative_loadModel(
        JNIEnv* env,
        jobject,
        jstring modelPath) {
    const std::string path = jstring_to_string(env, modelPath);
    if (path.empty()) return JNI_FALSE;

    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_context != nullptr) {
        whisper_free(g_context);
        g_context = nullptr;
    }

    whisper_context_params contextParams = whisper_context_default_params();
    g_context = whisper_init_from_file_with_params(path.c_str(), contextParams);
    return g_context != nullptr ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_lzz_movsub_speech_WhisperNative_releaseModel(
        JNIEnv*,
        jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_context != nullptr) {
        whisper_free(g_context);
        g_context = nullptr;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_lzz_movsub_speech_WhisperNative_isAvailable(
        JNIEnv*,
        jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return g_context != nullptr ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_lzz_movsub_speech_WhisperNative_transcribe(
        JNIEnv* env,
        jobject,
        jshortArray samples,
        jint sampleRate) {
    if (sampleRate != 16000) {
        return env->NewStringUTF("[whisper.cpp] 仅支持 16kHz PCM 输入");
    }

    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_context == nullptr) {
        return env->NewStringUTF("[whisper.cpp] 模型未加载，请先放置模型文件");
    }

    std::vector<float> pcmf32 = shorts_to_floats(env, samples);
    if (pcmf32.empty()) {
        return env->NewStringUTF("");
    }

    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = false;
    params.print_special = false;
    params.translate = false;
    params.language = nullptr;
    params.detect_language = true;
    params.n_threads = 4;

    const int result = whisper_full(g_context, params, pcmf32.data(), static_cast<int>(pcmf32.size()));
    if (result != 0) {
        return env->NewStringUTF("[whisper.cpp] 识别失败");
    }

    std::string text;
    const int langId = whisper_full_lang_id(g_context);
    const char* language = whisper_lang_str(langId);
    const int segmentCount = whisper_full_n_segments(g_context);
    for (int i = 0; i < segmentCount; ++i) {
        const char* segment = whisper_full_get_segment_text(g_context, i);
        if (segment != nullptr) {
            text += segment;
        }
    }

    std::string payload = language == nullptr ? "unknown" : language;
    payload += "\n";
    payload += text;
    return env->NewStringUTF(payload.c_str());
}
