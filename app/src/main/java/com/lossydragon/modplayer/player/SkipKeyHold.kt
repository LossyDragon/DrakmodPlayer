package com.lossydragon.modplayer.player

import android.view.KeyEvent
import androidx.media3.common.C
import androidx.media3.common.Player
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Makes a held next/previous key scrub through the current item instead of skipping.
 *
 * Android Auto reports a hold as the normal key-down, a single key-down with a repeat count
 * about 400 ms later, and the key-up on release. Media3 skips on the first key-down, so the
 * skip is held back here until the key-up (a tap) or the repeat (a hold) says which it was.
 *
 * Main thread only.
 */
internal class SkipKeyHold(private val player: Player, private val scope: CoroutineScope) {

    private var pendingKey = KeyEvent.KEYCODE_UNKNOWN
    private var scrubbing = false
    private var job: Job? = null

    /** True when [key] was a next/previous key and has been dealt with. */
    fun onKey(key: KeyEvent): Boolean {
        if (key.keyCode != KeyEvent.KEYCODE_MEDIA_NEXT &&
            key.keyCode != KeyEvent.KEYCODE_MEDIA_PREVIOUS
        ) {
            return false
        }
        when {
            key.action == KeyEvent.ACTION_UP -> release(key.keyCode)
            key.action != KeyEvent.ACTION_DOWN -> Unit
            key.repeatCount == 0 -> press(key.keyCode)
            else -> hold(key.keyCode)
        }
        return true
    }

    private fun press(keyCode: Int) {
        // A new press before the last one resolved: that one was a tap.
        if (pendingKey != KeyEvent.KEYCODE_UNKNOWN && !scrubbing) skip(pendingKey)
        reset()
        pendingKey = keyCode
        // Senders that never follow up with a key-up or a repeat still get their skip.
        job = scope.launch(Dispatchers.Main) {
            delay(TAP_TIMEOUT_MS)
            pendingKey = KeyEvent.KEYCODE_UNKNOWN
            Timber.d("skip key ${name(keyCode)}: no release or repeat, skipping")
            skip(keyCode)
        }
    }

    private fun hold(keyCode: Int) {
        if (pendingKey != keyCode || scrubbing) return

        job?.cancel()

        scrubbing = true

        Timber.d("skip key ${name(keyCode)}: held, scrubbing from ${player.currentPosition}ms")

        job = scope.launch(Dispatchers.Main) {
            val forward = keyCode == KeyEvent.KEYCODE_MEDIA_NEXT
            scrub(forward)
        }
    }

    private fun release(keyCode: Int) {
        if (pendingKey != keyCode) return

        val wasScrubbing = scrubbing
        reset()

        if (!wasScrubbing) {
            Timber.d("skip key ${name(keyCode)}: tapped, skipping")
            skip(keyCode)
        } else {
            Timber.d("skip key ${name(keyCode)}: released at ${player.currentPosition}ms")
        }
    }

    private fun name(keyCode: Int) = KeyEvent.keyCodeToString(keyCode)

    private fun reset() {
        job?.cancel()
        job = null

        scrubbing = false

        pendingKey = KeyEvent.KEYCODE_UNKNOWN
    }

    private fun skip(keyCode: Int) {
        if (keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) {
            player.seekToNext()
        } else {
            player.seekToPrevious()
        }
    }

    /**
     * Steps from its own running target, not the reported position: a module seek lands on
     * the start of a pattern, which can be behind where the last step asked to go.
     * Stops at either end of the item so a hold never runs on into the next one.
     */
    private suspend fun scrub(forward: Boolean) {
        val item = player.currentMediaItemIndex
        val durationMs = player.duration
        var targetMs = player.currentPosition

        while (player.currentMediaItemIndex == item) {
            targetMs += if (forward) SCRUB_STEP_MS else -SCRUB_STEP_MS

            if (forward && (durationMs == C.TIME_UNSET || targetMs >= durationMs)) return

            player.seekTo(targetMs.coerceAtLeast(0L))

            if (targetMs <= 0L) return

            delay(SCRUB_INTERVAL_MS)
        }
    }

    internal companion object {
        /** Longer than the 400 ms a head unit takes to report a hold. */
        val TAP_TIMEOUT_MS = 600.milliseconds

        const val SCRUB_STEP_MS = 5_000L

        val SCRUB_INTERVAL_MS = 250.milliseconds
    }
}
