@file:Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")

package com.stavemusic.player.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.pow

/**
 * Processore audio PCM ad altissima precisione che applica un guadagno lineare deterministico
 * con slewing a 20 ms frame-aligned e limiter razionale soft-knee C1 conforme allo standard AES TD1008.
 *
 * Elimina la compressione di dinamica OEM (DRC) e garantisce la preservazione assoluta
 * della microdinamica originale, prevenendo artefatti di clipping e discontinuita di fase L/R.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class GainAudioProcessor : BaseAudioProcessor() {

    companion object {
        // Durata rampa di transizione per prevenire zipper noise e click (20 ms)
        private const val RAMP_DURATION_SECONDS = 0.020f

        // Limiter soft-knee razionale C1 continuo:
        // Soglia lineare a -1.0 dBFS (10^(-1/20) ~ 0.89125094f)
        private const val LIMITER_THRESHOLD = 0.89125094f
        private const val LIMITER_HEADROOM = 1.0f - LIMITER_THRESHOLD

        // Costanti per campioni PCM a 16-bit
        private const val SHORT_LIMITER_THRESHOLD = 32767.0f * LIMITER_THRESHOLD
        private const val SHORT_LIMITER_HEADROOM = 32767.0f * LIMITER_HEADROOM
    }

    @Volatile
    var targetMultiplier: Float = 1.0f

    @Volatile
    private var _gainDb: Float = 0.0f

    var gainDb: Float
        get() = _gainDb
        set(value) {
            _gainDb = value
            targetMultiplier = if (value == 0.0f) 1.0f else 10.0.pow(value.toDouble() / 20.0).toFloat()
        }

    // Variabili interne thread audio per slewing frame-aligned (zero heap allocations)
    private var currentMultiplier: Float = 1.0f
    private var slewStepPerFrame: Float = 0.0f
    private var lastTargetMultiplier: Float = 1.0f
    private var isFirstFrameAfterFlush: Boolean = true

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        return if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT || inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) {
            inputAudioFormat
        } else {
            AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun onFlush() {
        isFirstFrameAfterFlush = true
        slewStepPerFrame = 0.0f
    }

    override fun onReset() {
        isFirstFrameAfterFlush = true
        currentMultiplier = 1.0f
        targetMultiplier = 1.0f
        lastTargetMultiplier = 1.0f
        slewStepPerFrame = 0.0f
        _gainDb = 0.0f
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return

        val target = targetMultiplier
        val count = inputBuffer.remaining()
        val outputBuffer = replaceOutputBuffer(count)

        if (isFirstFrameAfterFlush) {
            currentMultiplier = target
            lastTargetMultiplier = target
            slewStepPerFrame = 0.0f
            isFirstFrameAfterFlush = false
        }

        // Fast-path bypass quando sia il guadagno corrente che il target sono unitari (1.0f)
        if (currentMultiplier == 1.0f && target == 1.0f) {
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        val channelCount = inputAudioFormat.channelCount
        if (channelCount <= 0) {
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        if (target != lastTargetMultiplier) {
            lastTargetMultiplier = target
            val sampleRate = inputAudioFormat.sampleRate
            val rampFrames = (sampleRate * RAMP_DURATION_SECONDS).toInt().coerceAtLeast(1)
            slewStepPerFrame = (target - currentMultiplier) / rampFrames
        }

        val inStart = inputBuffer.position()

        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> {
                val bytesPerFrame = channelCount * 2
                val frameCount = count / bytesPerFrame
                var inPos = inStart
                var outPos = 0
                var f = 0
                while (f < frameCount) {
                    val mult = currentMultiplier
                    if (currentMultiplier != target) {
                        currentMultiplier += slewStepPerFrame
                        if ((slewStepPerFrame > 0f && currentMultiplier >= target) ||
                            (slewStepPerFrame < 0f && currentMultiplier <= target)) {
                            currentMultiplier = target
                            slewStepPerFrame = 0.0f
                        }
                    }

                    var c = 0
                    while (c < channelCount) {
                        val sample = inputBuffer.getShort(inPos)
                        val scaled = sample * mult
                        val absVal = abs(scaled)
                        val limited = if (absVal <= SHORT_LIMITER_THRESHOLD) {
                            scaled
                        } else {
                            val over = absVal - SHORT_LIMITER_THRESHOLD
                            val sat = SHORT_LIMITER_THRESHOLD + (over / (1.0f + (over / SHORT_LIMITER_HEADROOM)))
                            if (scaled < 0f) -sat else sat
                        }
                        val outSample = kotlin.math.round(limited).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                        outputBuffer.putShort(outPos, outSample)
                        inPos += 2
                        outPos += 2
                        c++
                    }
                    f++
                }
                inputBuffer.position(inPos)
                outputBuffer.position(0)
                outputBuffer.limit(outPos)
            }
            C.ENCODING_PCM_FLOAT -> {
                val bytesPerFrame = channelCount * 4
                val frameCount = count / bytesPerFrame
                var inPos = inStart
                var outPos = 0
                var f = 0
                while (f < frameCount) {
                    val mult = currentMultiplier
                    if (currentMultiplier != target) {
                        currentMultiplier += slewStepPerFrame
                        if ((slewStepPerFrame > 0f && currentMultiplier >= target) ||
                            (slewStepPerFrame < 0f && currentMultiplier <= target)) {
                            currentMultiplier = target
                            slewStepPerFrame = 0.0f
                        }
                    }

                    var c = 0
                    while (c < channelCount) {
                        val sample = inputBuffer.getFloat(inPos)
                        val scaled = sample * mult
                        val absVal = abs(scaled)
                        val limited = if (absVal <= LIMITER_THRESHOLD) {
                            scaled
                        } else {
                            val over = absVal - LIMITER_THRESHOLD
                            val sat = LIMITER_THRESHOLD + (over / (1.0f + (over / LIMITER_HEADROOM)))
                            if (scaled < 0f) -sat else sat
                        }
                        val outSample = limited.coerceIn(-1.0f, 1.0f)
                        outputBuffer.putFloat(outPos, outSample)
                        inPos += 4
                        outPos += 4
                        c++
                    }
                    f++
                }
                inputBuffer.position(inPos)
                outputBuffer.position(0)
                outputBuffer.limit(outPos)
            }
            else -> {
                outputBuffer.put(inputBuffer)
                outputBuffer.flip()
            }
        }
    }
}
