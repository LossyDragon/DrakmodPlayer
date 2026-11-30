//
// Created by Lossy on 6/10/2026.
//
#include <exception>
#include <type_traits>
#include "player-common.h"
#include "player.h"

constexpr const char* TAG = "Drakplayer JNI";

#define METHOD(type, name) JNIEXPORT type JNICALL Java_com_lossydragon_renderer_Player_##name

#define BACKEND_OPENMPT 0
#define BACKEND_LIBXMP 1
#define BACKEND_INVALID -1

static std::atomic<int> g_backend(BACKEND_INVALID);

static bool isOpenMpt() {
  return g_backend == BACKEND_OPENMPT;
}

static bool checkBackend(JNIEnv* env, const char* method) {
  if (g_backend != BACKEND_INVALID) return true;
  LOG_ERROR("%s() - invalid backend", method);
  jclass cls = env->FindClass("java/lang/IllegalStateException");
  if (cls) env->ThrowNew(cls, "no backend selected");
  return false;
}

static void throwBadBackend(JNIEnv* env) {
  jclass cls = env->FindClass("java/lang/IllegalArgumentException");
  if (cls) env->ThrowNew(cls, "unknown backend id");
}

// A C++ exception (std::bad_alloc on a huge file, say) must never unwind into the VM: that
// aborts the process. Every entry point runs through here, which logs it and reports failure.
template <typename R, typename F>
static R guarded(const char* method, R fallback, F&& body) {
  try {
    return body();
  } catch (const std::exception& e) {
    LOG_ERROR("%s() - native exception: %s", method, e.what());
  } catch (...) {
    LOG_ERROR("%s() - unknown native exception", method);
  }
  return fallback;
}

template <typename F>
static void guarded(const char* method, F&& body) {
  guarded(method, 0, [&]() {
    body();
    return 0;
  });
}

// Keeps a parameter out of template deduction, so literals convert to the backend's own types.
template <typename T>
using Plain = std::common_type_t<T>;

// Runs the selected backend's function; `fallback` (with a Java exception pending) when none is selected.
template <typename R, typename... A>
static R dispatch(JNIEnv* env, const char* method, Plain<R> fallback, R (*mpt)(JNIEnv*, A...), R (*xmp)(JNIEnv*, A...), Plain<A>... args) {
  return guarded(method, fallback, [&]() -> R {
    if (!checkBackend(env, method)) return fallback;
    return (isOpenMpt() ? mpt : xmp)(env, args...);
  });
}

template <typename... A>
static void dispatch(JNIEnv* env, const char* method, void (*mpt)(JNIEnv*, A...), void (*xmp)(JNIEnv*, A...), Plain<A>... args) {
  guarded(method, [&]() {
    if (checkBackend(env, method)) (isOpenMpt() ? mpt : xmp)(env, args...);
  });
}

extern "C" {

// Runs on the thread that loads the library, before any native method can be called.
JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
  JNIEnv* env = nullptr;
  if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
  if (!initFieldIds(env)) {
    LOG_ERROR("JNI_OnLoad() - a model class or field is missing");
    return JNI_ERR;
  }
  return JNI_VERSION_1_6;
}

METHOD(void, setBackend)(JNIEnv* env, jobject, jint backend) {
  if (backend != BACKEND_OPENMPT && backend != BACKEND_LIBXMP) {
    throwBadBackend(env);
    return;
  }
  LOG_INFO("setBackend() - switching to %s", backend == BACKEND_OPENMPT ? "openmpt" : "libxmp");
  g_backend = backend;
}

METHOD(void, deinitInactive)(JNIEnv* env, jobject) {
  guarded("deinitInactive", [&]() {
    if (!checkBackend(env, "deinitInactive")) return;
    if (isOpenMpt()) {
      LOG_INFO("deinitInactive() - freeing libxmp context");
      xmp_freeContext(env);
    } else {
      LOG_INFO("deinitInactive() - freeing openmpt context");
      openmpt_freeContext(env);
    }
  });
}

METHOD(jboolean, init)(JNIEnv* env, jobject, jint rate, jint ms, jint mode, jint channels, jint api, jint flags) {
  return dispatch(env, "init", JNI_FALSE, openmpt_init, xmp_init, rate, ms, mode, channels, api, flags);
}

METHOD(jint, deinit)(JNIEnv* env, jobject) {
  return dispatch(env, "deinit", -1, openmpt_deinit, xmp_deinit);
}

METHOD(jint, loadModuleFd)(JNIEnv* env, jobject, jint fd, jobject modInfo) {
  return guarded("loadModuleFd", -1, [&]() -> jint {
    if (!checkBackend(env, "loadModuleFd")) {
      close(fd); // ownership was transferred by ParcelFileDescriptor.detachFd()
      return -1;
    }
    return isOpenMpt() ? openmpt_loadFd(env, fd, modInfo) : xmp_loadFd(env, fd, modInfo);
  });
}

METHOD(jboolean, testModuleFd)(JNIEnv* env, jobject, jint fd, jobject modInfo) {
  // Either is safe to call regardless of chosen backend.
  return guarded("testModuleFd", JNI_FALSE, [&]() -> jboolean {
    return isOpenMpt() ? openmpt_testFd(env, fd, modInfo) : xmp_testFd(env, fd, modInfo);
  });
}

METHOD(jint, startPlayer)(JNIEnv* env, jobject, jint rate, jint format) {
  return dispatch(env, "startPlayer", -1, openmpt_startPlayer, xmp_startPlayer, rate, format);
}

METHOD(jint, endPlayer)(JNIEnv* env, jobject) {
  return dispatch(env, "endPlayer", -1, openmpt_endPlayer, xmp_endPlayer);
}

METHOD(jint, playAudio)(JNIEnv* env, jobject) {
  return checkBackend(env, "playAudio") ? restart_audio() : -1;
}

METHOD(jint, releaseModule)(JNIEnv* env, jobject) {
  return dispatch(env, "releaseModule", -1, openmpt_releaseModule, xmp_releaseModule);
}

METHOD(jboolean, hasAudioDisconnected)(JNIEnv*, jobject) {
  return has_audio_disconnected() ? JNI_TRUE : JNI_FALSE;
}

METHOD(jboolean, hasModuleEnded)(JNIEnv* env, jobject) {
  return checkBackend(env, "hasModuleEnded") && has_module_ended() ? JNI_TRUE : JNI_FALSE;
}

METHOD(void, setPlaying)(JNIEnv* env, jobject, jboolean value) {
  dispatch(env, "setPlaying", openmpt_setPlaying, xmp_setPlaying, value);
}

METHOD(void, setLoopMode)(JNIEnv* env, jobject, jboolean loop) {
  dispatch(env, "setLoopMode", openmpt_setLoopMode, xmp_setLoopMode, loop);
}

METHOD(jint, seek)(JNIEnv* env, jobject, jint time, jboolean precise) {
  return dispatch(env, "seek", -1, openmpt_seek, xmp_seek, time, precise);
}

METHOD(jint, mute)(JNIEnv* env, jobject, jint chn, jint status) {
  return dispatch(env, "mute", -1, openmpt_mute, xmp_mute, chn, status);
}

METHOD(void, getFrameInfo)(JNIEnv* env, jobject, jobject frameInfo) {
  dispatch(env, "getFrameInfo", openmpt_getFrameInfo, xmp_getFrameInfo, frameInfo);
}

METHOD(jint, setPlayer)(JNIEnv* env, jobject, jint parm, jint value) {
  return dispatch(env, "setPlayer", -1, openmpt_setPlayer, xmp_setPlayer, parm, value);
}

METHOD(jint, getPlayer)(JNIEnv* env, jobject, jint parm) {
  return dispatch(env, "getPlayer", 0, openmpt_getPlayer, xmp_getPlayer, parm);
}

METHOD(void, getModVars)(JNIEnv* env, jobject, jobject modVars) {
  dispatch(env, "getModVars", openmpt_getModVars, xmp_getModVars, modVars);
}

// Both format lists are static library data, so this works for either backend at any time,
// independent of (and without touching) the one currently selected.
METHOD(jobjectArray, getFormats)(JNIEnv* env, jobject, jint backend) {
  return guarded("getFormats", static_cast<jobjectArray>(nullptr), [&]() -> jobjectArray {
    if (backend != BACKEND_OPENMPT && backend != BACKEND_LIBXMP) {
      throwBadBackend(env);
      return nullptr;
    }
    return backend == BACKEND_OPENMPT ? openmpt_getFormats(env) : xmp_getFormats(env);
  });
}

METHOD(void, getChannelData)(JNIEnv* env, jobject, jobject channelInfo) {
  dispatch(env, "getChannelData", openmpt_getChannelData, xmp_getChannelData, channelInfo);
}

METHOD(jint, getPatternRows)(JNIEnv* env, jobject, jint pat) {
  return dispatch(env, "getPatternRows", 0, openmpt_getPatternRows, xmp_getPatternRows, pat);
}

METHOD(void, getPatternRow)(JNIEnv* env, jobject, jint pat, jint row, jbyteArray rowNotes, jbyteArray rowInstruments, jbyteArray rowFxType, jbyteArray rowFxParm, jbyteArray rowFx2Type, jbyteArray rowFx2Parm) {
  dispatch(env, "getPatternRow", openmpt_getPatternRow, xmp_getPatternRow, pat, row, rowNotes, rowInstruments, rowFxType, rowFxParm, rowFx2Type, rowFx2Parm);
}

METHOD(void, getSampleData)(JNIEnv* env, jobject, jint chn, jint width, jbyteArray buffer) {
  dispatch(env, "getSampleData", openmpt_getSampleData, xmp_getSampleData, chn, width, buffer);
}

METHOD(jboolean, setSequence)(JNIEnv* env, jobject, jint seq) {
  return dispatch(env, "setSequence", JNI_FALSE, openmpt_setSequence, xmp_setSequence, seq);
}

METHOD(void, getAudioStats)(JNIEnv* env, jobject, jobject info) {
  guarded("getAudioStats", [&]() {
    if (checkBackend(env, "getAudioStats")) publishAudioStats(env, info);
  });
}

METHOD(jint, setResampler)(JNIEnv* env, jobject, jint mode) {
  return guarded("setResampler", 0, [&]() -> jint {
    if (!checkBackend(env, "setResampler")) return 0;
    if (!isOpenMpt()) {
      LOG_WARN("setResampler() - libxmp backend does not support resampler");
      return 0;
    }
    return openmpt_setResampler(env, mode);
  });
}
}
