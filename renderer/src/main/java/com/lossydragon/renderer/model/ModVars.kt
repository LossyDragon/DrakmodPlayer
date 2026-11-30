package com.lossydragon.renderer.model

import androidx.compose.runtime.Stable
import java.util.Objects

/**
 * @see [com.lossydragon.renderer.Player.getModVars]
 */
@Stable
data class ModVars(
    val name: String = "",  /* Module title */
    val type: String = "",  /* Module format */
    val pat: Int = 0,   /* Number of patterns */
    val trk: Int = 0,   /* Number of tracks */
    val chn: Int = 0,   /* Tracks per pattern */
    val ins: Int = 0,   /* Number of instruments */
    val smp: Int = 0,   /* Number of samples */
    val spd: Int = 0,   /* Initial speed */
    val bpm: Int = 0,   /* Initial BPM */
    val len: Int = 0,   /* Module length in patterns */
    val rst: Int = 0,   /* Restart position */
    val gvl: Int = 0,   /* Global volume */
    val miNumSequences: Int = 0,    /* Number of valid sequences */
    val miComment: String = "",     /* Comment text, if any */
    val seqData: Array<Sequence> = emptyArray(),
    val instruments: Array<String> = emptyArray(),
    val renderingEngine: String = "",
) {
    val modName: String get() = name.trim()
    val modType: String get() = type.trim()

    fun sequenceDuration(idx: Int): Int = seqData.getOrNull(idx)?.duration ?: 0

    override fun equals(other: Any?): Boolean = this === other || other is ModVars &&
        name == other.name && type == other.type && pat == other.pat && trk == other.trk &&
        chn == other.chn && ins == other.ins && smp == other.smp && spd == other.spd &&
        bpm == other.bpm && len == other.len && rst == other.rst && gvl == other.gvl &&
        miNumSequences == other.miNumSequences && miComment == other.miComment &&
        seqData.contentEquals(other.seqData) && instruments.contentEquals(other.instruments) &&
        renderingEngine == other.renderingEngine

    override fun hashCode(): Int = Objects.hash(
        name, type, pat, trk, chn, ins, smp, spd, bpm, len, rst, gvl, miNumSequences, miComment,
        seqData.contentHashCode(), instruments.contentHashCode(), renderingEngine
    )
}
