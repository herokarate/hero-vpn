/* JNI glue: com.auravpn.app.tuic.TuicNative <-> C ABI (include/herotuic.h).
 * Compiled into libherotuic.so by cgo on Android only; empty elsewhere so
 * `go build ./...` / `go vet ./...` work on Linux without JDK headers. */
#if defined(__ANDROID__)

#include <jni.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>

typedef int (*hero_tuic_protect_fn)(int fd, void *ctx);
extern char *hero_tuic_start(const char *config_json,
                             hero_tuic_protect_fn protect, void *protect_ctx);
extern void hero_tuic_stop(void);
extern char *hero_tuic_status(void);
extern const char *hero_tuic_version(void);
extern void hero_tuic_free(char *p);

/* Protect callback context. Go may call protect() from arbitrary native
 * threads while Kotlin calls stop()/start() on another thread, so the
 * global ref is reference-counted: release only marks it dead, the last
 * in-flight callback (or release itself, if none) deletes the ref. */
typedef struct {
    jobject callback; /* global ref */
    int refs;         /* in-flight protect calls */
    int dead;
} ProtectCtx;

static JavaVM *g_vm = NULL;
static jclass g_callback_class = NULL; /* global ref, TuicNative$ProtectCallback */
static jmethodID g_protect_mid = NULL;
static pthread_mutex_t g_mu = PTHREAD_MUTEX_INITIALIZER;
static ProtectCtx *g_current = NULL;

/* Caller must hold g_mu. env must be valid on the calling thread. */
static void maybe_destroy_locked(JNIEnv *env, ProtectCtx *ctx) {
    if (ctx != NULL && ctx->dead && ctx->refs == 0) {
        if (ctx->callback != NULL) {
            (*env)->DeleteGlobalRef(env, ctx->callback);
        }
        free(ctx);
    }
}

static void release_ctx(JNIEnv *env, ProtectCtx *ctx) {
    if (ctx == NULL) return;
    pthread_mutex_lock(&g_mu);
    ctx->dead = 1;
    maybe_destroy_locked(env, ctx);
    pthread_mutex_unlock(&g_mu);
}

static int protect_trampoline(int fd, void *opaque) {
    ProtectCtx *ctx = (ProtectCtx *)opaque;
    if (ctx == NULL || g_vm == NULL) return 0;

    pthread_mutex_lock(&g_mu);
    if (ctx->dead) {
        pthread_mutex_unlock(&g_mu);
        return 0;
    }
    ctx->refs++;
    jobject callback = ctx->callback;
    pthread_mutex_unlock(&g_mu);

    JNIEnv *env = NULL;
    int attached = 0;
    jint rc = (*g_vm)->GetEnv(g_vm, (void **)&env, JNI_VERSION_1_6);
    if (rc == JNI_EDETACHED) {
        if ((*g_vm)->AttachCurrentThread(g_vm, &env, NULL) != JNI_OK) {
            env = NULL;
        } else {
            attached = 1;
        }
    }
    int ok = 0;
    if (env != NULL && callback != NULL && g_protect_mid != NULL) {
        ok = (*env)->CallBooleanMethod(env, callback, g_protect_mid, (jint)fd)
                 ? 1 : 0;
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            ok = 0;
        }
    }

    pthread_mutex_lock(&g_mu);
    ctx->refs--;
    if (env != NULL) maybe_destroy_locked(env, ctx);
    pthread_mutex_unlock(&g_mu);

    if (attached) (*g_vm)->DetachCurrentThread(g_vm);
    return ok;
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)reserved;
    g_vm = vm;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }
    /* JNI_OnLoad runs via System.loadLibrary, so FindClass sees the app
     * class loader. Cache the interface + method for protect threads. */
    jclass cls = (*env)->FindClass(
        env, "com/auravpn/app/tuic/TuicNative$ProtectCallback");
    if (cls != NULL) {
        g_callback_class = (jclass)(*env)->NewGlobalRef(env, cls);
        (*env)->DeleteLocalRef(env, cls);
        if (g_callback_class != NULL) {
            g_protect_mid = (*env)->GetMethodID(env, g_callback_class,
                                                "protect", "(I)Z");
        }
    }
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    return JNI_VERSION_1_6;
}

/* String? start(String configJson, ProtectCallback protect)
 * null = success, otherwise a secret-free error message. */
JNIEXPORT jstring JNICALL
Java_com_auravpn_app_tuic_TuicNative_start(JNIEnv *env, jobject thiz,
                                           jstring config_json,
                                           jobject protect) {
    (void)thiz;
    if (config_json == NULL) {
        return (*env)->NewStringUTF(env, "configJson is null");
    }
    ProtectCtx *ctx = NULL;
    if (protect != NULL) {
        if (g_protect_mid == NULL) {
            return (*env)->NewStringUTF(
                env, "ProtectCallback.protect(int) not found");
        }
        ctx = (ProtectCtx *)calloc(1, sizeof(ProtectCtx));
        if (ctx == NULL) return (*env)->NewStringUTF(env, "out of memory");
        ctx->callback = (*env)->NewGlobalRef(env, protect);
        if (ctx->callback == NULL) {
            free(ctx);
            if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
            return (*env)->NewStringUTF(env, "out of memory");
        }
    }

    /* Stop the previous engine before releasing its callback context, so
     * no protect call can race the global-ref deletion. */
    pthread_mutex_lock(&g_mu);
    ProtectCtx *old = g_current;
    g_current = ctx;
    pthread_mutex_unlock(&g_mu);
    hero_tuic_stop();
    release_ctx(env, old);

    const char *json = (*env)->GetStringUTFChars(env, config_json, NULL);
    if (json == NULL) {
        pthread_mutex_lock(&g_mu);
        if (g_current == ctx) g_current = NULL;
        pthread_mutex_unlock(&g_mu);
        release_ctx(env, ctx);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        return (*env)->NewStringUTF(env, "out of memory");
    }
    char *err = hero_tuic_start(json, ctx ? protect_trampoline : NULL, ctx);
    (*env)->ReleaseStringUTFChars(env, config_json, json);

    if (err == NULL) return NULL; /* success */
    jstring result = (*env)->NewStringUTF(env, err);
    hero_tuic_free(err);
    pthread_mutex_lock(&g_mu);
    if (g_current == ctx) g_current = NULL;
    pthread_mutex_unlock(&g_mu);
    release_ctx(env, ctx);
    return result;
}

JNIEXPORT void JNICALL
Java_com_auravpn_app_tuic_TuicNative_stop(JNIEnv *env, jobject thiz) {
    (void)thiz;
    hero_tuic_stop();
    pthread_mutex_lock(&g_mu);
    ProtectCtx *old = g_current;
    g_current = NULL;
    pthread_mutex_unlock(&g_mu);
    release_ctx(env, old);
}

JNIEXPORT jstring JNICALL
Java_com_auravpn_app_tuic_TuicNative_statusJson(JNIEnv *env, jobject thiz) {
    (void)thiz;
    char *status = hero_tuic_status();
    jstring result = (*env)->NewStringUTF(env, status ? status : "{}");
    hero_tuic_free(status);
    return result;
}

JNIEXPORT jstring JNICALL
Java_com_auravpn_app_tuic_TuicNative_version(JNIEnv *env, jobject thiz) {
    (void)thiz;
    return (*env)->NewStringUTF(env, hero_tuic_version());
}

#endif /* __ANDROID__ */
