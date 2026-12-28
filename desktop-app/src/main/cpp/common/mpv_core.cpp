#include "../include/player_bridge_common.h"
#include <vector>

// Global variable definitions
std::ofstream g_logFile;
std::mutex g_logMutex;

JavaVM*   g_jvm            = nullptr;
jobject   g_listener       = nullptr;
jmethodID g_listenerMethod = nullptr;
std::mutex g_listenerMutex;

mpv_handle* g_mpvHandle = nullptr;
std::mutex  g_mpvMutex;
bool        g_statsVisible = false;

mpv_get_property_fn        g_mpv_get_property        = nullptr;
mpv_get_property_string_fn g_mpv_get_property_string = nullptr;
mpv_free_fn                g_mpv_free                = nullptr;
mpv_command_string_fn      g_mpv_command_string      = nullptr;
mpv_set_property_string_fn g_mpv_set_property_string = nullptr;

#ifdef _WIN32
extern UINT_PTR g_syncTimer;
extern HWND     g_messageHwnd;
#endif

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    g_jvm = vm;
    return JNI_VERSION_1_6;
}

// JNI Event Dispatcher
void dispatchPlayerEvent(const std::wstring& message) {
    if (!g_jvm) return;

    JNIEnv* env = nullptr;
    bool didAttach = false;
    jint status = g_jvm->GetEnv((void**)&env, JNI_VERSION_1_6);
    if (status == JNI_EDETACHED) {
        if (g_jvm->AttachCurrentThread((void**)&env, nullptr) != JNI_OK) return;
        didAttach = true;
    } else if (status != JNI_OK) {
        return;
    }

    // Hold a JNI local reference across the callback, not the mutex. The listener may
    // be cleared concurrently or may re-enter the bridge from Java.
    jobject listener = nullptr;
    jmethodID method = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_listenerMutex);
        if (g_listener && g_listenerMethod) {
            listener = env->NewLocalRef(g_listener);
            method = g_listenerMethod;
        }
    }
    if (listener) {
        jstring jType = env->NewStringUTF("message");
        // wchar_t is UTF-16 on Windows but UTF-32 on Linux.
        std::vector<jchar> utf16;
        utf16.reserve(message.size());
        for (wchar_t value : message) {
            unsigned int code = static_cast<unsigned int>(value);
            if (sizeof(wchar_t) == 2 || code <= 0xFFFF) {
                utf16.push_back(static_cast<jchar>(code));
            } else if (code <= 0x10FFFF) {
                code -= 0x10000;
                utf16.push_back(static_cast<jchar>(0xD800 + (code >> 10)));
                utf16.push_back(static_cast<jchar>(0xDC00 + (code & 0x3FF)));
            } else {
                utf16.push_back(static_cast<jchar>(0xFFFD));
            }
        }
        const jchar empty = 0;
        jstring jVal = jType ? env->NewString(utf16.empty() ? &empty : utf16.data(), static_cast<jsize>(utf16.size())) : nullptr;
        if (jType && jVal) env->CallVoidMethod(listener, method, jType, jVal);
        if (jVal) env->DeleteLocalRef(jVal);
        if (jType) env->DeleteLocalRef(jType);
        env->DeleteLocalRef(listener);
    }
    // A Java listener exception must not poison the native event thread.
    if (didAttach) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        g_jvm->DetachCurrentThread();
    }
}

extern "C" {

// setEventListener
JNIEXPORT void JNICALL Java_com_lagradost_cloudstream3_desktop_player_webview_NativePlayerBridge_setEventListener(
    JNIEnv* env, jobject thiz, jobject listener)
{
    jobject replacement = nullptr;
    jmethodID method = nullptr;
    if (listener) {
        jclass clazz = env->GetObjectClass(listener);
        if (!clazz) return;
        method = env->GetMethodID(clazz, "onPlayerEvent", "(Ljava/lang/String;Ljava/lang/String;)V");
        env->DeleteLocalRef(clazz);
        if (!method) return;
        replacement = env->NewGlobalRef(listener);
        if (!replacement) return;
    }
    std::lock_guard<std::mutex> lock(g_listenerMutex);
    if (g_listener) env->DeleteGlobalRef(g_listener);
    g_listener = replacement;
    g_listenerMethod = method;
}

// startMpvSync
JNIEXPORT void JNICALL Java_com_lagradost_cloudstream3_desktop_player_webview_NativePlayerBridge_startMpvSync(
    JNIEnv* env, jobject thiz, jlong mpvPtr)
{
    {
        std::lock_guard<std::mutex> lock(g_mpvMutex);
        g_mpvHandle = (mpv_handle*)mpvPtr;
    }
#ifdef _WIN32
    postUiTask([]() {
        std::lock_guard<std::mutex> lock(g_mpvMutex);
        if (g_mpvHandle && !g_syncTimer && g_messageHwnd) {
            g_syncTimer = SetTimer(g_messageHwnd, 0x4E51, 16, nullptr);
            LOG_TO_FILE("[NativeBridge] MPV native UI sync timer started");
        }
    });
#endif
}

// Stop only the requested owner, or the current owner for explicit surface retirement.
static void stopMpvSyncOwner(jlong expected, bool requireMatch) {
    {
        std::lock_guard<std::mutex> lock(g_mpvMutex);
        if (requireMatch && g_mpvHandle != reinterpret_cast<mpv_handle*>(expected)) return;
        g_mpvHandle = nullptr;
    }
#ifdef _WIN32
    postUiTask([]() {
        // A new owner may have started before this queued task executes.
        std::lock_guard<std::mutex> lock(g_mpvMutex);
        if (!g_mpvHandle && g_syncTimer && g_messageHwnd) {
            KillTimer(g_messageHwnd, g_syncTimer);
            g_syncTimer = 0;
            LOG_TO_FILE("[NativeBridge] MPV native UI sync timer stopped");
        }
    });
#endif
}

JNIEXPORT void JNICALL Java_com_lagradost_cloudstream3_desktop_player_webview_NativePlayerBridge_stopMpvSync(
    JNIEnv* env, jobject thiz)
{
    stopMpvSyncOwner(0, false);
}

JNIEXPORT void JNICALL Java_com_lagradost_cloudstream3_desktop_player_webview_NativePlayerBridge_stopMpvSyncForHandle(
    JNIEnv* env, jobject thiz, jlong expected)
{
    if (expected != 0) stopMpvSyncOwner(expected, true);
}

} // extern "C"
