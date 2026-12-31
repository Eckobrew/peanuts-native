#define _GNU_SOURCE
#include <android/log.h>
#include <android/native_window_jni.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <pthread.h>
#include <sched.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/inotify.h>
#include <sys/prctl.h>
#include <time.h>
#include <ucontext.h>
#include <unistd.h>

#include "input_android.h"
#include "vk_android.h"

#define TAG "plza"
#define HOST_STACK (8u << 20)

int nxhost_main(int argc, char **argv);

#pragma weak nxhost_env_changed
void nxhost_env_changed(void);
#pragma weak nxhost_input_env_changed
#pragma weak nxhost_set_window
#pragma weak nxhost_prewarm_progress
#pragma weak nxhost_prewarm_skip
void nxhost_prewarm_skip(void);
#pragma weak nxhost_warm_status
int nxhost_warm_status(void);
#pragma weak nxhost_input_device_added
#pragma weak nxhost_input_device_removed
#pragma weak nxhost_input_device_player
#pragma weak nxhost_input_device_setup
#pragma weak nxhost_input_key
#pragma weak nxhost_input_axes
#pragma weak nxhost_input_motion
#pragma weak nxhost_input_touch
#pragma weak nxhost_input_touch2
#pragma weak nxhost_touch_tune
#pragma weak nxhost_touch_invert
#pragma weak nxhost_touch_layout
#pragma weak nxhost_touch_controls_enable
#pragma weak nxhost_touch_controls_set
#pragma weak nxhost_touch_dpad_shape
#pragma weak nxhost_touch_controls_state
#pragma weak nxhost_motion_start
#pragma weak nxhost_motion_stop
#pragma weak nxhost_motion_rotation
#pragma weak nxhost_motion_sens
void nxhost_motion_sens(float factor);
#pragma weak nxhost_lifecycle
#pragma weak nxhost_paused
#pragma weak nxhost_audio_interrupt
#pragma weak nxhost_audio_route_changed
#pragma weak nxhost_presentation_deadline_set
#pragma weak nxhost_fps
#pragma weak nxhost_fps_cap_set
#pragma weak nxhost_fps_limit_set
void nxhost_fps_limit_set(int fps);
#pragma weak nxhost_framegen_set
#pragma weak nxhost_framegen_request
#pragma weak nxhost_framegen_status
#pragma weak nxhost_framegen_backend
#pragma weak nxhost_framegen_backend_set
#pragma weak nxhost_rumble_callback
#pragma weak nxhost_rumble_route
#pragma weak nxhost_text_input_callback

static int g_log_fd = -1;
static char g_log_path[1024];

static void log_wait(int in) {
    if (in >= 0) {
        char ev[512];
        if (read(in, ev, sizeof ev) > 0 || errno == EINTR) return;
    }
    struct timespec ts = {0, 20000000};
    nanosleep(&ts, NULL);
}

static void *logcat_tail(void *p) {
    (void)p;
    prctl(PR_SET_NAME, "plzalog");
    int fd = open(g_log_path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return NULL;
    int in = inotify_init1(IN_CLOEXEC);
    if (in >= 0 && inotify_add_watch(in, g_log_path, IN_MODIFY) < 0) {
        close(in);
        in = -1;
    }
    char buf[8192];
    size_t have = 0;
    for (;;) {
        ssize_t n = read(fd, buf + have, sizeof buf - 1 - have);
        if (n <= 0) { log_wait(in); continue; }
        have += (size_t)n;
        buf[have] = 0;
        char *s = buf, *e;
        while ((e = memchr(s, '\n', have - (size_t)(s - buf)))) {
            *e = 0;
            int prio = strstr(s, "FATAL") || strstr(s, "CRASH") ? ANDROID_LOG_ERROR
                     : strstr(s, "[RED]") ? ANDROID_LOG_WARN : ANDROID_LOG_INFO;
            __android_log_write(prio, TAG, s);
            s = e + 1;
        }
        have -= (size_t)(s - buf);
        if (have == sizeof buf - 1) {
            __android_log_write(ANDROID_LOG_INFO, TAG, buf);
            have = 0;
        } else {
            memmove(buf, s, have);
        }
    }
    return NULL;
}

static int log_open(const char *path) {
    if (g_log_fd >= 0) return 0;
    snprintf(g_log_path, sizeof g_log_path, "%s", path);
    g_log_fd = open(path, O_WRONLY | O_CREAT | O_TRUNC | O_APPEND | O_CLOEXEC, 0644);
    if (g_log_fd < 0) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "cannot open log %s: %s", path, strerror(errno));
        return -1;
    }
    fflush(stdout);
    fflush(stderr);
    dup2(g_log_fd, 1);
    dup2(g_log_fd, 2);
    setvbuf(stdout, NULL, _IOLBF, 0);
    setvbuf(stderr, NULL, _IONBF, 0);
    pthread_t t;
    if (!pthread_create(&t, NULL, logcat_tail, NULL)) pthread_detach(t);
    return 0;
}

static char g_exit_path[1024];
static _Atomic int g_exit_written;
static struct sigaction g_exit_prev[NSIG];
static const int g_exit_sigs[] = {SIGSEGV, SIGBUS, SIGILL, SIGTRAP, SIGABRT, SIGFPE};

static size_t rec_str(char *b, size_t n, const char *s) {
    while (*s) b[n++] = *s++;
    return n;
}

static size_t rec_num(char *b, size_t n, unsigned long long v, int hex) {
    char t[24];
    int k = 0;
    if (hex) {
        n = rec_str(b, n, "0x");
        do { t[k++] = "0123456789abcdef"[v & 15]; v >>= 4; } while (v);
    } else {
        do { t[k++] = (char)('0' + v % 10); v /= 10; } while (v);
    }
    while (k) b[n++] = t[--k];
    return n;
}

static void exit_append(const char *text, size_t len) {
    if (!g_exit_path[0]) return;
    int fd = open(g_exit_path, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
    if (fd < 0) return;
    if (write(fd, text, len) < 0) {}
    close(fd);
}

static void on_exit_signal(int sig, siginfo_t *si, void *uc_) {
    if (!atomic_exchange(&g_exit_written, 1)) {
        char b[160];
        size_t n = 0;
        n = rec_str(b, n, "state=native\nsig=");
        n = rec_num(b, n, (unsigned)sig, 0);
        n = rec_str(b, n, "\naddr=");
        n = rec_num(b, n, (unsigned long long)(uintptr_t)si->si_addr, 1);
#if defined(__aarch64__)
        n = rec_str(b, n, "\npc=");
        n = rec_num(b, n, (unsigned long long)((ucontext_t *)uc_)->uc_mcontext.pc, 1);
#endif
        n = rec_str(b, n, "\n");
        exit_append(b, n);
    }
    sigaction(sig, &g_exit_prev[sig], NULL);
    if (sig == SIGSEGV || sig == SIGBUS || sig == SIGILL || sig == SIGTRAP || sig == SIGFPE) return;
    sigset_t un;
    sigemptyset(&un);
    sigaddset(&un, sig);
    pthread_sigmask(SIG_UNBLOCK, &un, NULL);
    raise(sig);
}

static void exit_record_install(const char *path) {
    if (!path || !*path || g_exit_path[0]) return;
    snprintf(g_exit_path, sizeof g_exit_path, "%s", path);
    struct sigaction sa = {.sa_sigaction = on_exit_signal, .sa_flags = SA_SIGINFO | SA_ONSTACK};
    sigemptyset(&sa.sa_mask);
    for (size_t i = 0; i < sizeof g_exit_sigs / sizeof *g_exit_sigs; i++) {
        sigaction(g_exit_sigs[i], &sa, &g_exit_prev[g_exit_sigs[i]]);
    }
}

static char *jstr(JNIEnv *env, jstring s) {
    if (!s) return strdup("");
    const char *c = (*env)->GetStringUTFChars(env, s, NULL);
    char *r = strdup(c ? c : "");
    if (c) (*env)->ReleaseStringUTFChars(env, s, c);
    return r;
}

static jbyteArray jbytes(JNIEnv *env, const char *s) {
    jsize n = (jsize)strlen(s);
    jbyteArray a = (*env)->NewByteArray(env, n);
    if (a && n) (*env)->SetByteArrayRegion(env, a, 0, n, (const jbyte *)s);
    return a;
}

static JavaVM *g_vm;
static jclass g_ti_class;
static jmethodID g_ti_ask;

typedef struct {
    const char *title, *sub, *guide, *initial;
    int max_chars, min_chars;
    char *out;
    int out_cap, ok;
} text_req;

static void *text_input_thread(void *p) {
    text_req *q = p;
    JNIEnv *env = NULL;
    JavaVMAttachArgs a = {JNI_VERSION_1_6, "plzakeyboard", NULL};
    if ((*g_vm)->AttachCurrentThread(g_vm, &env, &a) != JNI_OK) return NULL;
    jbyteArray t = jbytes(env, q->title), s = jbytes(env, q->sub), g = jbytes(env, q->guide), i = jbytes(env, q->initial);
    jbyteArray r = (*env)->CallStaticObjectMethod(env, g_ti_class, g_ti_ask, t, s, g, i, (jint)q->max_chars, (jint)q->min_chars);
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); r = NULL; }
    if (r && q->out_cap > 0) {
        jsize n = (*env)->GetArrayLength(env, r);
        if (n > q->out_cap - 1) n = q->out_cap - 1;
        (*env)->GetByteArrayRegion(env, r, 0, n, (jbyte *)q->out);
        q->out[n] = 0;
        q->ok = 1;
    }
    (*g_vm)->DetachCurrentThread(g_vm);
    return NULL;
}

static int text_input(void *ctx, const char *title, const char *sub, const char *guide, const char *initial,
                      int max_chars, int min_chars, char *out, int out_cap) {
    (void)ctx;
    text_req q = {title, sub, guide, initial, max_chars, min_chars, out, out_cap, 0};
    pthread_t t;
    if (pthread_create(&t, NULL, text_input_thread, &q)) return 0;
    pthread_join(t, NULL);
    return q.ok;
}

static void text_input_setup(JNIEnv *env) {
    if (!nxhost_text_input_callback) return;
    jclass k = (*env)->FindClass(env, "com/plza/recomp/GameActivity");
    jmethodID m = k ? (*env)->GetStaticMethodID(env, k, "askTextInput", "([B[B[B[BII)[B") : NULL;
    if (!m || (!g_vm && (*env)->GetJavaVM(env, &g_vm) != JNI_OK)) {
        (*env)->ExceptionClear(env);
        return;
    }
    g_ti_class = (*env)->NewGlobalRef(env, k);
    g_ti_ask = m;
    nxhost_text_input_callback(text_input, NULL);
}

static ANativeWindow *g_window;
static pthread_mutex_t g_win_mu = PTHREAD_MUTEX_INITIALIZER;
static int g_win_ready;

static struct { int argc; char **argv; } g_run;
static _Atomic int g_started;

static void *host_thread(void *p) {
    (void)p;
    prctl(PR_SET_NAME, "nxhost");
    fprintf(stderr, "[plza] nxhost_main starting (%u MiB stack)\n", HOST_STACK >> 20);
    int rc = nxhost_main(g_run.argc, g_run.argv);
    fprintf(stderr, "[plza] nxhost_main returned %d\n", rc);
    if (!atomic_exchange(&g_exit_written, 1)) {
        char b[48];
        size_t n = rec_str(b, 0, "state=host_exit\nrc=");
        if (rc < 0) { b[n++] = '-'; n = rec_num(b, n, (unsigned long long)-(long long)rc, 0); }
        else n = rec_num(b, n, (unsigned)rc, 0);
        b[n++] = '\n';
        exit_append(b, n);
    }
    struct timespec ts = {0, 300000000};
    nanosleep(&ts, NULL);
    _exit(rc);
}

JNIEXPORT jint JNICALL Java_com_plza_recomp_NativeHost_start(JNIEnv *env, jclass cls, jobjectArray args, jobjectArray envs, jstring log, jstring cwd) {
    (void)cls;
    if (atomic_exchange(&g_started, 1)) return -1;
    char *lp = jstr(env, log);
    int lr = log_open(lp);
    free(lp);
    if (lr) return -2;
    for (jsize i = 0, n = (*env)->GetArrayLength(env, envs); i < n; i++) {
        char *kv = jstr(env, (jstring)(*env)->GetObjectArrayElement(env, envs, i));
        char *eq = strchr(kv, '=');
        if (eq && eq > kv) {
            *eq = 0;
            setenv(kv, eq + 1, 1);
            fprintf(stderr, "[plza] env %s=%s\n", kv, eq + 1);
        }
        free(kv);
    }
    pthread_mutex_lock(&g_win_mu);
    g_win_ready = 1;
    if (g_window && nxhost_set_window) nxhost_set_window(g_window);
    pthread_mutex_unlock(&g_win_mu);
    exit_record_install(getenv("NX_EXIT_RECORD"));
    if (nxhost_input_env_changed) nxhost_input_env_changed();
    if (nxhost_env_changed) nxhost_env_changed();
    char *wd = jstr(env, cwd);
    if (wd[0] && chdir(wd)) fprintf(stderr, "[plza] chdir %s: %s\n", wd, strerror(errno));
    free(wd);
    g_run.argc = (*env)->GetArrayLength(env, args);
    g_run.argv = calloc((size_t)g_run.argc + 1, sizeof *g_run.argv);
    for (int i = 0; i < g_run.argc; i++) {
        g_run.argv[i] = jstr(env, (jstring)(*env)->GetObjectArrayElement(env, args, i));
        fprintf(stderr, "[plza] arg %d: %s\n", i, g_run.argv[i]);
    }
    text_input_setup(env);
    pthread_attr_t a;
    pthread_attr_init(&a);
    pthread_attr_setstacksize(&a, HOST_STACK);
    pthread_t t;
    int r = pthread_create(&t, &a, host_thread, NULL);
    pthread_attr_destroy(&a);
    if (r) {
        fprintf(stderr, "[plza] cannot start host thread: %s\n", strerror(r));
        return -3;
    }
    pthread_detach(t);
    return 0;
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_note(JNIEnv *env, jclass cls, jstring line) {
    (void)cls;
    char *s = jstr(env, line);
    fprintf(stderr, "[plza] %s\n", s);
    free(s);
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_setSurface(JNIEnv *env, jclass cls, jobject surface) {
    (void)cls;
    ANativeWindow *w = surface ? ANativeWindow_fromSurface(env, surface) : NULL;
    pthread_mutex_lock(&g_win_mu);
    if (g_win_ready && nxhost_set_window) nxhost_set_window(w);
    if (g_window) ANativeWindow_release(g_window);
    g_window = w;
    pthread_mutex_unlock(&g_win_mu);
}

JNIEXPORT jboolean JNICALL Java_com_plza_recomp_NativeHost_hasInput(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return nxhost_input_key != NULL;
}

JNIEXPORT jint JNICALL Java_com_plza_recomp_NativeHost_deviceAdded(JNIEnv *env, jclass cls, jint device, jstring name, jboolean labelled) {
    (void)cls;
    if (!nxhost_input_device_added) return -1;
    char *n = name ? jstr(env, name) : NULL;
    int p = nxhost_input_device_added(device, n, labelled);
    free(n);
    return p;
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_deviceRemoved(JNIEnv *env, jclass cls, jint device) {
    (void)env; (void)cls;
    if (nxhost_input_device_removed) nxhost_input_device_removed(device);
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_deviceSetup(JNIEnv *env, jclass cls, jint device, jstring map, jfloat dzl, jfloat dzr, jfloat rl, jfloat rr, jint inv) {
    (void)cls;
    if (!nxhost_input_device_setup) return;
    char *m = map ? jstr(env, map) : NULL;
    nxhost_input_device_setup(device, m, dzl, dzr, rl, rr, inv);
    free(m);
}

JNIEXPORT jint JNICALL Java_com_plza_recomp_NativeHost_devicePlayer(JNIEnv *env, jclass cls, jint device) {
    (void)env; (void)cls;
    return nxhost_input_device_player ? nxhost_input_device_player(device) : -1;
}

JNIEXPORT jboolean JNICALL Java_com_plza_recomp_NativeHost_key(JNIEnv *env, jclass cls, jint device, jint keycode, jboolean down) {
    (void)env; (void)cls;
    return nxhost_input_key ? nxhost_input_key(device, keycode, down) : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_plza_recomp_NativeHost_axes(JNIEnv *env, jclass cls, jint device, jintArray axes, jfloatArray values) {
    (void)cls;
    if (!nxhost_input_axes) return JNI_FALSE;
    jsize n = (*env)->GetArrayLength(env, axes);
    jsize m = (*env)->GetArrayLength(env, values);
    if (m < n) n = m;
    if (n > 64) n = 64;
    jint a[64];
    jfloat v[64];
    (*env)->GetIntArrayRegion(env, axes, 0, n, a);
    (*env)->GetFloatArrayRegion(env, values, 0, n, v);
    return nxhost_input_axes(device, (const int *)a, v, n);
}

JNIEXPORT jboolean JNICALL Java_com_plza_recomp_NativeHost_padMotion(JNIEnv *env, jclass cls, jint device, jfloat ax, jfloat ay, jfloat az, jfloat gx, jfloat gy, jfloat gz) {
    (void)env; (void)cls;
    if (!nxhost_input_motion) return JNI_FALSE;
    const float a[3] = {ax, ay, az}, g[3] = {gx, gy, gz};
    return nxhost_input_motion(device, a, g);
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_touch2(JNIEnv *env, jclass cls, jint action, jint pointer, jfloat x, jfloat y, jfloat size) {
    (void)env; (void)cls;
    if (nxhost_input_touch2) nxhost_input_touch2(action, pointer, x, y, size);
    else if (nxhost_input_touch) nxhost_input_touch(action, pointer, x, y);
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_touchTune(JNIEnv *env, jclass cls, jint pair, jint diagonal, jboolean dpadSlide, jint method, jint contact) {
    (void)env; (void)cls;
    if (nxhost_touch_tune) nxhost_touch_tune(pair, diagonal, dpadSlide, method, contact);
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_touchInvert(JNIEnv *env, jclass cls, jint bits) {
    (void)env; (void)cls;
    if (nxhost_touch_invert) nxhost_touch_invert(bits);
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_touchLayout(JNIEnv *env, jclass cls, jfloat vw, jfloat vh, jfloat px, jfloat py, jfloat pw, jfloat ph) {
    (void)env; (void)cls;
    if (nxhost_touch_layout) nxhost_touch_layout(vw, vh, px, py, pw, ph);
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_touchControlsEnable(JNIEnv *env, jclass cls, jboolean on) {
    (void)env; (void)cls;
    if (nxhost_touch_controls_enable) nxhost_touch_controls_enable(on);
}

JNIEXPORT jint JNICALL Java_com_plza_recomp_NativeHost_touchControlsSet(JNIEnv *env, jclass cls, jfloatArray a) {
    (void)cls;
    if (!nxhost_touch_controls_set || !nxhost_touch_controls_state) return -1;
    int n = a ? (*env)->GetArrayLength(env, a) / 6 : 0;
    if (n > NXT_MAX) n = NXT_MAX;
    jfloat f[NXT_MAX * 6];
    nxhost_touch_control t[NXT_MAX];
    memset(t, 0, sizeof t);
    if (n > 0) (*env)->GetFloatArrayRegion(env, a, 0, n * 6, f);
    for (int i = 0; i < n; i++) {
        const jfloat *o = f + 6 * i;
        t[i].kind = (int)o[0];
        t[i].buttons = (uint64_t)o[1];
        t[i].stick = (int)o[2];
        t[i].x = o[3];
        t[i].y = o[4];
        t[i].r = o[5];
    }
    return nxhost_touch_controls_set(n > 0 ? t : NULL, n);
}

JNIEXPORT jboolean JNICALL Java_com_plza_recomp_NativeHost_touchDpadShape(JNIEnv *env, jclass cls, jint i, jfloat wide, jfloat tall, jboolean centre) {
    (void)env; (void)cls;
    return nxhost_touch_dpad_shape && nxhost_touch_dpad_shape(i, wide, tall, centre) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_touchControlsState(JNIEnv *env, jclass cls, jlongArray pressed, jfloatArray stick) {
    (void)cls;
    if (!nxhost_touch_controls_state) return;
    uint64_t p[NXT_MAX] = {0};
    float s[4] = {0};
    nxhost_touch_controls_state(p, NXT_MAX, s);
    if (pressed) {
        int n = (*env)->GetArrayLength(env, pressed);
        if (n > NXT_MAX) n = NXT_MAX;
        (*env)->SetLongArrayRegion(env, pressed, 0, n, (const jlong *)p);
    }
    if (stick && (*env)->GetArrayLength(env, stick) >= 4) {
        (*env)->SetFloatArrayRegion(env, stick, 0, 4, s);
    }
}

JNIEXPORT jboolean JNICALL Java_com_plza_recomp_NativeHost_motionStart(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return nxhost_motion_start ? nxhost_motion_start() : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_motionStop(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    if (nxhost_motion_stop) nxhost_motion_stop();
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_motionSens(JNIEnv *env, jclass cls, jfloat f) {
    (void)env; (void)cls;
    if (nxhost_motion_sens) nxhost_motion_sens(f);
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_motionRotation(JNIEnv *env, jclass cls, jint r) {
    (void)env; (void)cls;
    if (nxhost_motion_rotation) nxhost_motion_rotation(r);
}

static jobject g_rumble;
static jmethodID g_on_rumble;

static void rumble_cb(void *ctx, int player, float intensity, float sharpness) {
    (void)ctx;
    static __thread JNIEnv *env;
    if (!g_vm || !g_rumble) return;
    if (!env && (*g_vm)->AttachCurrentThread(g_vm, &env, NULL) != JNI_OK) { env = NULL; return; }
    (*env)->CallVoidMethod(env, g_rumble, g_on_rumble, (jint)player, (jfloat)intensity, (jfloat)sharpness);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
}

JNIEXPORT jboolean JNICALL Java_com_plza_recomp_NativeHost_setRumbleListener(JNIEnv *env, jclass cls, jobject listener) {
    (void)cls;
    if (!nxhost_rumble_callback || !listener || g_rumble) return JNI_FALSE;
    jmethodID m = (*env)->GetMethodID(env, (*env)->GetObjectClass(env, listener), "onRumble", "(IFF)V");
    if (!m) { (*env)->ExceptionClear(env); return JNI_FALSE; }
    if (!g_vm) (*env)->GetJavaVM(env, &g_vm);
    g_on_rumble = m;
    g_rumble = (*env)->NewGlobalRef(env, listener);
    nxhost_rumble_callback(rumble_cb, NULL);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_rumbleRoute(JNIEnv *env, jclass cls, jint player, jboolean on) {
    (void)env; (void)cls;
    if (nxhost_rumble_route) nxhost_rumble_route(player, on);
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_lifecycle(JNIEnv *env, jclass cls, jint ev) {
    (void)env; (void)cls;
    if (nxhost_lifecycle) nxhost_lifecycle(ev);
}

JNIEXPORT jint JNICALL Java_com_plza_recomp_NativeHost_paused(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return nxhost_paused ? nxhost_paused() : -1;
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_audioInterrupt(JNIEnv *env, jclass cls, jboolean on) {
    (void)env; (void)cls;
    if (nxhost_audio_interrupt) nxhost_audio_interrupt(on);
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_audioRouteChanged(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    if (nxhost_audio_route_changed) nxhost_audio_route_changed();
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_presentationDeadlineSet(JNIEnv *env, jclass cls, jlong ns) {
    (void)env; (void)cls;
    if (nxhost_presentation_deadline_set) nxhost_presentation_deadline_set(ns > 0 ? (uint64_t)ns : 0);
}

JNIEXPORT jboolean JNICALL Java_com_plza_recomp_NativeHost_fps(JNIEnv *env, jclass cls, jfloatArray out) {
    (void)cls;
    if (!nxhost_fps || !out) return JNI_FALSE;
    float v[6] = {0, 0, 0, 0, 0, -1};
    int n = (*env)->GetArrayLength(env, out);
    if (n > 6) n = 6;
    int r = nxhost_fps(v, n);
    (*env)->SetFloatArrayRegion(env, out, 0, n, v);
    return r ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_fpsCapSet(JNIEnv *env, jclass cls, jint fps) {
    (void)env; (void)cls;
    if (nxhost_fps_cap_set) nxhost_fps_cap_set(fps);
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_fpsLimitSet(JNIEnv *env, jclass cls, jint fps) {
    (void)env; (void)cls;
    if (nxhost_fps_limit_set) nxhost_fps_limit_set(fps);
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_frameGenSet(JNIEnv *env, jclass cls, jboolean on, jint mult, jint target, jint flow) {
    (void)env; (void)cls;
    if (nxhost_framegen_request) nxhost_framegen_request(on, mult, target, flow);
    else if (nxhost_framegen_set) nxhost_framegen_set(on, mult, target, flow);
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_frameGenBackendSet(JNIEnv *env, jclass cls, jstring name) {
    (void)cls;
    if (!nxhost_framegen_backend_set || !name) return;
    const char *s = (*env)->GetStringUTFChars(env, name, NULL);
    if (!s) return;
    nxhost_framegen_backend_set(s);
    (*env)->ReleaseStringUTFChars(env, name, s);
}

JNIEXPORT jstring JNICALL Java_com_plza_recomp_NativeHost_frameGenStatus(JNIEnv *env, jclass cls) {
    (void)cls;
    char buf[300], out[320];
    if (!nxhost_framegen_status) return (*env)->NewStringUTF(env, "-2 not in this build");
    int st = nxhost_framegen_status(buf, sizeof buf);
    snprintf(out, sizeof out, "%d %s", st, buf);
    return (*env)->NewStringUTF(env, out);
}

JNIEXPORT jstring JNICALL Java_com_plza_recomp_NativeHost_frameGenBackend(JNIEnv *env, jclass cls) {
    (void)cls;
    const char *b = nxhost_framegen_backend ? nxhost_framegen_backend() : NULL;
    return (*env)->NewStringUTF(env, b ? b : "");
}

JNIEXPORT jlong JNICALL Java_com_plza_recomp_NativeHost_prewarmProgress(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return nxhost_prewarm_progress ? nxhost_prewarm_progress() : 0;
}

JNIEXPORT void JNICALL Java_com_plza_recomp_NativeHost_prewarmSkip(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    if (nxhost_prewarm_skip) nxhost_prewarm_skip();
}

JNIEXPORT jint JNICALL Java_com_plza_recomp_NativeHost_warmStatus(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return nxhost_warm_status ? nxhost_warm_status() : -1;
}

static long cpu_max_khz(int c) {
    char path[96];
    snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", c);
    FILE *f = fopen(path, "r");
    long v = 0;
    if (f) {
        if (fscanf(f, "%ld", &v) != 1) v = 0;
        fclose(f);
    }
    return v;
}

JNIEXPORT jint JNICALL Java_com_plza_recomp_NativeHost_pinThreads(JNIEnv *env, jclass cls, jboolean separateMain) {
    (void)env; (void)cls;
    static cpu_set_t fast, mid;
    static int ready;
    if (!ready) {
        int n = (int)sysconf(_SC_NPROCESSORS_CONF);
        if (n > CPU_SETSIZE) n = CPU_SETSIZE;
        long top = 0;
        for (int c = 0; c < n; c++) { long k = cpu_max_khz(c); if (k > top) top = k; }
        if (!top) return -1;
        CPU_ZERO(&fast);
        CPU_ZERO(&mid);
        for (int c = 0; c < n; c++) {
            long k = cpu_max_khz(c);
            if (k == top) CPU_SET(c, &fast);
            else if (k * 4 >= top * 3) CPU_SET(c, &mid);
        }
        if (!CPU_COUNT(&mid)) mid = fast;
        ready = 1;
    }
    cpu_set_t replay = fast, main_core = fast;
    int isolate = separateMain && CPU_COUNT(&fast) == 2 && !CPU_EQUAL(&fast, &mid);
    if (isolate) {
        for (int c = 0; c < CPU_SETSIZE; ++c) {
            if (!CPU_ISSET(c, &fast)) continue;
            CPU_ZERO(&replay);
            CPU_SET(c, &replay);
            CPU_CLR(c, &main_core);
            break;
        }
    }
    DIR *d = opendir("/proc/self/task");
    if (!d) return 0;
    int placed = 0;
    struct dirent *e;
    while ((e = readdir(d))) {
        int tid = atoi(e->d_name);
        if (tid <= 0) continue;
        char path[64], name[32] = "";
        snprintf(path, sizeof path, "/proc/self/task/%d/comm", tid);
        FILE *f = fopen(path, "r");
        if (!f) continue;
        if (!fgets(name, sizeof name, f)) name[0] = 0;
        fclose(f);
        name[strcspn(name, "\n")] = 0;
        int g = !strcmp(name, "vk-replay") ? 1 : !strcmp(name, "vk-enc") || !strncmp(name, "0x", 2) ? 2 : 0;
        if (!g) continue;
        const cpu_set_t *to = g == 1 ? &replay : &mid;
        if (isolate && !strncmp(name, "0x1001 ", sizeof("0x1001 ") - 1)) to = &main_core;
        cpu_set_t cur;
        if (!sched_getaffinity(tid, sizeof cur, &cur) && CPU_EQUAL(&cur, to)) continue;
        if (!sched_setaffinity(tid, sizeof *to, to)) placed++;
    }
    closedir(d);
    return placed;
}

JNIEXPORT jint JNICALL Java_com_plza_recomp_NativeHost_unpinThreads(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    cpu_set_t all;
    CPU_ZERO(&all);
    int n = (int)sysconf(_SC_NPROCESSORS_CONF);
    if (n > CPU_SETSIZE) n = CPU_SETSIZE;
    for (int c = 0; c < n; c++) CPU_SET(c, &all);
    DIR *d = opendir("/proc/self/task");
    if (!d) return 0;
    int freed = 0;
    struct dirent *e;
    while ((e = readdir(d))) {
        int tid = atoi(e->d_name);
        if (tid <= 0) continue;
        char path[64], name[32] = "";
        snprintf(path, sizeof path, "/proc/self/task/%d/comm", tid);
        FILE *f = fopen(path, "r");
        if (!f) continue;
        if (!fgets(name, sizeof name, f)) name[0] = 0;
        fclose(f);
        name[strcspn(name, "\n")] = 0;
        if (strcmp(name, "vk-replay") && strcmp(name, "vk-enc") && strncmp(name, "0x", 2)) continue;
        if (!sched_setaffinity(tid, sizeof all, &all)) freed++;
    }
    closedir(d);
    return freed;
}
