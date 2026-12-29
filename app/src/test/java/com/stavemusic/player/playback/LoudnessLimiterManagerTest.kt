package com.stavemusic.player.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoudnessLimiterManagerTest {

    @Test
    fun `test AES TD1008 target calculates correct negative gain on modern masters`() {
        val gain = LoudnessLimiterManager.calculateGainOffsetDb(
            measuredLufs = -14.0f,
            albumLoudnessLufs = -14.0f,
            truePeakDbTp = -0.5f,
            target = LoudnessLimiterManager.LoudnessTarget.AES_TD1008,
            mode = LoudnessLimiterManager.NormalizationMode.TRACK
        )
        // -16 LUFS target - (-14 LUFS) = -2.0 dB
        assertEquals(-2.0f, gain, 0.01f)
    }

    @Test
    fun `test album normalization preserves intra-album dynamics`() {
        // Traccia delicata a -20 LUFS in un album con traccia principale a -14 LUFS
        val gainAlbum = LoudnessLimiterManager.calculateGainOffsetDb(
            measuredLufs = -20.0f,
            albumLoudnessLufs = -14.0f,
            truePeakDbTp = -0.5f,
            target = LoudnessLimiterManager.LoudnessTarget.AES_TD1008,
            mode = LoudnessLimiterManager.NormalizationMode.ALBUM
        )
        // Deve usare il loudness dell'album (-14 LUFS) -> guadagno -2.0 dB, NON +4.0 dB
        assertEquals(-2.0f, gainAlbum, 0.01f)

        // In modalità track normalization invece applicherebbe +4.0 dB
        val gainTrack = LoudnessLimiterManager.calculateGainOffsetDb(
            measuredLufs = -20.0f,
            albumLoudnessLufs = -14.0f,
            truePeakDbTp = -5.0f,
            target = LoudnessLimiterManager.LoudnessTarget.AES_TD1008,
            mode = LoudnessLimiterManager.NormalizationMode.TRACK
        )
        assertEquals(4.0f, gainTrack, 0.01f)
    }

    @Test
    fun `test true peak limiter ceiling prevents inter-sample clipping`() {
        // Traccia con picco molto alto (+0.5 dBTP) e volume medio basso (-18 LUFS)
        val gain = LoudnessLimiterManager.calculateGainOffsetDb(
            measuredLufs = -18.0f,
            albumLoudnessLufs = -18.0f,
            truePeakDbTp = 0.5f,
            target = LoudnessLimiterManager.LoudnessTarget.COMMERCIAL, // -14 LUFS target -> vorrebbe +4.0 dB
            mode = LoudnessLimiterManager.NormalizationMode.TRACK
        )
        // True-Peak Ceiling = -1.0 dBTP - (+0.5 dBTP) = -1.5 dB massimo consentito
        assertEquals(-1.5f, gain, 0.01f)
    }

    @Test
    fun `test DASH-IF BBA adaptive bitrate buffer mapping`() {
        // Buffer critico (< 5s) -> 128k (NORMAL)
        assertEquals(AudioQuality.NORMAL, AudioQuality.AUTO.resolveEffectiveQuality(null, bufferedDurationMs = 3_000L))

        // Buffer intermedio (5s..12s) -> 256k (HIGH)
        assertEquals(AudioQuality.HIGH, AudioQuality.AUTO.resolveEffectiveQuality(null, bufferedDurationMs = 8_000L))

        // Buffer abbondante (12s..20s) -> 320k Ultra HQ (BOLA utility maximization)
        assertEquals(AudioQuality.ULTRA_HQ, AudioQuality.AUTO.resolveEffectiveQuality(null, bufferedDurationMs = 15_000L))
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun `test GainAudioProcessor unit gain fast-path copies buffer unchanged`() {
        val processor = GainAudioProcessor()
        val format = androidx.media3.common.audio.AudioProcessor.AudioFormat(44100, 2, androidx.media3.common.C.ENCODING_PCM_16BIT)
        processor.configure(format)
        processor.flush(androidx.media3.common.audio.AudioProcessor.StreamMetadata.DEFAULT)
        processor.gainDb = 0.0f

        val input = java.nio.ByteBuffer.allocateDirect(4).order(java.nio.ByteOrder.nativeOrder())
        input.putShort(1000.toShort())
        input.putShort((-1000).toShort())
        input.flip()

        processor.queueInput(input)
        val output = processor.output
        assertEquals(1000.toShort(), output.short)
        assertEquals((-1000).toShort(), output.short)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun `test GainAudioProcessor non-unit gain scales PCM short samples`() {
        val processor = GainAudioProcessor()
        val format = androidx.media3.common.audio.AudioProcessor.AudioFormat(44100, 2, androidx.media3.common.C.ENCODING_PCM_16BIT)
        processor.configure(format)
        processor.flush(androidx.media3.common.audio.AudioProcessor.StreamMetadata.DEFAULT)
        processor.gainDb = 6.0206f // +6dB ~= 2x

        val input = java.nio.ByteBuffer.allocateDirect(4).order(java.nio.ByteOrder.nativeOrder())
        input.putShort(1000.toShort())
        input.putShort((-1000).toShort())
        input.flip()

        processor.queueInput(input)
        val output = processor.output
        val s1 = output.short.toInt()
        val s2 = output.short.toInt()
        assertTrue(s1 in 1990..2010)
        assertTrue(s2 in -2010..-1990)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun `test GainAudioProcessor unit gain fast-path copies float buffer unchanged`() {
        val processor = GainAudioProcessor()
        val format = androidx.media3.common.audio.AudioProcessor.AudioFormat(44100, 2, androidx.media3.common.C.ENCODING_PCM_FLOAT)
        processor.configure(format)
        processor.flush(androidx.media3.common.audio.AudioProcessor.StreamMetadata.DEFAULT)
        processor.gainDb = 0.0f

        val input = java.nio.ByteBuffer.allocateDirect(8).order(java.nio.ByteOrder.nativeOrder())
        input.putFloat(0.42f)
        input.putFloat(-0.84f)
        input.flip()

        processor.queueInput(input)
        val output = processor.output
        assertEquals(0.42f, output.float, 0.0001f)
        assertEquals(-0.84f, output.float, 0.0001f)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun `test GainAudioProcessor non-unit gain scales PCM float samples`() {
        val processor = GainAudioProcessor()
        val format = androidx.media3.common.audio.AudioProcessor.AudioFormat(44100, 2, androidx.media3.common.C.ENCODING_PCM_FLOAT)
        processor.configure(format)
        processor.flush(androidx.media3.common.audio.AudioProcessor.StreamMetadata.DEFAULT)
        processor.gainDb = 6.0206f // +6dB ~= 2x

        val input = java.nio.ByteBuffer.allocateDirect(8).order(java.nio.ByteOrder.nativeOrder())
        input.putFloat(0.25f)
        input.putFloat(-0.25f)
        input.flip()

        processor.queueInput(input)
        val output = processor.output
        assertEquals(0.5f, output.float, 0.01f)
        assertEquals(-0.5f, output.float, 0.01f)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun `test GainAudioProcessor frame aligned slewing ramps smoothly over 20ms and locks LR phase`() {
        val processor = GainAudioProcessor()
        val format = androidx.media3.common.audio.AudioProcessor.AudioFormat(44100, 2, androidx.media3.common.C.ENCODING_PCM_FLOAT)
        processor.configure(format)
        processor.flush(androidx.media3.common.audio.AudioProcessor.StreamMetadata.DEFAULT)
        processor.gainDb = 0.0f // Initial 1.0x gain

        // Feed first buffer at 1.0x
        val initBuf = java.nio.ByteBuffer.allocateDirect(8).order(java.nio.ByteOrder.nativeOrder())
        initBuf.putFloat(0.2f)
        initBuf.putFloat(0.2f)
        initBuf.flip()
        processor.queueInput(initBuf)
        val initOut = processor.output
        assertEquals(0.2f, initOut.float, 0.001f)
        assertEquals(0.2f, initOut.float, 0.001f)

        // Now change gain during playback to +6.0206 dB (~2.0x).
        // At 44100 Hz, 20 ms = 882 frames.
        processor.gainDb = 6.0206f

        val rampFrames = (44100 * 0.020f).toInt()
        assertEquals(882, rampFrames)

        // Send a buffer containing all 882 frames
        val streamBuf = java.nio.ByteBuffer.allocateDirect(rampFrames * 8).order(java.nio.ByteOrder.nativeOrder())
        for (i in 0 until rampFrames) {
            streamBuf.putFloat(0.1f) // Left
            streamBuf.putFloat(0.2f) // Right
        }
        streamBuf.flip()

        processor.queueInput(streamBuf)
        val rampOut = processor.output

        var prevLeft = 0.0f
        for (i in 0 until rampFrames) {
            val left = rampOut.float
            val right = rampOut.float

            // L/R channels must be in identical phase (scaling ratio between Right and Left must remain exactly 2.0x)
            val ratio = right / left
            assertEquals("L/R channels must maintain identical phase and multiplier", 2.0f, ratio, 0.001f)

            // Gain must ramp smoothly and monotonically upwards
            assertTrue("Gain must monotonically increase during ramp up", left >= prevLeft - 0.00001f)
            prevLeft = left
        }

        // Final frame of ramp should have reached target ~2.0x (input 0.1 -> ~0.2)
        assertEquals(0.2f, prevLeft, 0.005f)

        // Subsequent buffer after ramp completion must stay solidly at target 2.0x
        val postBuf = java.nio.ByteBuffer.allocateDirect(8).order(java.nio.ByteOrder.nativeOrder())
        postBuf.putFloat(0.1f)
        postBuf.putFloat(0.1f)
        postBuf.flip()
        processor.queueInput(postBuf)
        val postOut = processor.output
        assertEquals(0.2f, postOut.float, 0.001f)
        assertEquals(0.2f, postOut.float, 0.001f)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun `test GainAudioProcessor rational C1 soft knee limiter satisfies boundary and continuity constraints`() {
        val processor = GainAudioProcessor()
        val format = androidx.media3.common.audio.AudioProcessor.AudioFormat(44100, 2, androidx.media3.common.C.ENCODING_PCM_FLOAT)
        processor.configure(format)
        processor.flush(androidx.media3.common.audio.AudioProcessor.StreamMetadata.DEFAULT)
        // Use +6.0206 dB (~2.0x) so that scaling and limiter are actively exercised
        processor.gainDb = 6.0206f

        val threshold = 0.89125094f
        val headroom = 1.0f - threshold

        // 1. Below threshold: scaled = 0.40f * 2.0f = 0.80f (strictly linear)
        val belowBuf = java.nio.ByteBuffer.allocateDirect(8).order(java.nio.ByteOrder.nativeOrder())
        val testBelowInput = 0.40f
        val expectedLinear = testBelowInput * 2.0f
        belowBuf.putFloat(testBelowInput)
        belowBuf.putFloat(-testBelowInput)
        belowBuf.flip()
        processor.queueInput(belowBuf)
        val belowOut = processor.output
        assertEquals(expectedLinear, belowOut.float, 0.001f)
        assertEquals(-expectedLinear, belowOut.float, 0.001f)

        // 2. Exactly at threshold: scaled = threshold
        val atBuf = java.nio.ByteBuffer.allocateDirect(8).order(java.nio.ByteOrder.nativeOrder())
        val testAtInput = threshold / 2.0f
        atBuf.putFloat(testAtInput)
        atBuf.putFloat(-testAtInput)
        atBuf.flip()
        processor.queueInput(atBuf)
        val atOut = processor.output
        assertEquals(threshold, atOut.float, 0.001f)
        assertEquals(-threshold, atOut.float, 0.001f)

        // 3. Above threshold: scaled = 0.60f * 2.0f = 1.20f
        val overInput = 0.60f
        val scaled = overInput * 2.0f
        val over = scaled - threshold
        val expectedSat = threshold + (over / (1.0f + (over / headroom)))

        val aboveBuf = java.nio.ByteBuffer.allocateDirect(8).order(java.nio.ByteOrder.nativeOrder())
        aboveBuf.putFloat(overInput)
        aboveBuf.putFloat(-overInput)
        aboveBuf.flip()
        processor.queueInput(aboveBuf)
        val aboveOut = processor.output
        val actualPos = aboveOut.float
        val actualNeg = aboveOut.float
        assertEquals(expectedSat, actualPos, 0.001f)
        assertEquals(-expectedSat, actualNeg, 0.001f)
        assertTrue("Saturated output must never exceed 1.0 full scale", actualPos < 1.0f)
        assertTrue("Saturated output must never exceed -1.0 full scale", actualNeg > -1.0f)

        // 4. Extreme overshoot (e.g. 5.0f * 2.0x = 10.0f) asymptotically approaches 1.0f without clipping
        val extremeBuf = java.nio.ByteBuffer.allocateDirect(8).order(java.nio.ByteOrder.nativeOrder())
        extremeBuf.putFloat(5.0f)
        extremeBuf.putFloat(-5.0f)
        extremeBuf.flip()
        processor.queueInput(extremeBuf)
        val extremeOut = processor.output
        val extremePos = extremeOut.float
        val extremeNeg = extremeOut.float
        assertTrue("Extreme input must be bounded < 1.0f", extremePos < 1.0f && extremePos > 0.99f)
        assertTrue("Extreme input must be bounded > -1.0f", extremeNeg > -1.0f && extremeNeg < -0.99f)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun `test GainAudioProcessor onReset restores unit gain state`() {
        val processor = GainAudioProcessor()
        val format = androidx.media3.common.audio.AudioProcessor.AudioFormat(44100, 2, androidx.media3.common.C.ENCODING_PCM_16BIT)
        processor.configure(format)
        processor.gainDb = 6.0f

        assertEquals(6.0f, processor.gainDb, 0.001f)
        assertTrue(processor.targetMultiplier > 1.9f)

        processor.reset()

        assertEquals(0.0f, processor.gainDb, 0.001f)
        assertEquals(1.0f, processor.targetMultiplier, 0.001f)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun `test GainAudioProcessor downward slewing ramps smoothly to lower gain and bypasses at unit gain`() {
        val processor = GainAudioProcessor()
        val format = androidx.media3.common.audio.AudioProcessor.AudioFormat(44100, 2, androidx.media3.common.C.ENCODING_PCM_FLOAT)
        processor.configure(format)
        processor.flush(androidx.media3.common.audio.AudioProcessor.StreamMetadata.DEFAULT)
        processor.gainDb = 6.0206f // Initial 2.0x gain

        // First buffer at 2.0x
        val initBuf = java.nio.ByteBuffer.allocateDirect(8).order(java.nio.ByteOrder.nativeOrder())
        initBuf.putFloat(0.1f)
        initBuf.putFloat(0.1f)
        initBuf.flip()
        processor.queueInput(initBuf)
        val initOut = processor.output
        assertEquals(0.2f, initOut.float, 0.001f)
        assertEquals(0.2f, initOut.float, 0.001f)

        // Now ramp DOWN to 0 dB (1.0x)
        processor.gainDb = 0.0f
        val rampFrames = 882 // 20ms at 44.1kHz

        // Pass across multiple smaller chunks (e.g. 5 chunks of 200 frames)
        var totalProcessed = 0
        var prevLeft = 0.2f
        val chunkSize = 200
        while (totalProcessed < rampFrames) {
            val countThisChunk = minOf(chunkSize, rampFrames - totalProcessed)
            val chunkBuf = java.nio.ByteBuffer.allocateDirect(countThisChunk * 8).order(java.nio.ByteOrder.nativeOrder())
            for (i in 0 until countThisChunk) {
                chunkBuf.putFloat(0.1f)
                chunkBuf.putFloat(0.1f)
            }
            chunkBuf.flip()
            processor.queueInput(chunkBuf)
            val chunkOut = processor.output
            for (i in 0 until countThisChunk) {
                val left = chunkOut.float
                val right = chunkOut.float
                assertEquals("L/R channels must match during downward ramp", left, right, 0.0001f)
                assertTrue("Gain must monotonically decrease during ramp down", left <= prevLeft + 0.00001f)
                prevLeft = left
            }
            totalProcessed += countThisChunk
        }

        // At the end of downward ramp, output should be ~0.1f (1.0x gain)
        assertEquals(0.1f, prevLeft, 0.005f)

        // Next buffer must take fast-path unit bypass
        val postBuf = java.nio.ByteBuffer.allocateDirect(8).order(java.nio.ByteOrder.nativeOrder())
        postBuf.putFloat(0.15f)
        postBuf.putFloat(0.25f)
        postBuf.flip()
        processor.queueInput(postBuf)
        val postOut = processor.output
        assertEquals(0.15f, postOut.float, 0.0001f)
        assertEquals(0.25f, postOut.float, 0.0001f)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun `test GainAudioProcessor 16-bit PCM slewing ramps smoothly and locks LR phase`() {
        val processor = GainAudioProcessor()
        val format = androidx.media3.common.audio.AudioProcessor.AudioFormat(44100, 2, androidx.media3.common.C.ENCODING_PCM_16BIT)
        processor.configure(format)
        processor.flush(androidx.media3.common.audio.AudioProcessor.StreamMetadata.DEFAULT)
        processor.gainDb = 0.0f

        // Initial buffer at 1.0x
        val initBuf = java.nio.ByteBuffer.allocateDirect(4).order(java.nio.ByteOrder.nativeOrder())
        initBuf.putShort(500.toShort())
        initBuf.putShort(1000.toShort())
        initBuf.flip()
        processor.queueInput(initBuf)
        val initOut = processor.output
        assertEquals(500.toShort(), initOut.short)
        assertEquals(1000.toShort(), initOut.short)

        // Ramp UP to +6.0206 dB (~2.0x)
        processor.gainDb = 6.0206f
        val rampFrames = 882
        val streamBuf = java.nio.ByteBuffer.allocateDirect(rampFrames * 4).order(java.nio.ByteOrder.nativeOrder())
        for (i in 0 until rampFrames) {
            streamBuf.putShort(500.toShort()) // Left
            streamBuf.putShort(1000.toShort()) // Right
        }
        streamBuf.flip()

        processor.queueInput(streamBuf)
        val rampOut = processor.output

        var prevLeft = 500
        for (i in 0 until rampFrames) {
            val left = rampOut.short.toInt()
            val right = rampOut.short.toInt()

            val ratio = right.toFloat() / left.toFloat()
            assertEquals("16-bit L/R channels must maintain identical 2.0x ratio", 2.0f, ratio, 0.02f)
            assertTrue("16-bit gain must monotonically increase", left >= prevLeft - 1)
            prevLeft = left
        }

        assertTrue("Final frame of 16-bit ramp should be near target 1000", prevLeft in 998..1000)

        // Subsequent buffer after ramp completion must stay solidly at target 2.0x (500 * 2.0 = 1000)
        val postBuf = java.nio.ByteBuffer.allocateDirect(4).order(java.nio.ByteOrder.nativeOrder())
        postBuf.putShort(500.toShort())
        postBuf.putShort(500.toShort())
        postBuf.flip()
        processor.queueInput(postBuf)
        val postOut = processor.output
        assertEquals(1000.toShort(), postOut.short)
        assertEquals(1000.toShort(), postOut.short)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun `test GainAudioProcessor 16-bit PCM rational C1 limiter behavior`() {
        val processor = GainAudioProcessor()
        val format = androidx.media3.common.audio.AudioProcessor.AudioFormat(44100, 2, androidx.media3.common.C.ENCODING_PCM_16BIT)
        processor.configure(format)
        processor.flush(androidx.media3.common.audio.AudioProcessor.StreamMetadata.DEFAULT)
        processor.gainDb = 6.0206f // ~2.0x

        val threshold = 32767.0f * 0.89125094f // ~29203.6f
        val headroom = 32767.0f * (1.0f - 0.89125094f) // ~3563.4f

        // 1. Below threshold: 10000 * 2.0 = 20000 (strictly linear)
        val belowBuf = java.nio.ByteBuffer.allocateDirect(4).order(java.nio.ByteOrder.nativeOrder())
        belowBuf.putShort(10000.toShort())
        belowBuf.putShort((-10000).toShort())
        belowBuf.flip()
        processor.queueInput(belowBuf)
        val belowOut = processor.output
        assertEquals(20000.toShort(), belowOut.short)
        assertEquals((-20000).toShort(), belowOut.short)

        // 2. Above threshold: input 16000 * 2.0 = 32000.0f
        val scaled = 32000.0f
        val over = scaled - threshold
        val expectedSat = (threshold + (over / (1.0f + (over / headroom)))).toInt().toShort()

        val aboveBuf = java.nio.ByteBuffer.allocateDirect(4).order(java.nio.ByteOrder.nativeOrder())
        aboveBuf.putShort(16000.toShort())
        aboveBuf.putShort((-16000).toShort())
        aboveBuf.flip()
        processor.queueInput(aboveBuf)
        val aboveOut = processor.output
        val outPos = aboveOut.short
        val outNeg = aboveOut.short
        assertEquals(expectedSat, outPos)
        assertEquals((-expectedSat).toShort(), outNeg)

        // 3. Extreme overshoot: 30000 * 2.0 = 60000 -> must safely saturate < 32767 without wrapping/overflow
        val extremeBuf = java.nio.ByteBuffer.allocateDirect(4).order(java.nio.ByteOrder.nativeOrder())
        extremeBuf.putShort(30000.toShort())
        extremeBuf.putShort((-30000).toShort())
        extremeBuf.flip()
        processor.queueInput(extremeBuf)
        val extremeOut = processor.output
        val extremePos = extremeOut.short.toInt()
        val extremeNeg = extremeOut.short.toInt()
        assertTrue("Extreme 16-bit input must not overflow Short.MAX_VALUE", extremePos in 32000..32767)
        assertTrue("Extreme 16-bit negative input must not underflow Short.MIN_VALUE", extremeNeg in -32767..-32000)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun `test GainAudioProcessor adapts rampFrames when sample rate changes to 48000Hz`() {
        val processor = GainAudioProcessor()
        val format48k = androidx.media3.common.audio.AudioProcessor.AudioFormat(48000, 2, androidx.media3.common.C.ENCODING_PCM_FLOAT)
        processor.configure(format48k)
        processor.flush(androidx.media3.common.audio.AudioProcessor.StreamMetadata.DEFAULT)
        processor.gainDb = 0.0f

        // Initial buffer
        val initBuf = java.nio.ByteBuffer.allocateDirect(8).order(java.nio.ByteOrder.nativeOrder())
        initBuf.putFloat(0.1f)
        initBuf.putFloat(0.1f)
        initBuf.flip()
        processor.queueInput(initBuf)
        processor.output

        // Set gain to 2.0x
        processor.gainDb = 6.0206f
        val rampFrames48k = (48000 * 0.020f).toInt()
        assertEquals(960, rampFrames48k)

        val streamBuf = java.nio.ByteBuffer.allocateDirect(rampFrames48k * 8).order(java.nio.ByteOrder.nativeOrder())
        for (i in 0 until rampFrames48k) {
            streamBuf.putFloat(0.1f)
            streamBuf.putFloat(0.1f)
        }
        streamBuf.flip()

        processor.queueInput(streamBuf)
        val out = processor.output
        var lastSample = 0.0f
        for (i in 0 until rampFrames48k) {
            val l = out.float
            val r = out.float
            assertEquals(l, r, 0.0001f)
            lastSample = l
        }
        // At the 960th frame, target 2.0x should be reached
        assertEquals(0.2f, lastSample, 0.005f)
    }

    @Test
    fun `test setTarget and setMode immediately recalculate gain and update live GainAudioProcessor`() {
        LoudnessLimiterManager.resetForTesting()
        try {
            val prefsMap = linkedMapOf<String, Any?>()
            val fakePrefs = object : android.content.SharedPreferences {
                override fun getAll(): MutableMap<String, *> = LinkedHashMap(prefsMap)
                override fun getString(key: String?, defValue: String?): String? =
                    if (key != null && prefsMap.containsKey(key)) prefsMap[key] as String? else defValue
                override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
                override fun getInt(key: String?, defValue: Int): Int = defValue
                override fun getLong(key: String?, defValue: Long): Long = defValue
                override fun getFloat(key: String?, defValue: Float): Float = defValue
                override fun getBoolean(key: String?, defValue: Boolean): Boolean =
                    if (key != null && prefsMap.containsKey(key)) prefsMap[key] as Boolean else defValue
                override fun contains(key: String?): Boolean = key != null && prefsMap.containsKey(key)
                override fun registerOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
                override fun unregisterOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
                override fun edit(): android.content.SharedPreferences.Editor = object : android.content.SharedPreferences.Editor {
                    override fun putString(key: String?, value: String?) = apply { if (key != null) prefsMap[key] = value }
                    override fun putStringSet(key: String?, values: MutableSet<String>?) = this
                    override fun putInt(key: String?, value: Int) = this
                    override fun putLong(key: String?, value: Long) = this
                    override fun putFloat(key: String?, value: Float) = this
                    override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) prefsMap[key] = value }
                    override fun remove(key: String?) = apply { if (key != null) prefsMap.remove(key) }
                    override fun clear() = apply { prefsMap.clear() }
                    override fun commit(): Boolean = true
                    override fun apply() = Unit
                }
            }
            val fakeContext = object : android.content.ContextWrapper(null) {
                override fun getApplicationContext(): android.content.Context = this
            }
            LoudnessLimiterManager.prefsProviderForTesting = { fakePrefs }
            LoudnessLimiterManager.initialize(fakeContext)

            val liveProcessor = LoudnessLimiterManager.createAudioProcessor()

            // Brano corrente: track -20 LUFS, album -14 LUFS, true peak -5.0 dBTP (headroom +4 dB)
            // Target iniziale AES_TD1008 (-16 LUFS), Mode ALBUM (-14 LUFS) -> -2.0 dB
            LoudnessLimiterManager.onTrackChanged(
                measuredLufs = -20.0f,
                albumLoudnessLufs = -14.0f,
                truePeakDbTp = -5.0f,
            )
            assertEquals(-2.0f, LoudnessLimiterManager.state.value.currentGainDb, 0.01f)
            assertEquals(-2.0f, liveProcessor.gainDb, 0.01f)

            // Cambio target -> SPEECH (-18 LUFS) SENZA cambio brano: -18 - (-14) = -4.0 dB immediato
            LoudnessLimiterManager.setTarget(fakeContext, LoudnessLimiterManager.LoudnessTarget.SPEECH)
            assertEquals(-4.0f, LoudnessLimiterManager.state.value.currentGainDb, 0.01f)
            assertEquals(-4.0f, liveProcessor.gainDb, 0.01f)

            // Cambio mode -> TRACK (-20 LUFS) SENZA cambio brano: -18 - (-20) = +2.0 dB immediato
            LoudnessLimiterManager.setMode(fakeContext, LoudnessLimiterManager.NormalizationMode.TRACK)
            assertEquals(2.0f, LoudnessLimiterManager.state.value.currentGainDb, 0.01f)
            assertEquals(2.0f, liveProcessor.gainDb, 0.01f)

            // Disabilitazione e riabilitazione: azzera e ripristina subito il gain della traccia corrente
            LoudnessLimiterManager.setEnabled(fakeContext, false)
            assertEquals(0.0f, LoudnessLimiterManager.state.value.currentGainDb, 0.01f)
            assertEquals(0.0f, liveProcessor.gainDb, 0.01f)

            LoudnessLimiterManager.setEnabled(fakeContext, true)
            assertEquals(2.0f, LoudnessLimiterManager.state.value.currentGainDb, 0.01f)
            assertEquals(2.0f, liveProcessor.gainDb, 0.01f)
        } finally {
            LoudnessLimiterManager.resetForTesting()
        }
    }
}
