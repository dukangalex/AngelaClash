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
