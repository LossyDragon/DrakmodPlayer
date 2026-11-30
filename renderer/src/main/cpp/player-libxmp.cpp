//
// Created by Lossy on 6/10/2026.
//

#include "player-common.h"
#include "player.h"
#include "xmp.h"
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <memory>
#include <mutex>

constexpr const char* TAG = "Drakplayer (libxmp) JNI";

constexpr double C4_PERIOD = 428.0; // libxmp's mixer reference period
static_assert(MAX_CHANNELS == XMP_MAX_CHANNELS, "the shared publish structs assume libxmp's channel limit");

extern "C" double xmp_extra_c5spd(xmp_context ctx, int smp); // xmp-extras.c

// Audio-thread view of the context: set by init, nulled (with the callback drained) before free.
static std::atomic<xmp_context> g_render_ctx(nullptr);
// passed as the loop arg to xmp_play_buffer: 0 = loop forever (repeat-one), 1 = play once
static std::atomic<int> g_loop_flag(1);

// Published by the render callback, tagged with the stream frame it ends at; empty while stopped.
struct FrameSnapshot {
  bool valid = false;
  xmp_frame_info fi{};
};
static DelayLine<FrameSnapshot, SNAPSHOT_SLOTS> g_frame;
static std::atomic<int> g_snapshot_interval(0); // frames between snapshots
static int g_frames_since_snapshot = 0;         // audio thread only

static xmp_subinstrument* getSubinstrument(const xmp_module_info& mi, int ins, int key) {
  if (!mi.mod || ins < 0 || ins >= mi.mod->ins || key < 0 || key >= XMP_MAX_KEYS) return nullptr;
  if (mi.mod->xxi[ins].map[key].ins == 0xff) return nullptr;

  int mapped = mi.mod->xxi[ins].map[key].ins;
  if (mapped < 0 || mapped >= mi.mod->xxi[ins].nsm) return nullptr;

  return &mi.mod->xxi[ins].sub[mapped];
}

static const char* xmpErrorString(int code) {
  static constexpr std::array<const char*, 9> table = {
    "",                     // 0 unused
    "End of module",        // XMP_END = 1
    "Internal error",       // XMP_ERROR_INTERNAL = 2
    "Unsupported format",   // XMP_ERROR_FORMAT = 3
    "Error loading file",   // XMP_ERROR_LOAD = 4
    "Error depacking file", // XMP_ERROR_DEPACK = 5
    "System error",         // XMP_ERROR_SYSTEM = 6
    "Invalid parameter",    // XMP_ERROR_INVALID = 7
    "Invalid player state", // XMP_ERROR_STATE = 8
  };
  int idx = std::abs(code);
  if (idx >= static_cast<int>(table.size())) return "Unknown error";
  return table[idx];
}

struct XmpPlayerState {
  static XmpPlayerState& instance() {
    static XmpPlayerState s;
    return s;
  }

  XmpPlayerState(const XmpPlayerState&) = delete;
  XmpPlayerState& operator=(const XmpPlayerState&) = delete;

  std::unique_lock<std::mutex> lock() {
    return std::unique_lock<std::mutex>(mutex);
  }

  // Serialises engine-thread mutations against visualisation readers. Never taken by the audio thread.
  std::mutex mutex;
  bool initialized = false;
  bool mod_is_loaded = false;
  bool playing = false;
  int actual_rate = 0;
  int sequence = 0;
  int decay = 4;

  xmp_context ctx = nullptr;
  xmp_module_info mi{};

  std::array<int, XMP_MAX_CHANNELS> cur_vol{};
  std::array<int, XMP_MAX_CHANNELS> hold_vol{};
  std::array<int, XMP_MAX_CHANNELS> last_key{};
  std::vector<double> c5spd; // per sample, fixed at load

private:
  XmpPlayerState() = default;
};

static int render_xmp(void* audioData, int32_t numFrames, int32_t numChannels, int32_t bytesPerSample) {
  const int numBytes = numFrames * numChannels * bytesPerSample;
  xmp_context ctx = g_render_ctx.load(std::memory_order_acquire);
  if (ctx == nullptr) {
    memset(audioData, 0, numBytes);
    return 0;
  }
  int ret = xmp_play_buffer(ctx, audioData, numBytes, g_loop_flag.load(std::memory_order_relaxed));
  g_frames_since_snapshot += numFrames;
  if (g_frames_since_snapshot >= g_snapshot_interval.load(std::memory_order_relaxed)) {
    g_frames_since_snapshot = 0;
    g_frame.push(audio_render_frame() + numFrames, [&](FrameSnapshot& s) {
      s.valid = true;
      xmp_get_frame_info(ctx, &s.fi);
    });
  }
  // libxmp reports end of module as -XMP_END; any error also ends playback
  return ret < 0 ? -1 : 0;
}

// Callers hold state.mutex and have the callback drained (RenderPause or set_playing(0)).
static void drop_module(XmpPlayerState& state) {
  if (state.mod_is_loaded && state.ctx) xmp_release_module(state.ctx);
  state.mod_is_loaded = false;
  state.playing = false;
  state.mi = {};
  g_frame.reset();
  clear_module_ended();
}

static void destroy_context(XmpPlayerState& state) {
  set_playing(0);
  g_render_ctx.store(nullptr, std::memory_order_release);
  drop_module(state);
  if (state.ctx) {
    xmp_free_context(state.ctx);
    state.ctx = nullptr;
  }
  state.initialized = false;
}

jboolean xmp_init(JNIEnv* env, jint rate, jint ms, jint mode, jint channels, jint api, jint flags) {
  LOG_INFO("init() called - rate: %d, ms: %d, tid: %d", rate, ms, gettid());

  XmpPlayerState& state = XmpPlayerState::instance();
  std::unique_lock<std::mutex> lock = state.lock();

  if (state.ctx) {
    LOG_WARN("init() - context already exists, destroying it first");
    destroy_context(state);
  }

  xmp_context ctx = xmp_create_context();
  if (!ctx) {
    LOG_ERROR("init() failed - could not create context");
    return JNI_FALSE;
  }

  int actual_rate = open_audio(rate, ms, mode, channels, api, flags);
  if (actual_rate < 0) {
    LOG_ERROR("init() failed - could not open audio");
    xmp_free_context(ctx);
    return JNI_FALSE;
  }

  state.ctx = ctx;
  state.actual_rate = actual_rate;
  g_snapshot_interval.store(actual_rate / SNAPSHOT_HZ, std::memory_order_relaxed);
  g_render_ctx.store(ctx, std::memory_order_release);
  set_render_callback(render_xmp);

  if (actual_rate != rate) {
    LOG_INFO("init() - sample rate adjusted: requested=%d, actual=%d", rate, actual_rate);
  }


  state.initialized = true;
  LOG_INFO("init() completed successfully - actual_rate=%d", actual_rate);

  return JNI_TRUE;
}

jboolean xmp_setSequence(JNIEnv* env, jint seq) {
  XmpPlayerState& state = XmpPlayerState::instance();
  RenderPause pause;
  std::unique_lock<std::mutex> lock = state.lock();
  const xmp_module_info& mi = state.mi;

  if (!state.ctx || !state.mod_is_loaded || !mi.seq_data) return JNI_FALSE;
  if (seq < 0 || seq >= mi.num_sequences) return JNI_FALSE;
  if (mi.seq_data[seq].duration <= 0) return JNI_FALSE;
  if (state.sequence == seq) return JNI_FALSE;

  state.sequence = seq;
  xmp_set_position(state.ctx, mi.seq_data[seq].entry_point);
  xmp_play_buffer(state.ctx, nullptr, 0, 0);
  g_frame.reset();
  clear_module_ended();

  return JNI_TRUE;
}

jboolean xmp_testFd(JNIEnv* env, jint fd, jobject modInfo) {
  LOG_INFO("testModuleFd() called - fd: %d, tid: %d", fd, gettid());

  UniqueFd owned(fd); // ownership was transferred by ParcelFileDescriptor.detachFd()
  lseek(fd, 0, SEEK_SET);
  std::vector<unsigned char> data = readFd(fd);
  if (data.empty()) {
    LOG_ERROR("testModuleFd() - failed to read fd %d", fd);
    return JNI_FALSE;
  }

  xmp_test_info ti{};
  int res = xmp_test_module_from_memory(data.data(), static_cast<long>(data.size()), &ti);

  LOG_DEBUG("testModuleFd() - test result: %d", res);

  if (res == 0) {
    LOG_INFO("testModuleFd() - valid module: '%s' (type: %s)", ti.name, ti.type);

    const ModuleCharset charset = charsetForFormat(ti.type);
    if (!setModInfo(env, modInfo, decodeModuleText(ti.name, charset), decodeModuleText(ti.type, charset))) {
      LOG_ERROR("testModuleFd() - failed to create Java strings");
      return JNI_FALSE;
    }

    LOG_DEBUG("testModuleFd() - successfully populated modInfo");
  } else {
    LOG_WARN("testModuleFd() - not a valid module, error: %d, fd: %d", res, fd);
  }

  return res == 0 ? JNI_TRUE : JNI_FALSE;
}

jint xmp_deinit(JNIEnv* env) {
  LOG_INFO("deinit() called - tid: %d", gettid());

  XmpPlayerState& state = XmpPlayerState::instance();
  {
    std::unique_lock<std::mutex> lock = state.lock();
    destroy_context(state);
  }

  close_audio();
  LOG_INFO("deinit() completed - tid: %d", gettid());

  return 0;
}

jint xmp_endPlayer(JNIEnv* env) {
  LOG_INFO("endPlayer() called - tid: %d", gettid());

  XmpPlayerState& state = XmpPlayerState::instance();
  std::unique_lock<std::mutex> lock = state.lock();

  if (state.playing) {
    set_playing(0);
    state.playing = false;
    if (state.ctx) xmp_end_player(state.ctx);
    g_frame.reset();
  }

  LOG_INFO("endPlayer() completed - tid: %d", gettid());
  return 0;
}

jint xmp_getPatternRows(JNIEnv* env, jint pat) {
  XmpPlayerState& state = XmpPlayerState::instance();
  std::unique_lock<std::mutex> lock = state.lock();
  if (!state.mod_is_loaded || !state.mi.mod) return 0;

  const xmp_module_info& mi = state.mi;
  if (pat < 0 || pat >= mi.mod->pat) return 0;

  const xmp_pattern* xxp = mi.mod->xxp[pat];
  return xxp ? xxp->rows : 0;
}

jint xmp_getPlayer(JNIEnv* env, jint parm) {
  XmpPlayerState& state = XmpPlayerState::instance();
  std::unique_lock<std::mutex> lock = state.lock();
  if (!state.ctx) return 0;
  return xmp_get_player(state.ctx, parm);
}

jint xmp_loadFd(JNIEnv* env, jint fd, jobject modInfo) {
  LOG_INFO("loadModuleFd() called - fd: %d, tid: %d", fd, gettid());
  std::unique_ptr<FILE, decltype(&fclose)> file(fdopen(fd, "rb"), fclose);
  if (!file) {
    LOG_ERROR("loadModuleFd() - fdopen failed: %s", strerror(errno));
    close(fd);
    return -1;
  }

  xmp_test_info ti{};
  int res = xmp_test_module_from_file(file.get(), &ti);

  if (res != 0) {
    LOG_WARN("loadModuleFd() - test failed: %d", res);
    return -2;
  }

  const ModuleCharset charset = charsetForFormat(ti.type);
  setModInfo(env, modInfo, decodeModuleText(ti.name, charset), decodeModuleText(ti.type, charset));

  rewind(file.get());

  struct stat statbuf{};
  if (fstat(fd, &statbuf) != 0) {
    LOG_ERROR("loadModuleFd() - fstat failed: %s", strerror(errno));
    return -3;
  }

  XmpPlayerState& state = XmpPlayerState::instance();
  RenderPause pause;
  pause.stay_stopped(); // loading ends the player; Kotlin restarts it via startPlayer
  std::unique_lock<std::mutex> lock = state.lock();
  if (!state.ctx) {
    LOG_ERROR("loadModuleFd() - no context");
    return -4;
  }

  drop_module(state);
  res = xmp_load_module_from_file(state.ctx, file.get(), static_cast<off_t>(statbuf.st_size));

  if (res == 0) {
    xmp_get_module_info(state.ctx, &state.mi);
    state.c5spd.resize(state.mi.mod->smp);
    for (int i = 0; i < state.mi.mod->smp; i++) state.c5spd[i] = xmp_extra_c5spd(state.ctx, i);
    state.sequence = 0;
    state.mod_is_loaded = true;
    LOG_INFO("loadModuleFd() - loaded: %s", ti.name);
  } else {
    state.mi = {};
    LOG_WARN("loadModuleFd() - load failed: %s (%d)", xmpErrorString(res), res);
  }

  return res;
}

jint xmp_mute(JNIEnv* env, jint chn, jint status) {
  XmpPlayerState& state = XmpPlayerState::instance();
  if (status < 0) {
    // A query only reads a flag the renderer never writes: no need to silence the callback.
    std::unique_lock<std::mutex> lock = state.lock();
    if (!state.ctx) return -1;
    return xmp_channel_mute(state.ctx, chn, status);
  }
  RenderPause pause;
  std::unique_lock<std::mutex> lock = state.lock();
  if (!state.ctx) return -1;
  return xmp_channel_mute(state.ctx, chn, status);
}

jint xmp_releaseModule(JNIEnv* env) {
  XmpPlayerState& state = XmpPlayerState::instance();
  RenderPause pause;
  pause.stay_stopped();
  std::unique_lock<std::mutex> lock = state.lock();
  drop_module(state);
  return 0;
}

jint xmp_seek(JNIEnv* env, jint time, jboolean precise) {
  XmpPlayerState& state = XmpPlayerState::instance();
  RenderPause pause;
  std::unique_lock<std::mutex> lock = state.lock();
  if (!state.ctx) return -1;
  g_frame.reset(); // show the new position at once instead of the buffered tail
  return precise ? xmp_seek_time_frame(state.ctx, time) : xmp_seek_time(state.ctx, time);
}

jint xmp_setPlayer(JNIEnv* env, jint parm, jint value) {
  XmpPlayerState& state = XmpPlayerState::instance();
  RenderPause pause;
  std::unique_lock<std::mutex> lock = state.lock();
  if (!state.ctx) return -1;
  auto res = xmp_set_player(state.ctx, parm, value);
  if (res != 0) LOG_WARN("xmp_set_player(%d, %d): %s (%d)", parm, value, xmpErrorString(res), res);
  return res;
}

jint xmp_startPlayer(JNIEnv* env, jint rate, jint format) {
  XmpPlayerState& state = XmpPlayerState::instance();
  RenderPause pause;
  pause.stay_stopped(); // set_playing(1) below decides, and also clears module_ended
  std::unique_lock<std::mutex> lock = state.lock();

  if (!state.ctx || !state.mod_is_loaded) {
    LOG_ERROR("startPlayer() - no module loaded");
    return -XMP_ERROR_STATE;
  }

  int use_rate = state.actual_rate > 0 ? state.actual_rate : rate;
  LOG_INFO("startPlayer() - requested: %d, using: %d, tid: %d", rate, use_rate, gettid());

  state.last_key.fill(-1);
  state.cur_vol.fill(0);
  state.hold_vol.fill(0);
  g_frame.reset();

  set_render_callback(render_xmp);
  int ret = xmp_start_player(state.ctx, use_rate, get_effective_format_flags());
  if (ret == 0) {
    state.playing = true;
    set_playing(1);
  } else {
    state.playing = false;
    LOG_WARN("startPlayer() - xmp_start_player: %s (%d)", xmpErrorString(ret), ret);
  }

  LOG_INFO("startPlayer() completed - result: %d, tid: %d", ret, gettid());
  return ret;
}

jobjectArray xmp_getFormats(JNIEnv* env) {
  std::vector<std::string> items;
  for (const char* const* list = xmp_get_format_list(); list && *list; list++) items.emplace_back(*list);
  return toStringArray(env, items);
}

void xmp_getChannelData(JNIEnv* env, jobject channelInfo) {
  XmpPlayerState& state = XmpPlayerState::instance();
  ChannelData d;

  {
    std::unique_lock<std::mutex> lock = state.lock();
    if (!state.initialized || !state.mod_is_loaded || !state.playing || !state.mi.mod) return;

    static thread_local FrameSnapshot snap; // 1.6 KB; keep it off the stack of UI threads
    if (!g_frame.read(audio_presented_frame(), snap) || !snap.valid) return;

    const xmp_module_info& mi = state.mi;
    const xmp_frame_info& fi = snap.fi;
    d.count = std::min<int>(mi.mod->chn, XMP_MAX_CHANNELS);
    const int vol_base = mi.vol_base > 0 ? mi.vol_base : 0x40;

    for (int i = 0; i < d.count; i++) {
      const xmp_channel_info& ci = fi.channel_info[i];

      if (ci.event.vol > 0) state.hold_vol[i] = ci.event.vol * 0x40 / vol_base;

      state.cur_vol[i] = std::max(0, state.cur_vol[i] - state.decay);

      int key = -1;
      if (ci.event.note > 0 && ci.event.note <= 0x80) {
        key = ci.event.note - 1;
        state.last_key[i] = key;
        if (xmp_subinstrument* sub = getSubinstrument(mi, ci.instrument, key)) state.cur_vol[i] = sub->vol * 0x40 / vol_base;
      }
      if (ci.event.vol > 0) {
        key = state.last_key[i];
        state.cur_vol[i] = ci.event.vol * 0x40 / vol_base;
      }

      d.volumes[i] = state.cur_vol[i];
      d.holdVols[i] = state.hold_vol[i];
      d.keys[i] = key;
      d.instruments[i] = (ci.instrument == 0xff) ? -1 : ci.instrument; // -1 = no instrument, same as openmpt
      d.finalVols[i] = ci.volume;
      d.pans[i] = ci.pan;
      d.periods[i] = static_cast<int>(ci.period) >> 8;
      d.positions[i] = static_cast<int>(ci.position);
      d.pitchbends[i] = static_cast<int>(ci.pitchbend);
      d.notes[i] = static_cast<int>(ci.note);
      d.samples[i] = static_cast<int>(ci.sample);
    }
  }

  publishChannelData(env, channelInfo, d);
}

void xmp_getFrameInfo(JNIEnv* env, jobject frameInfo) {
  static thread_local FrameSnapshot snap;
  if (!g_frame.read(audio_presented_frame(), snap) || !snap.valid) return;
  const xmp_frame_info& fi = snap.fi;

  env->SetIntField(frameInfo, g_frameInfo.pos, fi.pos);
  env->SetIntField(frameInfo, g_frameInfo.pattern, fi.pattern);
  env->SetIntField(frameInfo, g_frameInfo.row, fi.row);
  env->SetIntField(frameInfo, g_frameInfo.numRows, fi.num_rows);
  env->SetIntField(frameInfo, g_frameInfo.frame, fi.frame);
  env->SetIntField(frameInfo, g_frameInfo.speed, fi.speed);
  env->SetIntField(frameInfo, g_frameInfo.bpm, fi.bpm);
  env->SetIntField(frameInfo, g_frameInfo.time, fi.time);
  env->SetIntField(frameInfo, g_frameInfo.totalTime, fi.total_time);
  env->SetIntField(frameInfo, g_frameInfo.bufferSize, fi.buffer_size);
  env->SetIntField(frameInfo, g_frameInfo.volume, fi.volume);
  env->SetIntField(frameInfo, g_frameInfo.loopCount, fi.loop_count);
  env->SetIntField(frameInfo, g_frameInfo.virtChannels, fi.virt_channels);
  env->SetIntField(frameInfo, g_frameInfo.virtUsed, fi.virt_used);
  env->SetIntField(frameInfo, g_frameInfo.sequence, fi.sequence);
}

void xmp_getModVars(JNIEnv* env, jobject modVars) {
  XmpPlayerState& state = XmpPlayerState::instance();
  ModVarsData d;
  d.engine = "libxmp";

  {
    std::unique_lock<std::mutex> lock = state.lock();
    if (!state.initialized || !state.mod_is_loaded || !state.mi.mod) {
      LOG_WARN("getModVars() - module not loaded - tid: %d", gettid());
      return;
    }
    const xmp_module_info& mi = state.mi;
    const ModuleCharset charset = charsetForFormat(mi.mod->type);
    d.name = decodeModuleText(mi.mod->name, charset);
    d.type = decodeModuleText(mi.mod->type, charset);
    d.comment = decodeModuleText(mi.comment, charset);
    d.pat = mi.mod->pat;
    d.trk = mi.mod->trk;
    d.chn = mi.mod->chn;
    d.ins = mi.mod->ins;
    d.smp = mi.mod->smp;
    d.spd = mi.mod->spd;
    d.bpm = mi.mod->bpm;
    d.len = mi.mod->len;
    d.rst = mi.mod->rst;
    d.gvl = mi.mod->gvl;
    d.numSequences = mi.num_sequences;
    if (mi.seq_data) {
      d.sequences.reserve(d.numSequences);
      for (int i = 0; i < d.numSequences; i++) d.sequences.emplace_back(mi.seq_data[i].entry_point, mi.seq_data[i].duration);
    }
    d.instruments.reserve(d.ins);
    for (int i = 0; i < d.ins; i++) d.instruments.push_back(indexedName(i + 1, decodeModuleText(mi.mod->xxi[i].name, charset)));
  }

  publishModVars(env, modVars, d);
}

// An effect slot is empty only when both type and parameter are zero: type 0 is
// arpeggio (FX_ARPEGGIO shares the 0 encoding), which is a real effect whenever
// its parameter is nonzero. Empty slots are reported as -1/-1.
static void packEffect(uint8_t type, uint8_t parm, jbyte& outType, jbyte& outParm) {
  if (type == 0 && parm == 0) {
    outType = -1;
    outParm = -1;
  } else {
    outType = static_cast<jbyte>(type);
    outParm = static_cast<jbyte>(parm);
  }
}

void xmp_getPatternRow(JNIEnv* env, jint pat, jint row, jbyteArray rowNotes, jbyteArray rowInstruments, jbyteArray rowFxType, jbyteArray rowFxParm, jbyteArray rowFx2Type, jbyteArray rowFx2Parm) {
  if (!rowNotes || !rowInstruments || !rowFxType || !rowFxParm || !rowFx2Type || !rowFx2Parm) return;
  XmpPlayerState& state = XmpPlayerState::instance();
  PatternRow d;

  {
    std::unique_lock<std::mutex> lock = state.lock();
    if (!state.mod_is_loaded || !state.mi.mod) return;

    const xmp_module_info& mi = state.mi;
    if (pat < 0 || pat >= mi.mod->pat || row < 0) return;

    const xmp_pattern* xxp = mi.mod->xxp[pat];
    if (!xxp || row >= xxp->rows) return;

    d.count = std::min<int>(mi.mod->chn, XMP_MAX_CHANNELS);

    for (int i = 0; i < d.count; i++) {
      const xmp_track* xxt = mi.mod->xxt[xxp->index[i]];
      if (!xxt || row >= xxt->rows) continue;
      const xmp_event& e = xxt->event[row];

      d.notes[i] = static_cast<jbyte>(e.note);
      d.instruments[i] = static_cast<jbyte>(e.ins);
      packEffect(e.fxt, e.fxp, d.fxType[i], d.fxParam[i]);
      packEffect(e.f2t, e.f2p, d.fx2Type[i], d.fx2Param[i]);
    }
  }

  publishPatternRow(env, d, rowNotes, rowInstruments, rowFxType, rowFxParm, rowFx2Type, rowFx2Parm);
}

void xmp_getSampleData(JNIEnv* env, jint chn, jint width, jbyteArray buffer) {
  if (!buffer) return;
  width = std::min(width, MAX_BUFFER_SIZE);
  if (width <= 0) return;

  XmpPlayerState& state = XmpPlayerState::instance();
  std::array<jbyte, MAX_BUFFER_SIZE> sample_buffer{};

  [&]() {
    std::unique_lock<std::mutex> lock = state.lock();

    if (!state.mod_is_loaded || !state.mi.mod || state.actual_rate <= 0) return;
    const xmp_module_info& mi = state.mi;
    if (chn < 0 || chn >= std::min<int>(mi.mod->chn, XMP_MAX_CHANNELS)) return;

    // The channel as it is being heard: real sample, position and pitch (ins/key/period/trigger unused).
    static thread_local FrameSnapshot snap;
    if (!g_frame.read(audio_presented_frame(), snap) || !snap.valid) return;
    const xmp_channel_info& ci = snap.fi.channel_info[chn];
    if (ci.period == 0) return;

    int smp = ci.sample;
    if (mi.mod->smp > 256) { // ci.sample is a byte; go through the instrument map instead
      xmp_subinstrument* sub = getSubinstrument(mi, ci.instrument, ci.note);
      smp = sub ? sub->sid : -1;
    }
    if (smp < 0 || smp >= mi.mod->smp) return;

    const xmp_sample& xxs = mi.mod->xxs[smp];
    if (xxs.flg & XMP_SAMPLE_SYNTH || xxs.len <= 0 || !xxs.data) return;
    if (ci.position >= static_cast<unsigned int>(xxs.len)) return; // also "no voice" (-1)

    // Same formula as libxmp's mixer: sample frames advanced per output frame.
    const double c5spd = smp < static_cast<int>(state.c5spd.size()) ? state.c5spd[smp] : 8363.0;
    const double step = C4_PERIOD * c5spd * 4096.0 / state.actual_rate / ci.period;
    if (!(step >= 0.001 && step <= 32767.0)) return;

    const bool loop = (xxs.flg & XMP_SAMPLE_LOOP) && xxs.lps >= 0 && xxs.lpe > xxs.lps && xxs.lpe <= xxs.len;
    const bool is16 = (xxs.flg & XMP_SAMPLE_16BIT) != 0;
    const auto* data8 = reinterpret_cast<const int8_t*>(xxs.data);
    const auto* data16 = reinterpret_cast<const int16_t*>(xxs.data);

    double pos = ci.position;
    for (int i = 0; i < width; i++) {
      if (loop && pos >= xxs.lpe) {
        pos = xxs.lps + std::fmod(pos - xxs.lpe, static_cast<double>(xxs.lpe - xxs.lps));
      } else if (pos >= xxs.len) {
        break;
      }
      const int at = static_cast<int>(pos);
      sample_buffer[i] = is16 ? static_cast<jbyte>(data16[at] >> 8) : static_cast<jbyte>(data8[at]);
      pos += step;
    }
  }();

  env->SetByteArrayRegion(buffer, 0, width, sample_buffer.data());
}

void xmp_setLoopMode(JNIEnv* env, jboolean loop) {
  // loop=true  → xmp_play_buffer loop=0 (loop forever, repeat-one)
  // loop=false → xmp_play_buffer loop=1 (play once, signal end)
  g_loop_flag.store(loop == JNI_TRUE ? 0 : 1, std::memory_order_relaxed);
}

void xmp_setPlaying(JNIEnv* env, jboolean value) {
  set_playing(value == JNI_TRUE ? 1 : 0);
}

void xmp_freeContext(JNIEnv* env) {
  XmpPlayerState& state = XmpPlayerState::instance();
  std::unique_lock<std::mutex> lock = state.lock();
  destroy_context(state);
}
