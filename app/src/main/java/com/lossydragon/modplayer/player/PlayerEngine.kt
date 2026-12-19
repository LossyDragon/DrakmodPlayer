package com.lossydragon.modplayer.player

import android.content.Context
import com.lossydragon.modplayer.R
import com.lossydragon.modplayer.db.AppPreferences
import com.lossydragon.modplayer.db.entity.ModuleEntity
import com.lossydragon.modplayer.player.model.NoteCell
import com.lossydragon.modplayer.player.model.PatternData
import com.lossydragon.renderer.Player
import com.lossydragon.renderer.RenderingBackend
import com.lossydragon.renderer.ResamplerMode
import com.lossydragon.renderer.model.AudioStats
import com.lossydragon.renderer.model.FrameInfo
import com.lossydragon.renderer.model.ModInfo
import com.lossydragon.renderer.model.ModVars
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import timber.log.Timber

/**
 * Wraps the libxmp / libopenmpt / Oboe JNI layer. Every native call that mutates state runs
 * on [executor]; the poll thread only reads read-only snapshots.
 */
class PlayerEngine(
    private val context: Context,
    prefs: AppPreferences
) : Engine {

    private companion object {
        const val DUCK_PERCENT = 70
        const val MAX_CHANNELS = 64
        const val POLL_MS = 20L

        /** Nobody is drawing frame info (screen off, Android Auto). */
        const val POLL_IDLE_MS = 100L
    }

    private val executor = Executors.newSingleThreadExecutor { Thread(it, "ModPlayerEngine") }
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    /** The dedicated thread running [pollLoop]. Null when stopped. */
    private var pollThread: Thread? = null

    override val frameInfoFlow: StateFlow<FrameInfo>
        field = MutableStateFlow(FrameInfo())

    override val playingFlow: StateFlow<Boolean>
        field = MutableStateFlow(false)

    override val positionMs: StateFlow<Long>
        field = MutableStateFlow(0L)

    override val currentSequenceFlow: StateFlow<Int>
        field = MutableStateFlow(0)

    override val modVarsFlow: StateFlow<ModVars>
        field = MutableStateFlow(ModVars())

    override val events: SharedFlow<EngineEvent>
        field = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 16)

    /** Filled by [getPatternData] on UI threads, cleared on load; hence concurrent. */
    private val patternCache = ConcurrentHashMap<Int, PatternData>()

    @Volatile
    private var isRepeatOne = false

    @Volatile
    private var ducked = false

    /** Set to make the poll thread exit. */
    @Volatile
    private var stopRequest = false

    @Volatile
    override var playAllSequences = false

    /** Stream open and a module loaded. */
    @Volatile
    private var initialized = false

    /** Stream open but not rendering. */
    @Volatile
    private var paused = false

    /** Everything the engine reads from preferences, as one snapshot. */
    private data class EnginePrefs(
        val audio: AudioConfig,
        val mix: MixConfig,
        val playerFlags: Int,
        val volume: Int,
        val backend: RenderingBackend
    )

    private data class MixConfig(
        val defaultPan: Int,
        val volumeBoost: Int,
        val stereoMix: Int,
        val dsp: Int,
        val interpolation: Int
    )

    /** Stream-level settings that only take effect by reopening the Oboe stream. */
    private data class AudioConfig(
        val sampleRate: Int,
        val bufferMs: Int,
        val format: Int,
        val perfMode: Int,
        val audioApi: Int
    )

    /** Config the current stream was opened with; null when no stream is open. */
    private var activeAudioConfig: AudioConfig? = null

    private val audioConfig: Flow<AudioConfig> = combine(
        prefs.getSampleRateFlow(),
        prefs.getBufferMsFlow(),
        prefs.getPlayerFormatFlow(),
        prefs.getOboePerfModeFlow(),
        prefs.getOboeAudioApiFlow(),
    ) { sampleRate, bufferMs, format, perfMode, audioApi ->
        AudioConfig(sampleRate, bufferMs, format, perfMode, audioApi)
    }.combine(context.carProjectionFlow()) { audio, inCar ->
        // A car has no use for low latency.
        if (inCar) audio.copy(perfMode = Player.OBOE_PERFMODE_POWERSAVING) else audio
    }

    private val mixConfig: Flow<MixConfig> = combine(
        prefs.getDefaultPanFlow(),
        prefs.getVolumeBoostFlow(),
        prefs.getStereoMixFlow(),
        prefs.getDspEffectFlow(),
        prefs.getInterpolationTypeFlow(),
    ) { defaultPan, volumeBoost, stereoMix, dsp, interpolation ->
        MixConfig(defaultPan, volumeBoost, stereoMix, dsp, interpolation)
    }

    private val enginePrefs: StateFlow<EnginePrefs?> = combine(
        audioConfig,
        mixConfig,
        prefs.getPlayerFlagsFlow(),
        prefs.getPlayerVolumeFlow(),
        prefs.getRenderingBackendFlow(),
    ) { audio, mix, playerFlags, volume, backend ->
        EnginePrefs(audio, mix, playerFlags, volume, backend)
    }.stateIn(scope, SharingStarted.Eagerly, null)

    /** libxmp only: seek to the exact time, not the start of the pattern holding it. */
    @Volatile
    private var preciseSeek = false

    init {
        prefs.getPreciseSeekFlow().onEach { preciseSeek = it }.launchIn(scope)

        // Settings that take effect on a running player are re-applied on every change.
        enginePrefs.filterNotNull().onEach { p ->
            post { if (initialized) applyRuntimeSettings(p) }
        }.launchIn(scope)
    }

    override fun post(block: () -> Unit) {
        executor.execute(block)
    }

    /** Engine thread only. Blocks once, before the first preference emission. */
    private fun prefs(): EnginePrefs =
        enginePrefs.value ?: runBlocking { enginePrefs.filterNotNull().first() }

    override fun load(file: ModuleEntity): LoadResult {
        val p = prefs()
        Timber.d("load: '${file.filename}' backend=${p.backend} initialized=$initialized")
        selectBackend(p.backend)
        reopenAudioIfConfigChanged(p.audio)
        stop()
        if (!initialized && !initAudio(p)) return LoadResult.NO_AUDIO
        applyPreLoadSettings(p)
        return if (loadModule(file)) LoadResult.OK else LoadResult.UNPLAYABLE
    }

    override fun play(startMs: Long): Boolean {
        if (!initialized) {
            Timber.w("play: nothing loaded")
            return false
        }
        if (Player.hasAudioDisconnected()) {
            signalDisconnected("play")
            return false
        }
        if (pollThread?.isAlive == true) {
            paused = false
            if (startMs > 0L) seek(startMs.toInt())
            Player.setPlaying(true)
            playingFlow.value = true
            return true
        }

        paused = false
        Player.setLoopMode(isRepeatOne)
        val p = prefs()
        if (Player.startPlayer(p.audio.sampleRate, p.audio.format) != 0) {
            Timber.e("${Player.renderingBackend}.startPlayer() failed")
            val backend = Player.renderingBackend.toString()
            val message = context.getString(R.string.error_backend_start, backend)
            events.tryEmit(EngineEvent.Error(message))
            return false
        }
        // startPlayer renders at once; hold it so nothing from the top of the module is heard.
        if (startMs > 0L) Player.setPlaying(false)
        for (i in 0 until MAX_CHANNELS) Player.mute(i, 0)
        applyRuntimeSettings(p)
        if (startMs > 0L) {
            seek(startMs.toInt())
            Player.setPlaying(true)
        }

        // A stream that died while idle only shows up here.
        if (Player.playAudio() != 0) {
            signalDisconnected("playAudio")
            return false
        }
        playingFlow.value = true
        startPollThread()
        return true
    }

    override fun pause() {
        if (!initialized) return
        paused = true
        Player.setPlaying(false)
        playingFlow.value = false
    }

    override fun seek(posMs: Int) {
        if (!initialized) return
        Player.seek(posMs, preciseSeek)
        positionMs.value = posMs.toLong()
    }

    /** Keeps the Oboe stream open and silent so the DAC never deactivates (no pop). */
    override fun stop() {
        Timber.d("stop: initialized=$initialized")
        joinPollThread()
        if (initialized) {
            Player.endPlayer()
            Player.releaseModule()
        }
        paused = false
        playingFlow.value = false
        positionMs.value = 0L
        clearModuleState()
    }

    override fun recoverFromDisconnect() {
        Timber.w("recoverFromDisconnect: initialized=$initialized")
        joinPollThread()
        deinit()
        playingFlow.value = false
        clearModuleState()
    }

    /**
     * The engine is a process-wide singleton that outlives the service, so [scope] and
     * [executor] stay alive: the next service instance reuses them.
     */
    override fun release() {
        Timber.d("release")
        stop()
        deinit()
    }

    override fun setSequence(index: Int): Boolean {
        if (!initialized) return false
        val result = Player.setSequence(index)
        Timber.d("setSequence: index=$index result=$result")
        if (result) {
            val mv = readModVars()
            modVarsFlow.value = mv
            positionMs.value = 0L
            currentSequenceFlow.value = index
            // The poll thread publishes nothing while paused.
            if (paused) {
                frameInfoFlow.value = frameInfoFlow.value.copy(
                    time = 0,
                    totalTime = mv.sequenceDuration(index),
                    sequence = index,
                )
            }
        }
        return result
    }

    override fun setRepeatOne(value: Boolean) {
        isRepeatOne = value
        if (initialized) Player.setLoopMode(value)
    }

    override fun setDucked(value: Boolean) {
        if (ducked == value) return
        ducked = value
        post { if (initialized) applyVolume(prefs().volume) }
    }

    override fun getPatternData(patternIndex: Int): PatternData =
        patternCache[patternIndex] ?: run {
            val numCh = modVarsFlow.value.chn
            val numRows = Player.getPatternRows(patternIndex)
            // Not cached: a race with module teardown can yield 0 rows for a valid pattern.
            if (numCh == 0 || numRows <= 0) return PatternData()

            val notes = ByteArray(MAX_CHANNELS)
            val ins = ByteArray(MAX_CHANNELS)
            val fxt = ByteArray(MAX_CHANNELS)
            val fxp = ByteArray(MAX_CHANNELS)
            val fx2t = ByteArray(MAX_CHANNELS)
            val fx2p = ByteArray(MAX_CHANNELS)

            val cells = List(numRows) { row ->
                Player.getPatternRow(patternIndex, row, notes, ins, fxt, fxp, fx2t, fx2p)
                List(numCh) { ch ->
                    NoteCell(
                        note = notes[ch].toInt() and 0xFF,
                        instrument = ins[ch].toInt() and 0xFF,
                        fxType = fxt[ch].toInt(), // signed; -1 = empty slot
                        fxParam = fxp[ch].toInt() and 0xFF,
                        fx2Type = fx2t[ch].toInt(),
                        fx2Param = fx2p[ch].toInt() and 0xFF,
                    )
                }.toImmutableList()
            }.toImmutableList()

            PatternData(
                cells = cells,
                numChannels = numCh,
                numRows = numRows,
                patternIndex = patternIndex
            ).also { patternCache[patternIndex] = it }
        }

    override fun getAudioStats(stats: AudioStats) = Player.getAudioStats(stats)

    // --- engine thread internals -----------------------------------------------------------

    private fun selectBackend(selected: RenderingBackend) {
        if (selected == Player.renderingBackend) return
        Timber.i("backend switch ${Player.renderingBackend} -> $selected")
        if (initialized) release()
        Player.switchBackend(selected)
    }

    private fun reopenAudioIfConfigChanged(wanted: AudioConfig) {
        if (!initialized || wanted == activeAudioConfig) return
        Timber.i("audio config changed $activeAudioConfig -> $wanted, reopening stream")
        release()
    }

    private fun initAudio(p: EnginePrefs): Boolean {
        val a = p.audio
        val isMono = a.format and Player.XMP_FORMAT_MONO != 0
        Timber.d("initAudio: $p")
        initialized = Player.init(
            rate = a.sampleRate,
            ms = a.bufferMs,
            perfMode = a.perfMode,
            channels = if (isMono) Player.OBOE_CHANNELS_MONO else Player.OBOE_CHANNELS_STEREO,
            audioApi = a.audioApi,
            flags = a.format,
        )
        if (!initialized) Timber.e("${Player.renderingBackend}.init() failed")
        activeAudioConfig = a.takeIf { initialized }
        return initialized
    }

    private fun applyPreLoadSettings(p: EnginePrefs) {
        Player.setPlayer(Player.XMP_PLAYER_DEFPAN, p.mix.defaultPan)
    }

    private fun applyRuntimeSettings(p: EnginePrefs) {
        Player.setPlayer(Player.XMP_PLAYER_AMP, p.mix.volumeBoost)
        applyPlayerFlags(p.playerFlags)
        Player.setPlayer(Player.XMP_PLAYER_DSP, p.mix.dsp)
        Player.setResampler(ResamplerMode.fromId(p.mix.interpolation).id)
        Player.setPlayer(Player.XMP_PLAYER_MIX, p.mix.stereoMix)
        applyVolume(p.volume)
    }

    private fun applyVolume(preferred: Int) {
        val volume = if (ducked) preferred * DUCK_PERCENT / 100 else preferred
        Player.setPlayer(Player.XMP_PLAYER_VOLUME, volume)
    }

    /**
     * libxmp only accepts player flags while a module is playing, and copies FLAGS into a
     * module as it loads. So they are stored here for the next load and switched on in
     * CFLAGS for the one playing. A500 is per-module only and follows the setting both ways.
     */
    private fun applyPlayerFlags(playerFlags: Int) {
        if (Player.renderingBackend != RenderingBackend.LIBXMP) return
        val cflags = Player.getPlayer(Player.XMP_PLAYER_CFLAGS)
        if (cflags < 0) return // not playing; the next start applies them

        val a500 = Player.XMP_FLAGS_A500
        val wanted = playerFlags and
            (Player.XMP_FLAGS_VBLANK or Player.XMP_FLAGS_FX9BUG or Player.XMP_FLAGS_FIXLOOP)
        Player.setPlayer(Player.XMP_PLAYER_FLAGS, wanted)

        // Only added: a flag libxmp chose for this module itself must survive.
        val newCflags = ((cflags or wanted) and a500.inv()) or (playerFlags and a500)
        if (newCflags == cflags) return
        Player.setPlayer(Player.XMP_PLAYER_CFLAGS, newCflags)
        // VBlank timing changes the length of every sequence.
        if ((newCflags xor cflags) and Player.XMP_FLAGS_VBLANK != 0) {
            modVarsFlow.value = readModVars()
        }
    }

    /** Never throws; the stream stays open on failure so the next load reuses it. */
    private fun loadModule(file: ModuleEntity): Boolean {
        val result = try {
            Player.loadFromFd(context, file.uri, ModInfo())
        } catch (e: Exception) {
            Timber.e(e, "loadFromFd threw for '${file.filename}'")
            Player.LOAD_ERROR_OPEN_FAILED
        }
        if (result != 0) {
            Timber.e(
                "${Player.renderingBackend}.loadFromFd() returned $result for '${file.filename}'"
            )
            return false
        }
        val mv = readModVars()
        modVarsFlow.value = mv
        Timber.i(
            "loadModule: '${mv.modName}' type=${mv.modType} chn=${mv.chn} seq=${mv.miNumSequences}"
        )
        return true
    }

    private fun signalDisconnected(where: String) {
        Timber.w("$where: audio stream is disconnected")
        playingFlow.value = false
        events.tryEmit(EngineEvent.Disconnected)
    }

    private fun startPollThread() {
        stopRequest = false
        pollThread = Thread(::pollLoop, "ModPlayerPoll").also {
            it.priority = Thread.MAX_PRIORITY
            it.start()
        }
    }

    /** Signals the poll thread to exit and waits for it. */
    private fun joinPollThread() {
        stopRequest = true
        pollThread?.let {
            it.interrupt()
            it.join(2_000)
        }
        pollThread = null
    }

    private fun deinit() {
        if (!initialized) return
        Player.deinit()
        initialized = false
        activeAudioConfig = null
    }

    private fun clearModuleState() {
        patternCache.clear()
        currentSequenceFlow.value = 0
        modVarsFlow.value = ModVars()
        frameInfoFlow.value = FrameInfo()
    }

    private fun readModVars() = ModVars().also { Player.getModVars(it) }

    /** Engine thread: the module finished; try the next sub-song or report the end. */
    private fun onModuleEnded() {
        // A load/play queued ahead of this already cleared the native end flag.
        if (!initialized || stopRequest || !Player.hasModuleEnded()) return
        if (playAllSequences) {
            val nextSeq = currentSequenceFlow.value + 1
            if (setSequence(nextSeq)) {
                Timber.i("onModuleEnded: sequence $nextSeq / ${modVarsFlow.value.miNumSequences}")
                Player.setPlaying(true) // clears the native end flag
                startPollThread()
                return
            }
        }
        Timber.i("onModuleEnded: ended naturally")
        Player.setPlaying(false) // or the callback keeps mixing while parked
        playingFlow.value = false
        events.tryEmit(EngineEvent.Ended)
    }

    /** Poll thread: read-only snapshots only; anything that mutates is posted to [executor]. */
    private fun pollLoop() {
        while (!stopRequest) {
            try {
                val observed = frameInfoFlow.subscriptionCount.value > 0
                Thread.sleep(if (observed) POLL_MS else POLL_IDLE_MS)

                // Before the pause gate: a route change while paused must not go unnoticed.
                if (Player.hasAudioDisconnected()) {
                    signalDisconnected("pollLoop")
                    break
                }
                if (paused || stopRequest) continue

                val fi = FrameInfo()
                Player.getFrameInfo(fi)
                frameInfoFlow.value = fi
                positionMs.value = fi.time.toLong().coerceAtLeast(0L)

                if (Player.hasModuleEnded()) {
                    post(::onModuleEnded)
                    break
                }
            } catch (_: InterruptedException) {
                break
            }
        }
    }
}
