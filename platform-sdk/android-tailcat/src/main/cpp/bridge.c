#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "tailcat.h"

#define JNI_METHOD(name) Java_com_hea_cli_tailcat_NativeTailcat_##name
#define UNUSED_CLASS (void)cls
#define CHUNK 65536

static void argument(JNIEnv *env) {
    jclass error = (*env)->FindClass(env, "java/lang/IllegalArgumentException");
    if (error) (*env)->ThrowNew(env, error, "invalid_native_argument");
}
static void oom(JNIEnv *env) {
    jclass error = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
    if (error) (*env)->ThrowNew(env, error, "native_buffer_allocation");
}
static jlongArray result(JNIEnv *env, int32_t status, tc_handle handle) {
    jlongArray array = (*env)->NewLongArray(env, 2);
    if (!array) { if (handle) tc_close(handle, NULL); return NULL; }
    jlong values[] = {status, (jlong)handle};
    (*env)->SetLongArrayRegion(env, array, 0, 2, values);
    if ((*env)->ExceptionCheck(env)) { if (handle) tc_close(handle, NULL); return NULL; }
    return array;
}
JNIEXPORT jint JNICALL JNI_METHOD(abiVersion)(JNIEnv *env, jclass cls) {
    (void)env; UNUSED_CLASS; return (jint)tc_abi_version();
}
JNIEXPORT jlongArray JNICALL JNI_METHOD(token)(JNIEnv *env, jclass cls, jlong nanos) {
    UNUSED_CLASS; tc_handle handle = 0;
    int32_t status = tc_token_new(nanos, &handle, NULL);
    return result(env, status, handle);
}
JNIEXPORT jint JNICALL JNI_METHOD(cancel)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env; UNUSED_CLASS; return tc_token_cancel((tc_handle)handle, NULL);
}
JNIEXPORT jint JNICALL JNI_METHOD(close)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env; UNUSED_CLASS; return tc_close((tc_handle)handle, NULL);
}
JNIEXPORT jlongArray JNICALL JNI_METHOD(client)(JNIEnv *env, jclass cls, jbyteArray config) {
    UNUSED_CLASS;
    if (!config) { argument(env); return NULL; }
    jsize size = (*env)->GetArrayLength(env, config);
    if (size < 1 || size > CHUNK) { argument(env); return NULL; }
    char *text = malloc((size_t)size + 1);
    if (!text) { oom(env); return NULL; }
    (*env)->GetByteArrayRegion(env, config, 0, size, (jbyte *)text);
    if ((*env)->ExceptionCheck(env)) { free(text); return NULL; }
    if (memchr(text, 0, size)) { free(text); argument(env); return NULL; }
    text[size] = 0;
    tc_handle handle = 0;
    int32_t status = tc_client_new(text, &handle, NULL);
    memset(text, 0, size); free(text);
    return result(env, status, handle);
}
JNIEXPORT jlongArray JNICALL JNI_METHOD(dial)(JNIEnv *env, jclass cls, jlong client, jlong token, jint port) {
    UNUSED_CLASS;
    if (port < 1 || port > 65535) { argument(env); return NULL; }
    tc_handle handle = 0;
    int32_t status = tc_client_dial((tc_handle)client, (tc_token)token, (uint16_t)port, TC_TCP, &handle, NULL);
    return result(env, status, handle);
}
JNIEXPORT jlong JNICALL JNI_METHOD(probePath)(JNIEnv *env, jclass cls, jlong client, jlong token, jbyteArray output) {
    UNUSED_CLASS;
    if (!output || (*env)->GetArrayLength(env, output) != 4096) { argument(env); return 0; }
    char *text = NULL;
    int32_t status = tc_client_disco_ping((tc_handle)client, (tc_token)token, &text, NULL);
    size_t count = 0;
    if (status == TC_OK) {
        count = text ? strnlen(text, 4097) : 0;
        if (!count || count > 4096) { tc_free(text); argument(env); return 0; }
        (*env)->SetByteArrayRegion(env, output, 0, (jsize)count, (const jbyte *)text);
    }
    tc_free(text);
    return (jlong)(((uint64_t)(uint32_t)status << 32) | (uint32_t)count);
}
static jlong transfer(JNIEnv *env, jlong connection, jlong token, jbyteArray array, jint offset, jint length, int reading) {
    if (!array) { argument(env); return 0; }
    jsize size = (*env)->GetArrayLength(env, array);
    if (length < 0 || length > CHUNK || offset < 0 || offset > size || length > size - offset) {
        argument(env); return 0;
    }
    // Never pin a JVM array while the synchronous Go call is blocked.
    void *buffer = malloc(length ? (size_t)length : 1);
    if (!buffer) { oom(env); return 0; }
    if (!reading && length) (*env)->GetByteArrayRegion(env, array, offset, length, buffer);
    if ((*env)->ExceptionCheck(env)) { free(buffer); return 0; }
    size_t count = 0;
    int32_t status = reading
        ? tc_conn_read((tc_handle)connection, (tc_token)token, buffer, length, &count, NULL)
        : tc_conn_write((tc_handle)connection, (tc_token)token, buffer, length, &count, NULL);
    if (count > (size_t)length) { free(buffer); argument(env); return 0; }
    if (reading && count) (*env)->SetByteArrayRegion(env, array, offset, (jsize)count, buffer);
    free(buffer);
    return (jlong)(((uint64_t)(uint32_t)status << 32) | (uint32_t)count);
}
JNIEXPORT jlong JNICALL JNI_METHOD(read)(JNIEnv *env, jclass cls, jlong connection, jlong token, jbyteArray bytes, jint offset, jint length) {
    UNUSED_CLASS; return transfer(env, connection, token, bytes, offset, length, 1);
}
JNIEXPORT jlong JNICALL JNI_METHOD(write)(JNIEnv *env, jclass cls, jlong connection, jlong token, jbyteArray bytes, jint offset, jint length) {
    UNUSED_CLASS; return transfer(env, connection, token, bytes, offset, length, 0);
}
JNIEXPORT jint JNICALL JNI_METHOD(closeWrite)(JNIEnv *env, jclass cls, jlong connection, jlong token) {
    (void)env; UNUSED_CLASS; return tc_conn_close_write((tc_handle)connection, (tc_token)token, NULL);
}
