package com.stavemusic.player.audio

import androidx.media3.common.PlaybackParameters

enum class ModifierPreset(
    val id: String,
    val label: String,
    val speed: Float,
    val pitch: Float,
    val reverbEnabled: Boolean
) {
    ORIGINAL("original", "Originale", 1.0f, 1.0f, false),
    SPED_UP("sped_up", "Sped Up", 1.25f, 1.25f, false),
    SLOWED_REVERB("slowed_reverb", "Slowed + Reverb", 0.85f, 0.85f, true);

    fun toPlaybackParameters(): PlaybackParameters = PlaybackParameters(speed, pitch)

    companion object {
        fun fromId(id: String?): ModifierPreset =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: ORIGINAL
    }
}
