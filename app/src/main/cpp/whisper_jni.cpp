#include <jni.h>
#include <android/log.h>
#include <string>
#include <vector>
#include <mutex>
#include <cmath>
#include <algorithm>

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

void log_audio_stats(const std::vector<float>& pcmf32, int sampleRate) {
    double sumSquares = 0.0;
    float peak = 0.0f;
    int nonZero = 0;
    for (float sample : pcmf32) {
        const float absValue = std::fabs(sample);
        peak = std::max(peak, absValue);
        if (absValue > 0.0001f) {
            nonZero += 1;
        }
        sumSquares += static_cast<double>(sample) * sample;
    }
    const double rms = pcmf32.empty() ? 0.0 : std::sqrt(sumSquares / pcmf32.size());
    const double dbfs = rms <= 0.0 ? -120.0 : std::max(-120.0, 20.0 * std::log10(rms));
    const int durationMs = sampleRate <= 0 ? 0 : static_cast<int>(pcmf32.size() * 1000LL / sampleRate);
    __android_log_print(
            ANDROID_LOG_DEBUG,
            "MovSubDebug",
            "native_audio_stats samples=%d durationMs=%d rms=%.6f dbfs=%.1f peak=%.6f nonZero=%d",
            static_cast<int>(pcmf32.size()),
            durationMs,
            rms,
            dbfs,
            peak,
            nonZero);
}

bool is_common_hallucination(const std::string& text) {
    return text.find("ご視聴ありがとうございました") != std::string::npos ||
           text.find("ご清聴ありがとうございました") != std::string::npos ||
           text.find("ありがとうございました") == 0;
}

bool should_keep_segment(const std::string& text, float noSpeechProb, float avgTokenProb) {
    if (text.empty()) return false;
    if (is_common_hallucination(text) && noSpeechProb > 0.20f) return false;
    if (noSpeechProb > 0.60f) return false;
    if (avgTokenProb > 0.0f && avgTokenProb < 0.25f) return false;
    return true;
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
    __android_log_print(ANDROID_LOG_DEBUG, "MovSubDebug", "native_load_model path=%s loaded=%d", path.c_str(), g_context != nullptr);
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
    log_audio_stats(pcmf32, sampleRate);

    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = false;
    params.print_special = false;
    params.translate = false;
    params.language = "ja";
    params.detect_language = false;
    params.no_speech_thold = 0.35f;
    params.entropy_thold = 2.4f;
    params.n_threads = 4;
    __android_log_print(ANDROID_LOG_DEBUG, "MovSubDebug", "native_whisper_params language=%s detect=%d translate=%d noSpeechThold=%.2f entropyThold=%.2f threads=%d", params.language, params.detect_language, params.translate, params.no_speech_thold, params.entropy_thold, params.n_threads);

    const int result = whisper_full(g_context, params, pcmf32.data(), static_cast<int>(pcmf32.size()));
    __android_log_print(ANDROID_LOG_DEBUG, "MovSubDebug", "native_whisper_full result=%d samples=%d", result, static_cast<int>(pcmf32.size()));
    if (result != 0) {
        return env->NewStringUTF("[whisper.cpp] 识别失败");
    }

    std::string text;
    const int langId = whisper_full_lang_id(g_context);
    const char* language = whisper_lang_str(langId);
    const int segmentCount = whisper_full_n_segments(g_context);
    __android_log_print(ANDROID_LOG_DEBUG, "MovSubDebug", "native_segments count=%d language=%s", segmentCount, language == nullptr ? "null" : language);
    for (int i = 0; i < segmentCount; ++i) {
        const char* segment = whisper_full_get_segment_text(g_context, i);
        const std::string segmentText = segment == nullptr ? std::string() : std::string(segment);
        const int64_t t0 = whisper_full_get_segment_t0(g_context, i);
        const int64_t t1 = whisper_full_get_segment_t1(g_context, i);
        const float noSpeechProb = whisper_full_get_segment_no_speech_prob(g_context, i);
        const int tokenCount = whisper_full_n_tokens(g_context, i);
        float tokenProbSum = 0.0f;
        int tokenProbCount = 0;
        for (int tokenIndex = 0; tokenIndex < tokenCount; ++tokenIndex) {
            const whisper_token_data tokenData = whisper_full_get_token_data(g_context, i, tokenIndex);
            if (tokenData.p > 0.0f) {
                tokenProbSum += tokenData.p;
                tokenProbCount += 1;
            }
        }
        const float avgTokenProb = tokenProbCount == 0 ? 0.0f : tokenProbSum / tokenProbCount;
        const bool keep = should_keep_segment(segmentText, noSpeechProb, avgTokenProb);
        __android_log_print(
                ANDROID_LOG_DEBUG,
                "MovSubDebug",
                "native_segment index=%d t0=%lld t1=%lld noSpeech=%.3f avgTokenProb=%.3f tokens=%d keep=%d text=%s",
                i,
                static_cast<long long>(t0),
                static_cast<long long>(t1),
                noSpeechProb,
                avgTokenProb,
                tokenCount,
                keep ? 1 : 0,
                segment == nullptr ? "null" : segment);
        if (keep) {
            text += segmentText;
        }
    }

    std::string payload = language == nullptr ? "unknown" : language;
    payload += "\n";
    payload += text;
    return env->NewStringUTF(payload.c_str());
}
