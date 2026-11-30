package com.lossydragon.modplayer.player

import android.app.Application
import android.os.Looper
import android.view.KeyEvent
import com.lossydragon.modplayer.db.entity.ModuleEntity
import com.lossydragon.renderer.model.ModVars
import com.lossydragon.renderer.model.Sequence
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Key sequences as Android Auto sends them: down, an optional single repeat, up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SkipKeyHoldTest {

    private lateinit var engine: FakeEngine
    private lateinit var player: ModPlayer
    private lateinit var scope: CoroutineScope
    private lateinit var keys: SkipKeyHold

    private val files = listOf("a", "b", "c").map { name ->
        ModuleEntity(
            filename = "$name.mod",
            fileExtension = "mod",
            filePath = "content://mods/$name",
            fileSize = 1_000L,
            isValidModule = true,
        )
    }

    @Before
    fun setUp() {
        engine = FakeEngine()
        player = ModPlayer(
            RuntimeEnvironment.getApplication(),
            engine,
            FakeAppPreferences(RuntimeEnvironment.getApplication())
        )
        scope = CoroutineScope(Dispatchers.Unconfined)
        keys = SkipKeyHold(player, scope)
    }

    @After
    fun tearDown() {
        scope.cancel()
        player.releaseEngine()
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun advance(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        engine.drain()
        idle()
    }

    @Suppress("SameParameterValue")
    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Timed out waiting for $what; engine calls = ${engine.calls}")
    }

    /** Starts the middle item of the queue, [durationMs] long. */
    private fun play(durationMs: Int = 60_000) {
        engine.modVarsFlow.value = ModVars(seqData = arrayOf(Sequence(0, durationMs)))
        player.loadQueue(files, startAt = 1)
        await("playing") { player.isPlaying }
    }

    private fun down(keyCode: Int, repeat: Int = 0) =
        keys.onKey(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, keyCode, repeat)).also { idle() }

    private fun up(keyCode: Int) =
        keys.onKey(KeyEvent(KeyEvent.ACTION_UP, keyCode)).also { idle() }

    private fun seeks() = engine.calls("seek:").map { it.removePrefix("seek:").toLong() }

    @Test
    fun `a tap skips on release`() {
        play()
        assertTrue(down(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertEquals(1, player.currentMediaItemIndex)
        assertTrue(up(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertEquals(2, player.currentMediaItemIndex)
        advance(2_000L)
        assertEquals(2, player.currentMediaItemIndex)
        assertEquals(emptyList<Long>(), seeks())
    }

    @Test
    fun `a press that is never released still skips`() {
        play()
        down(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        advance(SkipKeyHold.TAP_TIMEOUT_MS.inWholeMilliseconds)
        assertEquals(0, player.currentMediaItemIndex)
    }

    @Test
    fun `holding next scrubs forward until release and does not skip`() {
        play()
        down(KeyEvent.KEYCODE_MEDIA_NEXT)
        advance(400L)
        down(KeyEvent.KEYCODE_MEDIA_NEXT, repeat = 1)
        advance(SkipKeyHold.SCRUB_INTERVAL_MS.inWholeMilliseconds)
        advance(SkipKeyHold.SCRUB_INTERVAL_MS.inWholeMilliseconds)
        up(KeyEvent.KEYCODE_MEDIA_NEXT)
        advance(2_000L)

        val seeks = seeks()
        assertEquals(3, seeks.size)
        assertEquals(
            listOf(SkipKeyHold.SCRUB_STEP_MS, SkipKeyHold.SCRUB_STEP_MS),
            seeks.zipWithNext { a, b -> b - a }
        )
        assertEquals(1, player.currentMediaItemIndex)
    }

    @Test
    fun `scrubbing forward stops short of the end`() {
        play(durationMs = 12_000)
        down(KeyEvent.KEYCODE_MEDIA_NEXT)
        down(KeyEvent.KEYCODE_MEDIA_NEXT, repeat = 1)
        advance(5_000L)

        assertEquals(2, seeks().size)
        assertEquals(1, player.currentMediaItemIndex)
    }

    @Test
    fun `holding previous scrubs back to the start`() {
        play()
        player.seekTo(7_000L)
        advance(0L)
        down(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        down(KeyEvent.KEYCODE_MEDIA_PREVIOUS, repeat = 1)
        advance(5_000L)
        up(KeyEvent.KEYCODE_MEDIA_PREVIOUS)

        assertEquals(3, seeks().size)
        assertEquals(0L, seeks().last())
        assertEquals(1, player.currentMediaItemIndex)
    }

    @Test
    fun `other keys are left to the session`() {
        assertFalse(down(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
    }
}
