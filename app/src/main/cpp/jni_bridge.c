#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "angelaclash_rule_match.h"

/* JNI bridge to the Rust rule-matching module (angelaclash-core).
 * Fallback contract: acrm_load returning NULL with an "unsupported:"
 * error means the host must use the Go engine for the whole rule set. */

JNIEXPORT jlong JNICALL
Java_io_chainbox_clash_RuleMatch_nativeLoad(JNIEnv *env, jobject thiz, jstring configJson) {
    const char *json = (*env)->GetStringUTFChars(env, configJson, NULL);
    if (!json) return 0;
    acrm_rule_set *set = acrm_load(json);
    (*env)->ReleaseStringUTFChars(env, configJson, json);
    return (jlong)(intptr_t)set;
}

JNIEXPORT jstring JNICALL
Java_io_chainbox_clash_RuleMatch_nativeLastError(JNIEnv *env, jobject thiz) {
    return (*env)->NewStringUTF(env, acrm_last_error());
}

JNIEXPORT jstring JNICALL
Java_io_chainbox_clash_RuleMatch_nativeVersion(JNIEnv *env, jobject thiz) {
    return (*env)->NewStringUTF(env, acrm_version());
}

/* Returns "index|target", "-1|" for no match, "-2|" for bad input. */
JNIEXPORT jstring JNICALL
Java_io_chainbox_clash_RuleMatch_nativeMatch(JNIEnv *env, jobject thiz, jlong handle, jstring queryJson) {
    const char *json = (*env)->GetStringUTFChars(env, queryJson, NULL);
    if (!json) return (*env)->NewStringUTF(env, "-2|");
    char target[256];
    target[0] = '\0';
    int idx = acrm_match((const acrm_rule_set *)(intptr_t)handle, json, target, sizeof(target));
    (*env)->ReleaseStringUTFChars(env, queryJson, json);
    char out[320];
    snprintf(out, sizeof(out), "%d|%s", idx, target);
    return (*env)->NewStringUTF(env, out);
}

JNIEXPORT jint JNICALL
Java_io_chainbox_clash_RuleMatch_nativeRuleCount(JNIEnv *env, jobject thiz, jlong handle) {
    return (jint)acrm_rule_count((const acrm_rule_set *)(intptr_t)handle);
}

JNIEXPORT void JNICALL
Java_io_chainbox_clash_RuleMatch_nativeFree(JNIEnv *env, jobject thiz, jlong handle) {
    acrm_free((acrm_rule_set *)(intptr_t)handle);
}

/* JNI bridge to the Go mihomo core (core-go, libclash_core.so).
 * Contract: core-go/README.md. Start blocks until listeners are up;
 * call from a worker thread. The core dups the TUN fd. */
extern const char *clash_core_version(void);
extern int clash_core_start(const char *config_path, const char *home_dir, int tun_fd);
extern int clash_core_stop(void);
extern int clash_core_is_running(void);
extern const char *clash_core_last_error(void);
extern int clash_core_delay_test(const char *name, const char *url, int timeout_ms);
extern int clash_core_traffic(long long *up_bps, long long *down_bps);

JNIEXPORT jstring JNICALL
Java_io_chainbox_clash_GoCore_nativeVersion(JNIEnv *env, jobject thiz) {
    return (*env)->NewStringUTF(env, clash_core_version());
}

JNIEXPORT jint JNICALL
Java_io_chainbox_clash_GoCore_nativeStart(JNIEnv *env, jobject thiz,
                                          jstring configPath, jstring homeDir, jint tunFd) {
    const char *cfg = (*env)->GetStringUTFChars(env, configPath, NULL);
    const char *home = (*env)->GetStringUTFChars(env, homeDir, NULL);
    if (!cfg || !home) return -1;
    int rc = clash_core_start(cfg, home, (int)tunFd);
    (*env)->ReleaseStringUTFChars(env, configPath, cfg);
    (*env)->ReleaseStringUTFChars(env, homeDir, home);
    return (jint)rc;
}

JNIEXPORT jint JNICALL
Java_io_chainbox_clash_GoCore_nativeStop(JNIEnv *env, jobject thiz) {
    return (jint)clash_core_stop();
}

JNIEXPORT jboolean JNICALL
Java_io_chainbox_clash_GoCore_nativeIsRunning(JNIEnv *env, jobject thiz) {
    return clash_core_is_running() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_io_chainbox_clash_GoCore_nativeLastError(JNIEnv *env, jobject thiz) {
    return (*env)->NewStringUTF(env, clash_core_last_error());
}

JNIEXPORT jint JNICALL
Java_io_chainbox_clash_GoCore_nativeDelayTest(JNIEnv *env, jobject thiz,
                                              jstring name, jstring url, jint timeoutMs) {
    const char *n = (*env)->GetStringUTFChars(env, name, NULL);
    const char *u = (*env)->GetStringUTFChars(env, url, NULL);
    if (!n || !u) return -1;
    int rc = clash_core_delay_test(n, u, (int)timeoutMs);
    (*env)->ReleaseStringUTFChars(env, name, n);
    (*env)->ReleaseStringUTFChars(env, url, u);
    return (jint)rc;
}

/* Returns long[2] {upBps, downBps}, or null when the core is not running. */
JNIEXPORT jlongArray JNICALL
Java_io_chainbox_clash_GoCore_nativeTraffic(JNIEnv *env, jobject thiz) {
    long long up = 0, down = 0;
    if (clash_core_traffic(&up, &down) != 0) return NULL;
    jlongArray out = (*env)->NewLongArray(env, 2);
    if (!out) return NULL;
    jlong vals[2] = {(jlong)up, (jlong)down};
    (*env)->SetLongArrayRegion(env, out, 0, 2, vals);
    return out;
}
