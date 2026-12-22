#include <jni.h>
#include <string>
#include "whisper.h"

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_example_aikeyboard_WhisperEngine_nativeInit(JNIEnv *env, jobject, jstring path) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    whisper_context *ctx = whisper_init_from_file_with_params(p, cp);
    env->ReleaseStringUTFChars(path, p);
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL
Java_com_example_aikeyboard_WhisperEngine_nativeFree(JNIEnv *, jobject, jlong h) {
    if (h != 0) whisper_free(reinterpret_cast<whisper_context *>(h));
}

JNIEXPORT jbyteArray JNICALL
Java_com_example_aikeyboard_WhisperEngine_nativeTranscribe(JNIEnv *env, jobject, jlong h,
                                                           jfloatArray audio, jstring lang,
                                                           jstring prompt, jint threads,
                                                           jint audioCtx, jboolean fast, jboolean beam) {
    auto *ctx = reinterpret_cast<whisper_context *>(h);
    jsize n = env->GetArrayLength(audio);
    jfloat *data = env->GetFloatArrayElements(audio, nullptr);
    const char *l = env->GetStringUTFChars(lang, nullptr);
    const char *p = env->GetStringUTFChars(prompt, nullptr);

    whisper_full_params wp = whisper_full_default_params(
        beam ? WHISPER_SAMPLING_BEAM_SEARCH : WHISPER_SAMPLING_GREEDY);
    if (beam) wp.beam_search.beam_size = 5;
    wp.print_realtime = false;
    wp.print_progress = false;
    wp.print_timestamps = false;
    wp.print_special = false;
    wp.translate = false;
    wp.language = l;               // "uk", "en" або "auto"
    wp.n_threads = threads;
    wp.no_context = true;
    wp.suppress_blank = true;
    wp.initial_prompt = p;         // підказка: стиль, імена, терміни
    wp.audio_ctx = audioCtx;       // 0 = повне вікно 30 с
    if (fast) {
        wp.temperature_inc = 0.0f; // без повторних спроб декодування
        wp.greedy.best_of = 1;
    }

    std::string out;
    if (whisper_full(ctx, wp, data, n) == 0) {
        int segs = whisper_full_n_segments(ctx);
        for (int i = 0; i < segs; i++) out += whisper_full_get_segment_text(ctx, i);
    }

    env->ReleaseStringUTFChars(prompt, p);
    env->ReleaseStringUTFChars(lang, l);
    env->ReleaseFloatArrayElements(audio, data, JNI_ABORT);

    jbyteArray res = env->NewByteArray(static_cast<jsize>(out.size()));
    env->SetByteArrayRegion(res, 0, static_cast<jsize>(out.size()),
                            reinterpret_cast<const jbyte *>(out.data()));
    return res;
}

}
