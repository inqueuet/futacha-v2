#include "FutachaVoicevox.h"
#include <jni.h>
#include <stdlib.h>
#include <string.h>

#define JNI(name) Java_com_valoser_futacha_shared_audio_voicevox_VoicevoxNative_##name
/* Gemini 12-07 (whole-code audit, UI-01): FindClass can fail (out of memory); its own exception is then pending, and
 * ThrowNew with a NULL class is illegal JNI (CheckJNI aborts). */
static void throw_new(JNIEnv *env, const char *class_name, const char *message) {
    jclass type = (*env)->FindClass(env, class_name);
    if (type) { (*env)->ThrowNew(env, type, message); (*env)->DeleteLocalRef(env, type); }
}
static void fail(JNIEnv *env) { throw_new(env, "java/io/IOException", futacha_voice_error()); }
/* Audit 31: the sizes are checked here too, before the engine is reached, not only by the Kotlin callers.
 * A read-aloud chunk is a sentence and its query a few kilobytes, so these leave a wide margin. */
#define FUTACHA_VOICE_MAX_TEXT_BYTES (1 << 20)
#define FUTACHA_VOICE_MAX_QUERY_BYTES (4 << 20)
#define FUTACHA_VOICE_MAX_WAV_BYTES (16 << 20)
static void refuse(JNIEnv *env, const char *message) { throw_new(env, "java/io/IOException", message); }
/* True (with an IOException pending) when the session or the input cannot be handed to the engine. */
static int refused(JNIEnv *env, jlong handle, jbyteArray bytes, jsize limit) {
    if (!bytes) { refuse(env, "Voice input is missing"); return 1; }
    if ((*env)->GetArrayLength(env, bytes) > limit) { refuse(env, "入力が長すぎます"); return 1; }
    if (!handle) { refuse(env, "Voice session is closed"); return 1; }
    return 0;
}
/* Java's GetStringUTFChars is modified UTF-8, so text/query payloads cross as UTF-8 bytes. */
static char *utf8(JNIEnv *env, jbyteArray bytes) {
    jsize length = (*env)->GetArrayLength(env, bytes);
    char *text = malloc((size_t)length + 1);
    if (!text) { throw_new(env, "java/lang/OutOfMemoryError", "Voice input"); return NULL; }
    (*env)->GetByteArrayRegion(env, bytes, 0, length, (jbyte *)text);
    text[length] = 0;
    return text;
}
JNIEXPORT jlong JNICALL JNI(open)(JNIEnv *env, jobject self, jstring core, jstring runtime, jstring dictionary, jstring model, jint threads) {
    if (!core || !runtime || !dictionary || !model) { refuse(env, "Voice files are missing"); return 0; }
    /* One at a time (Gemini 12-07, UI-01): after a failed call an OutOfMemoryError is pending, and calling
     * GetStringUTFChars again with it pending is illegal JNI. */
    const char *a = NULL, *b = NULL, *c = NULL, *d = NULL;
    a = (*env)->GetStringUTFChars(env, core, NULL);
    if (a) b = (*env)->GetStringUTFChars(env, runtime, NULL);
    if (b) c = (*env)->GetStringUTFChars(env, dictionary, NULL);
    if (c) d = (*env)->GetStringUTFChars(env, model, NULL);
    if (!a || !b || !c || !d) {
        /* Out of memory (audit 30): an OutOfMemoryError is pending; release only what was obtained. */
        if (a) (*env)->ReleaseStringUTFChars(env, core, a);
        if (b) (*env)->ReleaseStringUTFChars(env, runtime, b);
        if (c) (*env)->ReleaseStringUTFChars(env, dictionary, c);
        if (d) (*env)->ReleaseStringUTFChars(env, model, d);
        return 0;
    }
    FutachaVoiceSession *session = NULL;
    int status = futacha_voice_open(a, b, c, d, (unsigned)threads, &session);
    (*env)->ReleaseStringUTFChars(env, core, a); (*env)->ReleaseStringUTFChars(env, runtime, b);
    (*env)->ReleaseStringUTFChars(env, dictionary, c); (*env)->ReleaseStringUTFChars(env, model, d);
    if (status) fail(env);
    return (jlong)(intptr_t)session;
}
JNIEXPORT jbyteArray JNICALL JNI(query)(JNIEnv *env, jobject self, jlong handle, jbyteArray bytes) {
    if (refused(env, handle, bytes, FUTACHA_VOICE_MAX_TEXT_BYTES)) return NULL;
    char *text = utf8(env, bytes), *json = NULL;
    if (!text) return NULL;
    int status = futacha_voice_query((FutachaVoiceSession *)(intptr_t)handle, text, &json); free(text);
    /* Empty bytes mark a text-analysis failure; successful queries are nonempty JSON.
     * Kotlin constructs the typed exception, avoiding a reflective class name under R8. */
    if (status == FUTACHA_VOICE_TEXT_ANALYSIS_ERROR) return (*env)->NewByteArray(env, 0);
    if (status) { fail(env); return NULL; }
    size_t length = strlen(json);
    if (length > FUTACHA_VOICE_MAX_QUERY_BYTES) { futacha_voice_json_free(json); refuse(env, "音声の問い合わせが大きすぎます"); return NULL; }
    jbyteArray output = (*env)->NewByteArray(env, (jsize)length);
    if (output) (*env)->SetByteArrayRegion(env, output, 0, (jsize)length, (jbyte *)json);
    futacha_voice_json_free(json);
    return output;
}
JNIEXPORT jbyteArray JNICALL JNI(synthesize)(JNIEnv *env, jobject self, jlong handle, jbyteArray bytes) {
    if (refused(env, handle, bytes, FUTACHA_VOICE_MAX_QUERY_BYTES)) return NULL;
    char *query = utf8(env, bytes); uint8_t *wav = NULL; size_t length = 0;
    if (!query) return NULL;
    int status = futacha_voice_synthesis((FutachaVoiceSession *)(intptr_t)handle, query, &wav, &length); free(query);
    if (status) { fail(env); return NULL; }
    if (length > FUTACHA_VOICE_MAX_WAV_BYTES) { futacha_voice_wav_free(wav); refuse(env, "音声が長すぎます"); return NULL; }
    jbyteArray output = (*env)->NewByteArray(env, (jsize)length);
    if (output) (*env)->SetByteArrayRegion(env, output, 0, (jsize)length, (jbyte *)wav);
    futacha_voice_wav_free(wav);
    return output;
}
JNIEXPORT void JNICALL JNI(close)(JNIEnv *env, jobject self, jlong handle) { futacha_voice_close((FutachaVoiceSession *)(intptr_t)handle); }
