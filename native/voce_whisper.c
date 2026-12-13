#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>
#include "whisper.h"

#define TAG "VoceWhisper"

static void quiet_log(enum ggml_log_level level, const char *text, void *user) {
    (void) user;
    if (level >= GGML_LOG_LEVEL_WARN) __android_log_write(ANDROID_LOG_WARN, TAG, text);
}

JNIEXPORT jlong JNICALL Java_it_voce_Whisper_init(JNIEnv *env, jclass cls, jstring path) {
    (void) cls;
    whisper_log_set(quiet_log, NULL);
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    struct whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    cp.flash_attn = true;
    struct whisper_context *ctx = whisper_init_from_file_with_params(p, cp);
    (*env)->ReleaseStringUTFChars(env, path, p);
    return (jlong) (intptr_t) ctx;
}

JNIEXPORT void JNICALL Java_it_voce_Whisper_free(JNIEnv *env, jclass cls, jlong handle) {
    (void) env; (void) cls;
    if (handle) whisper_free((struct whisper_context *) (intptr_t) handle);
}

JNIEXPORT jstring JNICALL Java_it_voce_Whisper_transcribe(JNIEnv *env, jclass cls, jlong handle,
        jfloatArray samples, jint threads, jint audioCtx, jint beam, jstring prompt, jstring lang) {
    (void) cls;
    struct whisper_context *ctx = (struct whisper_context *) (intptr_t) handle;
    if (!ctx) return (*env)->NewStringUTF(env, "");

    struct whisper_full_params p = whisper_full_default_params(beam > 1 ? WHISPER_SAMPLING_BEAM_SEARCH : WHISPER_SAMPLING_GREEDY);
    if (beam > 1) p.beam_search.beam_size = beam;
    const char *pr = prompt ? (*env)->GetStringUTFChars(env, prompt, NULL) : NULL;
    const char *lg = (*env)->GetStringUTFChars(env, lang, NULL);
    p.n_threads = threads;
    p.language = lg;
    p.detect_language = false;
    p.translate = false;
    p.no_context = true;
    p.no_timestamps = true;
    p.single_segment = false;
    p.print_progress = false;
    p.print_realtime = false;
    p.print_special = false;
    p.print_timestamps = false;
    p.suppress_blank = true;
    p.suppress_nst = true;
    p.audio_ctx = audioCtx;
    p.initial_prompt = pr;

    jsize n = (*env)->GetArrayLength(env, samples);
    jfloat *data = (*env)->GetFloatArrayElements(env, samples, NULL);
    int rc = whisper_full(ctx, p, data, n);
    (*env)->ReleaseFloatArrayElements(env, samples, data, JNI_ABORT);

    size_t cap = 4096, len = 0;
    char *out = malloc(cap);
    out[0] = 0;
    if (rc == 0) {
        int segs = whisper_full_n_segments(ctx);
        for (int i = 0; i < segs; i++) {
            const char *t = whisper_full_get_segment_text(ctx, i);
            size_t tl = strlen(t);
            while (len + tl + 1 > cap) { cap *= 2; out = realloc(out, cap); }
            memcpy(out + len, t, tl);
            len += tl;
            out[len] = 0;
        }
    } else {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "whisper_full failed: %d", rc);
    }
    if (pr) (*env)->ReleaseStringUTFChars(env, prompt, pr);
    (*env)->ReleaseStringUTFChars(env, lang, lg);
    jstring r = (*env)->NewStringUTF(env, out);
    free(out);
    return r;
}
