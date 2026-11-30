package com.lossydragon.modplayer.player

import com.lossydragon.renderer.model.ModVars
import com.lossydragon.renderer.model.Sequence
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class ModVarsTest {

    private fun vars() = ModVars(
        name = "Zed",
        type = "IT",
        chn = 8,
        seqData = arrayOf(Sequence(0, 1_000)),
        instruments = arrayOf("kick", "snare"),
        renderingEngine = "libxmp",
    )

    @Test
    fun `arrays are compared by content`() {
        assertEquals(vars(), vars())
        assertEquals(vars().hashCode(), vars().hashCode())
    }

    @Test
    fun `any differing field breaks equality`() {
        val changed = listOf(
            vars().copy(name = "Other"),
            vars().copy(chn = 4),
            vars().copy(miComment = "hi"),
            vars().copy(seqData = arrayOf(Sequence(0, 2_000))),
            vars().copy(instruments = arrayOf("kick")),
            vars().copy(renderingEngine = "libopenmpt"),
        )
        changed.forEach { assertNotEquals(vars(), it) }
    }
}
