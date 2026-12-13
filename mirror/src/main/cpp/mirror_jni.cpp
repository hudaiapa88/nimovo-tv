// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Apadev
// Derived from CastBay airplay/src/main/cpp/jni_bridge.cpp (https://github.com/weenas/castbay
// @ b56aeed, GPL-3.0, (c) CastBay contributors), reduced to screen mirroring and changed to:
// RegisterNatives (no package-bound symbol names), reusable direct ByteBuffers for video and
// audio (no per-frame Java allocation), UxPlay 6bcf38e's video_set_codec_and_size callback and
// its PIN path (passwd() answers len = -2 in PIN mode, so SETUP skips digest authorisation;
// fixed upstream in 3af5c23), and the AirPlay-2 legacy-pairing bit set as upstream uxplay sets it.
//
// The UxPlay protocol library itself (lib/, including playfair / fairplay_v2) is used unmodified
// apart from the patches in ../../../patches (poll(), HTTP stop wake-up, BLE probe).

#include <jni.h>
#include <android/log.h>

#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "jni_env.h"
#include "nal_info.h"

extern "C" {
#include "dnssd.h"
#include "logger.h"
#include "raop.h"
#include "stream.h"
}

#define LOG_TAG "NimovoMirror"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

using nimovo_mirror::clearException;
using nimovo_mirror::currentEnv;

namespace {

constexpr const char *kNativeClass = "com/nimovo/tv/mirror/MirrorNative";

/* Client access, as MirrorNative.ACCESS_*. */
constexpr int kAccessOpen = 0;
constexpr int kAccessPin = 1;

/* Results of nativeStart below 0 (MirrorNative.START_*). */
constexpr int kStartBadArguments = -1;
constexpr int kStartInitFailed = -2;
constexpr int kStartNoPort = -3;
constexpr int kStartTxtFailed = -4;

/* ---------------------------------------------------------------- Java callbacks */

struct JavaCallbacks {
    jclass cls = nullptr;
    jmethodID onConnectionOpened = nullptr;   // ()V
    jmethodID onSessionEnded = nullptr;       // (Z)V   sender tore its stream down
    jmethodID onClientRequest = nullptr;      // (Ljava/lang/String;[B[B)Z
    jmethodID onMirrorStarted = nullptr;      // (ZII)V hevc, width, height
    jmethodID onMirrorRunning = nullptr;      // (Z)V
    jmethodID onVideo = nullptr;              // (Ljava/nio/ByteBuffer;IIJI)V
    jmethodID onVideoPaused = nullptr;        // (Z)V
    jmethodID onAudioFormat = nullptr;        // (IIZZ)V
    jmethodID onAudio = nullptr;              // (Ljava/nio/ByteBuffer;IIJ)V
    jmethodID onAudioFlush = nullptr;         // ()V
    jmethodID onVolume = nullptr;             // (F)V
    jmethodID onPinRequested = nullptr;       // (Ljava/lang/String;)V
    jmethodID onSenderPaired = nullptr;       // (Ljava/lang/String;Ljava/lang/String;[B)V
    jmethodID onFeedback = nullptr;           // ()V
} g_java;

template <typename... Args>
void callStatic(const char *where, jmethodID method, Args... args) {
    JNIEnv *env = currentEnv();
    if (!env || !g_java.cls || !method) return;
    env->CallStaticVoidMethod(g_java.cls, method, args...);
    clearException(env, where);
}

/* Sender names and models go to Java as UTF-8 bytes: NewStringUTF expects modified UTF-8,
 * which emoji in an iPhone's name break. */
jbyteArray utf8Bytes(JNIEnv *env, const char *text) {
    jsize length = text ? static_cast<jsize>(strlen(text)) : 0;
    jbyteArray bytes = env->NewByteArray(length);
    if (bytes && length) env->SetByteArrayRegion(bytes, 0, length, reinterpret_cast<const jbyte *>(text));
    return bytes;
}

/* ---------------------------------------------------------------- direct buffers */

/*
 * A native buffer wrapped once as a java.nio direct ByteBuffer and reused for every frame, so
 * the hot path allocates nothing on the Java heap: native code copies the frame in, Java copies
 * it straight into a MediaCodec input buffer inside the callback. The ByteBuffer is only valid
 * during that callback. Grows (new buffer, new wrapper) when a frame does not fit.
 */
class DirectBuffer {
public:
    explicit DirectBuffer(size_t initial) : initial_(initial) {}

    /* Copies [data] in and returns the wrapper, or nullptr. Caller holds mutex(). */
    jobject fill(JNIEnv *env, const uint8_t *data, size_t size) {
        if (size > capacity_ || !ref_) {
            size_t capacity = capacity_ ? capacity_ : initial_;
            while (capacity < size) capacity *= 2;
            release(env);
            data_ = static_cast<uint8_t *>(malloc(capacity));
            if (!data_) return nullptr;
            jobject local = env->NewDirectByteBuffer(data_, static_cast<jlong>(capacity));
            if (!local) {
                free(data_);
                data_ = nullptr;
                return nullptr;
            }
            ref_ = env->NewGlobalRef(local);
            env->DeleteLocalRef(local);
            capacity_ = capacity;
        }
        memcpy(data_, data, size);
        return ref_;
    }

    void release(JNIEnv *env) {
        if (ref_ && env) env->DeleteGlobalRef(ref_);
        ref_ = nullptr;
        free(data_);
        data_ = nullptr;
        capacity_ = 0;
    }

    std::mutex &mutex() { return mutex_; }

private:
    const size_t initial_;
    std::mutex mutex_;
    uint8_t *data_ = nullptr;
    size_t capacity_ = 0;
    jobject ref_ = nullptr;
};

DirectBuffer g_video_buffer(512 * 1024);  // a 1080p IDR is typically 100-400 KB
DirectBuffer g_audio_buffer(4 * 1024);    // one AAC-ELD frame is a few hundred bytes

/* ---------------------------------------------------------------- server state */

std::mutex g_server_mutex;
raop_t *g_raop = nullptr;
dnssd_t *g_dnssd = nullptr;

std::atomic<int> g_access{kAccessOpen};
std::atomic<bool> g_hevc_enabled{false};
std::atomic<bool> g_mirror_hevc{false};
/* One sender session spans several connections; only the first opening and last closing count. */
std::atomic<int> g_open_connections{0};
std::atomic<bool> g_sender_tore_down{false};
std::atomic<float> g_volume_db{0.0f};

/* Public keys (base64) of senders that paired with this TV by PIN; only they skip the PIN. */
std::mutex g_paired_mutex;
std::vector<std::string> g_paired_keys;

void setPairedKeys(JNIEnv *env, jobjectArray keys) {
    std::lock_guard<std::mutex> lock(g_paired_mutex);
    g_paired_keys.clear();
    const jsize count = keys ? env->GetArrayLength(keys) : 0;
    for (jsize i = 0; i < count; i++) {
        auto item = static_cast<jstring>(env->GetObjectArrayElement(keys, i));
        if (!item) continue;
        const char *text = env->GetStringUTFChars(item, nullptr);
        if (text) {
            g_paired_keys.emplace_back(text);
            env->ReleaseStringUTFChars(item, text);
        }
        env->DeleteLocalRef(item);
    }
}

/* ---------------------------------------------------------------- UxPlay callbacks */

void videoProcess(void *, raop_ntp_t *, video_decode_struct *data) {
    if (!data || !data->data || data->data_len <= 0) return;
    const bool hevc = data->is_h265;
    nimovo_nal_info_t info = nimovo_nal_scan(data->data, data->data_len, hevc);
    if (!info.valid) return;  // UxPlay marks units it could not decrypt; the decoder never sees them
    // Sender clock in microseconds (UxPlay's NTP-mapped remote time). Audio uses the same base,
    // so Java can keep A/V in step; no offset is added here (UxPlay #654 is in uxplay.cpp's own
    // video_process, which adds its offset again on every retry).
    const auto ptsUs = static_cast<jlong>(data->ntp_time_remote / 1000);
    JNIEnv *env = currentEnv();
    if (!env || !g_java.onVideo) return;
    std::lock_guard<std::mutex> lock(g_video_buffer.mutex());
    jobject buffer = g_video_buffer.fill(env, data->data, static_cast<size_t>(data->data_len));
    if (!buffer) {
        LOGE("Out of memory for a %d-byte video frame", data->data_len);
        return;
    }
    env->CallStaticVoidMethod(g_java.cls, g_java.onVideo, buffer, static_cast<jint>(data->data_len),
                              static_cast<jint>(info.config_size), ptsUs, static_cast<jint>(info.flags));
    clearException(env, "onVideo");
}

void audioProcess(void *, raop_ntp_t *, audio_decode_struct *data) {
    if (!data || !data->data || data->data_len <= 0) return;
    const auto ptsUs = static_cast<jlong>(data->ntp_time_remote / 1000);
    JNIEnv *env = currentEnv();
    if (!env || !g_java.onAudio) return;
    std::lock_guard<std::mutex> lock(g_audio_buffer.mutex());
    jobject buffer = g_audio_buffer.fill(env, data->data, static_cast<size_t>(data->data_len));
    if (!buffer) return;
    env->CallStaticVoidMethod(g_java.cls, g_java.onAudio, buffer, static_cast<jint>(data->data_len),
                              static_cast<jint>(data->ct), ptsUs);
    clearException(env, "onAudio");
}

/*
 * Called once per mirroring session with the codec the sender picked and its picture geometry.
 * A negative return makes UxPlay drop the connection: better than a black screen if a sender
 * sends H.265 when feature bit 42 was not offered.
 */
int videoSetCodecAndSize(void *, video_codec_t codec, unsigned short widthSource, unsigned short heightSource,
                         unsigned short, unsigned short, unsigned short width, unsigned short height) {
    const bool hevc = codec == VIDEO_CODEC_H265;
    LOGI("Mirroring codec %s, source %ux%u, picture %ux%u", hevc ? "H.265" : "H.264", widthSource,
         heightSource, width, height);
    if (hevc && !g_hevc_enabled.load()) {
        LOGE("Sender chose H.265, which this receiver did not offer; dropping the connection");
        return -1;
    }
    g_mirror_hevc = hevc;
    callStatic("onMirrorStarted", g_java.onMirrorStarted, static_cast<jboolean>(hevc),
               static_cast<jint>(width ? width : widthSource), static_cast<jint>(height ? height : heightSource));
    return 0;
}

void connInit(void *) {
    if (g_open_connections.fetch_add(1) != 0) return;
    LOGI("Sender connected");
    callStatic("onConnectionOpened", g_java.onConnectionOpened);
}

void endSession(const char *why) {
    LOGI("Session ended (%s)", why);
    callStatic("onSessionEnded", g_java.onSessionEnded,
               static_cast<jboolean>(g_sender_tore_down.exchange(false)));
}

void connDestroy(void *) {
    // Never below zero: a connection opened before the last restart may close afterwards.
    int open = g_open_connections.load();
    while (open > 0 && !g_open_connections.compare_exchange_weak(open, open - 1)) {}
    if (open == 1) endSession("last connection closed");
}

void connReset(void *, int reason) {
    LOGI("Connection reset (reason %d)", reason);
    endSession("connection reset");
}

void connFeedback(void *) { callStatic("onFeedback", g_java.onFeedback); }

void videoReset(void *, reset_type_t type) {
    LOGI("Video reset, type %d", static_cast<int>(type));
    switch (type) {
    case RESET_TYPE_RTP_SHUTDOWN:
    case RESET_TYPE_RTP_TO_HLS_TEARDOWN:
        g_sender_tore_down = true;
        break;
    case RESET_TYPE_NOHOLD:
        // A new sender took over (only when takeover is allowed): end the old session on
        // screen and show the new sender as connecting.
        endSession("a new sender took over");
        callStatic("onConnectionOpened", g_java.onConnectionOpened);
        break;
    default:
        break;  // HLS (AirPlay video) types: not offered by this receiver
    }
}

void mirrorVideoRunning(void *, bool running) {
    callStatic("onMirrorRunning", g_java.onMirrorRunning, static_cast<jboolean>(running));
}

void videoPause(void *) { callStatic("onVideoPaused", g_java.onVideoPaused, JNI_TRUE); }
void videoResume(void *) { callStatic("onVideoPaused", g_java.onVideoPaused, JNI_FALSE); }

void audioFlush(void *) { callStatic("onAudioFlush", g_java.onAudioFlush); }

void audioGetFormat(void *, unsigned char *ct, unsigned short *spf, bool *usingScreen, bool *isMedia, uint64_t *) {
    LOGI("Audio format ct=%u spf=%u screen=%d media=%d", *ct, *spf, *usingScreen, *isMedia);
    callStatic("onAudioFormat", g_java.onAudioFormat, static_cast<jint>(*ct), static_cast<jint>(*spf),
               static_cast<jboolean>(*usingScreen), static_cast<jboolean>(*isMedia));
}

double audioSetClientVolume(void *) { return g_volume_db.load(); }

void audioSetVolume(void *, float db) {
    g_volume_db = db;
    callStatic("onVolume", g_java.onVolume, static_cast<jfloat>(db));
}

/* No-ops: metadata, cover art and progress belong to audio-only streaming and HLS video, which
 * this receiver does not offer. UxPlay calls several callbacks without null checks, so every
 * slot is filled. */
void noop(void *) {}
void audioSetMetadata(void *, const void *, int) {}
void audioSetCoverart(void *, const void *, int) {}
void audioRemoteControlId(void *, const char *, const char *) {}
void audioSetProgress(void *, uint32_t *, uint32_t *, uint32_t *) {}
void exportDacp(void *, const char *, const char *) {}
void onVideoPlay(void *, const char *, const float) {}
void onVideoScrub(void *, const float) {}
void onVideoRate(void *, const float) {}
void onVideoAcquirePlaybackInfo(void *, playback_info_t *info) {
    info->duration = -1.0;  // "finished": no HLS playback here
    info->position = -1.0;
}
float onVideoPlaylistRemove(void *) { return 0.0f; }
void getCustomProfile(void *, const char **profile) { *profile = nullptr; }

/*
 * A sender setting up a session: Java decides at once whether to admit it (for example a sender
 * the family blocked). UxPlay serves connections on one thread, so this cannot wait for a
 * question on the TV.
 */
void reportClientRequest(void *, char *deviceid, char *model, char *name, bool *admit) {
    *admit = true;
    JNIEnv *env = currentEnv();
    if (!env || !g_java.cls || !g_java.onClientRequest) return;
    jstring id = env->NewStringUTF(deviceid ? deviceid : "");
    jbyteArray jname = utf8Bytes(env, name);
    jbyteArray jmodel = utf8Bytes(env, model);
    if (id && jname && jmodel) {
        jboolean ok = env->CallStaticBooleanMethod(g_java.cls, g_java.onClientRequest, id, jname, jmodel);
        if (!clearException(env, "onClientRequest")) *admit = ok == JNI_TRUE;
        if (!*admit) LOGI("Refused a sender's session");
    }
    if (id) env->DeleteLocalRef(id);
    if (jname) env->DeleteLocalRef(jname);
    if (jmodel) env->DeleteLocalRef(jmodel);
}

/* A new sender asked to pair: the TV shows [pin] full screen for it to type in. */
void displayPin(void *, char *pin) {
    if (!pin) return;
    JNIEnv *env = currentEnv();
    if (!env) return;
    // UxPlay's random_pw is "<4 digits>\0<device id>": only the digits are the PIN.
    char digits[5] = {0};
    strncpy(digits, pin, 4);
    jstring text = env->NewStringUTF(digits);
    if (text) {
        callStatic("onPinRequested", g_java.onPinRequested, text);
        env->DeleteLocalRef(text);
    }
}

/* Every admitted session reports its sender; one that has just paired by PIN is remembered. */
void registerClient(void *, const char *deviceId, const char *pk, const char *name) {
    if (g_access.load() != kAccessPin || !pk) return;
    {
        std::lock_guard<std::mutex> lock(g_paired_mutex);
        for (const auto &key : g_paired_keys) {
            if (key == pk) return;
        }
        g_paired_keys.emplace_back(pk);
    }
    LOGI("Paired a new sender");
    JNIEnv *env = currentEnv();
    if (!env) return;
    jstring key = env->NewStringUTF(pk);
    jstring id = env->NewStringUTF(deviceId ? deviceId : "");
    jbyteArray jname = utf8Bytes(env, name);
    if (key && id && jname) callStatic("onSenderPaired", g_java.onSenderPaired, key, id, jname);
    if (key) env->DeleteLocalRef(key);
    if (id) env->DeleteLocalRef(id);
    if (jname) env->DeleteLocalRef(jname);
}

/* Pair-verify of a sender that says it paired before: only if its key is on the list. */
bool checkRegister(void *, const char *pk) {
    if (g_access.load() != kAccessPin) return true;
    std::lock_guard<std::mutex> lock(g_paired_mutex);
    for (const auto &key : g_paired_keys) {
        if (pk && key == pk) return true;
    }
    LOGI("Refused a sender that is not paired with this TV");
    return false;
}

/*
 * Client-access password, as upstream uxplay.cpp answers it: len 0 = open access; len -2 = PIN
 * pairing is the access control, so SETUP needs no HTTP digest authorisation (UxPlay 3af5c23).
 */
const char *passwd(void *, int *len) {
    *len = g_access.load() == kAccessPin ? -2 : 0;
    return nullptr;
}

void logCallback(void *, int level, const char *message) {
    const int priority = level <= LOGGER_ERR ? ANDROID_LOG_ERROR
                       : level <= LOGGER_WARNING ? ANDROID_LOG_WARN
                       : level <= LOGGER_INFO ? ANDROID_LOG_INFO : ANDROID_LOG_DEBUG;
    __android_log_print(priority, "UxPlay", "%s", message ? message : "");
}

void stopLocked() {
    if (g_raop) {
        raop_stop_httpd(g_raop);
        raop_destroy(g_raop);
        g_raop = nullptr;
    }
    if (g_dnssd) {
        dnssd_destroy(g_dnssd);
        g_dnssd = nullptr;
    }
    g_open_connections = 0;
    g_sender_tore_down = false;
}

/* Splits a DNS TXT record (length-prefixed entries) into "key=value" Java strings. */
jobjectArray txtToStringArray(JNIEnv *env, const char *txt, int length) {
    std::vector<std::string> entries;
    for (int offset = 0; txt && offset < length;) {
        int entryLen = static_cast<unsigned char>(txt[offset++]);
        if (offset + entryLen > length) break;
        entries.emplace_back(txt + offset, entryLen);
        offset += entryLen;
    }
    jclass stringClass = env->FindClass("java/lang/String");
    if (!stringClass) return nullptr;
    jobjectArray result = env->NewObjectArray(static_cast<jsize>(entries.size()), stringClass, nullptr);
    env->DeleteLocalRef(stringClass);
    if (!result) return nullptr;
    for (size_t i = 0; i < entries.size(); ++i) {
        jstring value = env->NewStringUTF(entries[i].c_str());  // TXT values are ASCII
        if (!value) return nullptr;
        env->SetObjectArrayElement(result, static_cast<jsize>(i), value);
        env->DeleteLocalRef(value);
    }
    return result;
}

/* ---------------------------------------------------------------- natives */

/*
 * Starts the receiver. Returns the TCP port it listens on (> 0), or a START_* error (< 0).
 * nameUtf8: the receiver name senders list; hwAddr: 6-byte device id (a random, locally
 * administered MAC kept by the app); keyFile: where UxPlay keeps its Ed25519 identity;
 * width/height/maxFps: the display reported in GET /info; access: ACCESS_OPEN or ACCESS_PIN;
 * pairedKeys: senders paired by PIN before; allowTakeover: a new sender replaces the current one
 * (UxPlay "nohold") instead of getting 409; hevc: offer H.265 (feature bit 42); preferredPort:
 * the last port, reused when free because iPhones cache it.
 */
jint nativeStart(JNIEnv *env, jclass, jbyteArray nameUtf8, jbyteArray hwAddr, jstring keyFile, jint width,
                 jint height, jint maxFps, jint access, jobjectArray pairedKeys, jboolean allowTakeover,
                 jboolean hevc, jint preferredPort) {
    std::lock_guard<std::mutex> lock(g_server_mutex);
    stopLocked();
    if (!nameUtf8 || !hwAddr || !keyFile || env->GetArrayLength(hwAddr) != 6 ||
        (access != kAccessOpen && access != kAccessPin)) {
        return kStartBadArguments;
    }
    const jsize nameLen = env->GetArrayLength(nameUtf8);
    if (nameLen <= 0 || nameLen > 255) return kStartBadArguments;
    std::string name(static_cast<size_t>(nameLen), '\0');
    env->GetByteArrayRegion(nameUtf8, 0, nameLen, reinterpret_cast<jbyte *>(&name[0]));
    if (name.find('\0') != std::string::npos) return kStartBadArguments;

    g_access = access;
    g_hevc_enabled = hevc == JNI_TRUE;
    setPairedKeys(env, pairedKeys);

    static std::once_flag ntpOnce;
    std::call_once(ntpOnce, ntp_global_init);

    char address[6];
    env->GetByteArrayRegion(hwAddr, 0, 6, reinterpret_cast<jbyte *>(address));
    char deviceId[18];
    snprintf(deviceId, sizeof(deviceId), "%02x:%02x:%02x:%02x:%02x:%02x",
             static_cast<unsigned char>(address[0]), static_cast<unsigned char>(address[1]),
             static_cast<unsigned char>(address[2]), static_cast<unsigned char>(address[3]),
             static_cast<unsigned char>(address[4]), static_cast<unsigned char>(address[5]));

    raop_callbacks_t callbacks{};
    callbacks.audio_process = audioProcess;
    callbacks.video_process = videoProcess;
    callbacks.video_pause = videoPause;
    callbacks.video_resume = videoResume;
    callbacks.conn_feedback = connFeedback;
    callbacks.conn_reset = connReset;
    callbacks.video_reset = videoReset;
    callbacks.video_set_codec_and_size = videoSetCodecAndSize;
    callbacks.conn_init = connInit;
    callbacks.conn_destroy = connDestroy;
    callbacks.audio_flush = audioFlush;
    callbacks.video_flush = noop;
    callbacks.audio_set_client_volume = audioSetClientVolume;
    callbacks.audio_set_volume = audioSetVolume;
    callbacks.audio_set_metadata = audioSetMetadata;
    callbacks.audio_set_coverart = audioSetCoverart;
    callbacks.audio_stop_coverart_rendering = noop;
    callbacks.audio_remote_control_id = audioRemoteControlId;
    callbacks.audio_set_progress = audioSetProgress;
    callbacks.audio_get_format = audioGetFormat;
    callbacks.mirror_video_running = mirrorVideoRunning;
    callbacks.report_client_request = reportClientRequest;
    callbacks.display_pin = displayPin;
    callbacks.register_client = registerClient;
    callbacks.check_register = checkRegister;
    callbacks.passwd = passwd;
    callbacks.export_dacp = exportDacp;
    callbacks.on_video_play = onVideoPlay;
    callbacks.on_video_scrub = onVideoScrub;
    callbacks.on_video_rate = onVideoRate;
    callbacks.on_video_stop = noop;
    callbacks.on_video_acquire_playback_info = onVideoAcquirePlaybackInfo;
    callbacks.on_video_playlist_remove = onVideoPlaylistRemove;
    callbacks.get_custom_profile = getCustomProfile;

    g_raop = raop_init(&callbacks);
    if (!g_raop) {
        LOGE("raop_init failed");
        return kStartInitFailed;
    }
    raop_set_log_callback(g_raop, logCallback, nullptr);
#ifdef NDEBUG
    raop_set_log_level(g_raop, LOGGER_INFO);
#else
    raop_set_log_level(g_raop, LOGGER_DEBUG);
#endif

    const char *keyPath = env->GetStringUTFChars(keyFile, nullptr);
    // nohold: 0 = a second sender gets 409 while one is connected; 1 = it takes over.
    int init2 = keyPath ? raop_init2(g_raop, allowTakeover ? 1 : 0, deviceId, keyPath) : -1;
    if (keyPath) env->ReleaseStringUTFChars(keyFile, keyPath);
    if (init2 != 0) {
        LOGE("raop_init2 failed");
        raop_destroy(g_raop);
        g_raop = nullptr;
        return kStartInitFailed;
    }

    // The display reported in GET /info; senders size and pace mirroring to it.
    if (width > 0) raop_set_plist(g_raop, "width", width);
    if (height > 0) raop_set_plist(g_raop, "height", height);
    if (maxFps > 0) {
        raop_set_plist(g_raop, "refreshRate", maxFps);
        raop_set_plist(g_raop, "maxFPS", maxFps);
    }
    // 0: a new random PIN for each pairing (shown on the TV by onPinRequested).
    if (access == kAccessPin) raop_set_plist(g_raop, "pin", 0);

    int dnsError = 0;
    // pin_pw: 1 = PIN shown on the TV, 0 = open.
    g_dnssd = dnssd_init(name.c_str(), static_cast<int>(name.size()), address, 6,
                         access == kAccessPin ? 1 : 0, &dnsError);
    if (!g_dnssd) {
        LOGE("dnssd_init failed: %d", dnsError);
        stopLocked();
        return kStartInitFailed;
    }
    // Feature bits as upstream uxplay.cpp sets them for a mirroring-only receiver: no HLS video
    // (bits 0, 4); bit 42 SupportsScreenMultiCodec only with a hardware HEVC decoder (iOS 27
    // sends H.265 regardless of it, UxPlay #535); bit 27 (legacy pairing) only in PIN mode.
    dnssd_set_airplay_features(g_dnssd, 0, 0);
    dnssd_set_airplay_features(g_dnssd, 4, 0);
    dnssd_set_airplay_features(g_dnssd, 42, g_hevc_enabled ? 1 : 0);
    dnssd_set_airplay_features(g_dnssd, 27, access == kAccessPin ? 1 : 0);

    unsigned short tcp[3] = {0, 0, 0};
    unsigned short udp[3] = {0, 0, 0};
    raop_set_tcp_ports(g_raop, tcp);
    raop_set_udp_ports(g_raop, udp);
    unsigned short port = preferredPort > 0 && preferredPort <= 65535 ? static_cast<unsigned short>(preferredPort) : 0;
    if (raop_start_httpd(g_raop, &port) < 0) {
        if (port == 0) {
            LOGE("raop_start_httpd failed");
            stopLocked();
            return kStartNoPort;
        }
        LOGI("Port %d is taken, using another one", static_cast<int>(preferredPort));
        port = 0;
        if (raop_start_httpd(g_raop, &port) < 0) {
            LOGE("raop_start_httpd failed");
            stopLocked();
            return kStartNoPort;
        }
    }
    raop_set_port(g_raop, port);
    // Copies the pairing public key into the dnssd record, so it must precede building TXT.
    raop_set_dnssd(g_raop, g_dnssd);
    if (dnssd_register_raop(g_dnssd, port) != 0 || dnssd_register_airplay(g_dnssd, port) != 0) {
        LOGE("Could not build DNS-SD TXT records");
        stopLocked();
        return kStartTxtFailed;
    }
    LOGI("Receiver listening on port %u (access %d, hevc %d)", port, static_cast<int>(access), hevc ? 1 : 0);
    return static_cast<jint>(port);
}

void nativeStop(JNIEnv *env, jclass) {
    {
        std::lock_guard<std::mutex> lock(g_server_mutex);
        stopLocked();
    }
    // The protocol threads are joined by now: no callback can hold the buffers.
    {
        std::lock_guard<std::mutex> lock(g_video_buffer.mutex());
        g_video_buffer.release(env);
    }
    {
        std::lock_guard<std::mutex> lock(g_audio_buffer.mutex());
        g_audio_buffer.release(env);
    }
}

jboolean nativeIsRunning(JNIEnv *, jclass) {
    std::lock_guard<std::mutex> lock(g_server_mutex);
    return g_raop && raop_is_running(g_raop) ? JNI_TRUE : JNI_FALSE;
}

/* Ends the current sender's session from the TV (Back key, or another source taking the
 * screen): its connections close while the receiver keeps listening. */
void nativeDisconnect(JNIEnv *, jclass) {
    std::lock_guard<std::mutex> lock(g_server_mutex);
    if (!g_raop) return;
    LOGI("Ending the session from the TV");
    raop_remove_known_connections(g_raop);
}

/* TXT record of service 0 (_raop._tcp) or 1 (_airplay._tcp) as "key=value" strings. */
jobjectArray nativeTxtRecord(JNIEnv *env, jclass, jint service) {
    std::lock_guard<std::mutex> lock(g_server_mutex);
    int length = 0;
    const char *txt = nullptr;
    if (g_dnssd) txt = service == 0 ? dnssd_get_raop_txt(g_dnssd, &length) : dnssd_get_airplay_txt(g_dnssd, &length);
    return txtToStringArray(env, txt, length);
}

void nativeSetPairedKeys(JNIEnv *env, jclass, jobjectArray keys) { setPairedKeys(env, keys); }

/* A thread that calls into Java the way UxPlay's do, then ends (Android 6 aborted here). */
void nativeTestThreadExit(JNIEnv *, jclass) {
    std::thread([] { currentEnv(); }).join();
}

const JNINativeMethod kNatives[] = {
    {"nativeStart", "([B[BLjava/lang/String;IIII[Ljava/lang/String;ZZI)I", reinterpret_cast<void *>(nativeStart)},
    {"nativeStop", "()V", reinterpret_cast<void *>(nativeStop)},
    {"nativeIsRunning", "()Z", reinterpret_cast<void *>(nativeIsRunning)},
    {"nativeDisconnect", "()V", reinterpret_cast<void *>(nativeDisconnect)},
    {"nativeTxtRecord", "(I)[Ljava/lang/String;", reinterpret_cast<void *>(nativeTxtRecord)},
    {"nativeSetPairedKeys", "([Ljava/lang/String;)V", reinterpret_cast<void *>(nativeSetPairedKeys)},
    {"nativeTestThreadExit", "()V", reinterpret_cast<void *>(nativeTestThreadExit)},
};

bool bindJava(JNIEnv *env) {
    jclass local = env->FindClass(kNativeClass);
    if (!local) return false;
    g_java.cls = static_cast<jclass>(env->NewGlobalRef(local));
    struct Binding {
        jmethodID *slot;
        const char *name;
        const char *signature;
    } bindings[] = {
        {&g_java.onConnectionOpened, "onConnectionOpened", "()V"},
        {&g_java.onSessionEnded, "onSessionEnded", "(Z)V"},
        {&g_java.onClientRequest, "onClientRequest", "(Ljava/lang/String;[B[B)Z"},
        {&g_java.onMirrorStarted, "onMirrorStarted", "(ZII)V"},
        {&g_java.onMirrorRunning, "onMirrorRunning", "(Z)V"},
        {&g_java.onVideo, "onVideo", "(Ljava/nio/ByteBuffer;IIJI)V"},
        {&g_java.onVideoPaused, "onVideoPaused", "(Z)V"},
        {&g_java.onAudioFormat, "onAudioFormat", "(IIZZ)V"},
        {&g_java.onAudio, "onAudio", "(Ljava/nio/ByteBuffer;IIJ)V"},
        {&g_java.onAudioFlush, "onAudioFlush", "()V"},
        {&g_java.onVolume, "onVolume", "(F)V"},
        {&g_java.onPinRequested, "onPinRequested", "(Ljava/lang/String;)V"},
        {&g_java.onSenderPaired, "onSenderPaired", "(Ljava/lang/String;Ljava/lang/String;[B)V"},
        {&g_java.onFeedback, "onFeedback", "()V"},
    };
    for (auto &b : bindings) {
        *b.slot = env->GetStaticMethodID(local, b.name, b.signature);
        if (!*b.slot) {
            LOGE("MirrorNative.%s%s is missing", b.name, b.signature);
            env->DeleteLocalRef(local);
            return false;
        }
    }
    const jint count = static_cast<jint>(sizeof(kNatives) / sizeof(kNatives[0]));
    const bool ok = env->RegisterNatives(local, kNatives, count) == JNI_OK;
    env->DeleteLocalRef(local);
    return ok;
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *) {
    nimovo_mirror::setJavaVm(vm);
    JNIEnv *env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    if (!bindJava(env)) {
        clearException(env, "JNI_OnLoad");
        return JNI_ERR;
    }
    return JNI_VERSION_1_6;
}
