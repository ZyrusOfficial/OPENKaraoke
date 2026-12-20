package com.openkaraoke.synth

import kotlin.math.pow

/**
 * The software synthesizer: MIDI events in, stereo float PCM out.
 *
 * A voice per (preset zone, note): sample playback with linear interpolation,
 * loop modes from the SoundFont, an SF2-style volume envelope
 * (delay/attack/hold/decay/sustain/release), per-channel volume/pan/bend/sustain
 * pedal, exclusive-class note cutting, and a soft-limited mix.
 *
 * Pure Kotlin - the unit tests render known notes and assert on the actual
 * samples (silence outside the note, energy inside, no clipping, loop keeps
 * sounding past the sample's natural end).
 *
 * Threading: one caller at a time (the player thread); [noteOn]/[noteOff] are
 * called from that same thread with events scheduled by the player clock, so no
 * locking is needed.
 */
class SynthEngine(
    private val sf: SoundFont,
    val sampleRate: Int = 48_000,
    private val maxVoices: Int = 64,
) {
    private class Voice {
        var active = false
        var zone: SoundFont.ResolvedZone? = null
        var channel = 0
        var key = 0
        var velocityAmp = 0.0
        var phase = 0.0                 // word index into the sample
        var wordsPerFrame = 0.0         // without pitch bend
        var startWord = 0
        var endWord = 0
        var startLoop = 0
        var endLoop = 0
        var loopMode = 0
        var exclusiveClass = 0
        var stage = STAGE_OFF
        var envLevel = 0.0
        var stageTime = 0.0             // seconds inside the current stage
        var attackSec = 0.0
        var holdSec = 0.0
        var decaySec = 0.0
        var sustainLevel = 0.0
        var releaseSec = 0.0
        var releaseFrom = 0.0
        var sustained = false           // held by the sustain pedal after note-off
        var age = 0L
        var gainL = 1.0
        var gainR = 1.0
    }

    private val voices = Array(maxVoices) { Voice() }
    private val programs = IntArray(16)
    private val banks = IntArray(16)
    private val channelVolume = FloatArray(16) { 100f / 127f }
    private val channelPan = IntArray(16) { 0 }
    private val sustainPedal = BooleanArray(16)
    private val bendFactor = DoubleArray(16) { 1.0 }
    private var ageCounter = 0L
    private var stealCursor = 0

    fun noteOn(channel: Int, key: Int, velocity: Int) {
        if (velocity <= 0) { noteOff(channel, key); return }
        val bank = if (channel == 9) PERCUSSION_BANK else banks[channel]
        val zones = sf.resolve(bank, programs[channel], key, velocity)
        if (zones.isEmpty()) return
        val velAmp = (velocity / 127.0).pow(1.7)
        for (z in zones) {
            if (z.exclusiveClass > 0) {
                for (v in voices) {
                    if (v.active && v.channel == channel && v.zone?.exclusiveClass == z.exclusiveClass) {
                        kill(v)
                    }
                }
            }
            val v = allocVoice() ?: continue
            initVoice(v, z, channel, key, velAmp)
        }
    }

    fun noteOff(channel: Int, key: Int) {
        for (v in voices) {
            if (v.active && v.channel == channel && v.key == key && v.stage != STAGE_RELEASE && v.stage != STAGE_OFF) {
                if (sustainPedal[channel]) {
                    v.sustained = true
                } else {
                    startRelease(v)
                }
            }
        }
    }

    fun controlChange(channel: Int, cc: Int, value: Int) {
        when (cc) {
            CC_VOLUME -> channelVolume[channel] = (value.coerceIn(0, 127)) / 127f
            CC_PAN -> {
                channelPan[channel] = value.coerceIn(0, 127)
                for (v in voices) if (v.active && v.channel == channel) applyPan(v)
            }
            CC_SUSTAIN -> {
                val down = value >= 64
                if (sustainPedal[channel] && !down) {
                    for (v in voices) {
                        if (v.active && v.channel == channel && v.sustained) startRelease(v)
                    }
                }
                sustainPedal[channel] = down
            }
            CC_ALL_SOUND_OFF -> for (v in voices) if (v.active && v.channel == channel) kill(v)
            CC_ALL_NOTES_OFF -> noteOffAll(channel)
        }
    }

    fun programChange(channel: Int, program: Int) {
        programs[channel] = program.coerceIn(0, 127)
    }

    /**
     * 14-bit pitch bend (8192 = centre), +/- 2 semitones. The factor is applied
     * per frame in [advancePhase], so no voice state has to be rewritten here.
     */
    fun pitchBend(channel: Int, value14: Int) {
        val semis = (value14.coerceIn(0, 16383) - 8192) / 8192.0 * BEND_RANGE_SEMITONES
        bendFactor[channel] = Math.pow(2.0, semis / 12.0)
    }

    fun noteOffAll(channel: Int) {
        for (v in voices) {
            if (v.active && v.channel == channel && !v.sustained) startRelease(v)
            if (v.active && v.channel == channel && v.sustained && !sustainPedal[channel]) startRelease(v)
        }
    }

    fun allOff() {
        for (v in voices) if (v.active) startRelease(v)
        sustainPedal.fill(false)
    }

    fun activeVoices(): Int {
        var n = 0
        for (v in voices) if (v.active) n++
        return n
    }

    fun anyVoiceActive(): Boolean = voices.any { it.active }

    /**
     * Render [frames] stereo frames into [out] (interleaved L,R - size >= frames*2),
     * summed and softly limited to [-1, 1].
     */
    fun render(out: FloatArray, frames: Int) {
        val dt = 1.0 / sampleRate
        for (f in 0 until frames) {
            var l = 0.0
            var r = 0.0
            for (v in voices) {
                if (!v.active) continue
                advanceEnvelope(v, dt)
                if (!v.active) continue
                val z = v.zone ?: continue
                val sample = interpolate(v, z)
                var amp = sample * v.envLevel * v.velocityAmp * channelVolume[v.channel]
                amp *= attenuationScale(z.attenuationCb)
                l += amp * v.gainL
                r += amp * v.gainR
                advancePhase(v)
            }
            val ol = (f * 2)
            out[ol] = softLimit(l)
            out[ol + 1] = softLimit(r)
        }
    }

    // ---------------------------------------------------------------- voices

    private fun allocVoice(): Voice? {
        for (v in voices) if (!v.active) return v
        // Prefer stealing a voice already in release - the ear does not hear it.
        for (v in voices) if (v.stage == STAGE_RELEASE) return v
        val v = voices[stealCursor % voices.size]
        stealCursor++
        kill(v)
        return v
    }

    private fun initVoice(v: Voice, z: SoundFont.ResolvedZone, channel: Int, key: Int, velAmp: Double) {
        v.active = true
        v.zone = z
        v.channel = channel
        v.key = key
        v.velocityAmp = velAmp
        v.startWord = z.sample.start
        v.endWord = z.sample.end
        // GeneralUser GS ships loopEnd = end + 1 on some samples (inclusive-end
        // convention); clamp so interpolation never indexes past the declared
        // sample end - sampleAt() is an absolute buffer read and would throw.
        v.startLoop = z.sample.startLoop.coerceAtLeast(v.startWord).coerceAtMost(v.endWord)
        v.endLoop = z.sample.endLoop.coerceAtLeast(v.startLoop).coerceAtMost(v.endWord)
        v.loopMode = if (z.sampleMode != LOOP_NONE && v.endLoop <= v.startLoop) {
            LOOP_NONE // degenerate loop: play as a one-shot instead of hanging
        } else {
            z.sampleMode
        }
        v.exclusiveClass = z.exclusiveClass
        v.stage = if (z.delaySec > 0f) STAGE_DELAY else STAGE_ATTACK
        v.envLevel = 0.0
        v.stageTime = 0.0
        v.attackSec = z.attackSec.toDouble().coerceAtLeast(0.001)
        v.holdSec = z.holdSec.toDouble()
        v.decaySec = z.decaySec.toDouble()
        v.sustainLevel = attenuationScale(z.sustainCb)
        v.releaseSec = z.releaseSec.toDouble()
        v.releaseFrom = 0.0
        v.sustained = false
        v.age = ageCounter++
        v.phase = z.sample.start.toDouble()
        val semis = (key - z.rootKey) * z.scaleTuning / 100.0 + z.coarseTune + z.fineTune / 100.0
        val ratio = Math.pow(2.0, semis / 12.0) * (z.sample.sampleRate.toDouble() / sampleRate)
        v.wordsPerFrame = ratio
        applyPan(v)
    }

    private fun applyPan(v: Voice) {
        val zonePan = v.zone?.pan ?: 0
        // Channel pan (0..127, 64 centre) + zone pan (-500..500, 0 centre), combined
        // to -1..1 with equal-power gains.
        val chan = (channelPan[v.channel] - 64) / 63.0
        val zone = zonePan / 500.0
        val p = (chan + zone).coerceIn(-1.0, 1.0)
        val angle = (p + 1.0) * Math.PI / 4.0
        v.gainL = Math.cos(angle)
        v.gainR = Math.sin(angle)
    }

    private fun startRelease(v: Voice) {
        if (v.stage == STAGE_OFF || v.stage == STAGE_RELEASE) return
        v.releaseFrom = v.envLevel
        v.stageTime = 0.0
        v.stage = STAGE_RELEASE
        v.sustained = false
    }

    private fun kill(v: Voice) {
        v.active = false
        v.stage = STAGE_OFF
        v.zone = null
    }

    private fun advanceEnvelope(v: Voice, dt: Double) {
        v.stageTime += dt
        when (v.stage) {
            STAGE_DELAY -> if (v.stageTime >= (v.zone?.delaySec ?: 0f)) {
                v.stage = STAGE_ATTACK; v.stageTime = 0.0
            }
            STAGE_ATTACK -> {
                val p = (v.stageTime / v.attackSec).coerceIn(0.0, 1.0)
                v.envLevel = p
                if (p >= 1.0) { v.envLevel = 1.0; v.stage = STAGE_HOLD; v.stageTime = 0.0 }
            }
            STAGE_HOLD -> if (v.stageTime >= v.holdSec) {
                v.stage = STAGE_DECAY; v.stageTime = 0.0
            }
            STAGE_DECAY -> {
                if (v.decaySec <= 0.0) {
                    v.envLevel = v.sustainLevel
                    v.stage = STAGE_SUSTAIN; v.stageTime = 0.0
                } else {
                    val p = (v.stageTime / v.decaySec).coerceIn(0.0, 1.0)
                    val k = 1.0 - p
                    v.envLevel = v.sustainLevel + (1.0 - v.sustainLevel) * k * k
                    if (p >= 1.0) { v.envLevel = v.sustainLevel; v.stage = STAGE_SUSTAIN; v.stageTime = 0.0 }
                }
            }
            STAGE_SUSTAIN -> v.envLevel = v.sustainLevel
            STAGE_RELEASE -> {
                val p = (v.stageTime / v.releaseSec).coerceIn(0.0, 1.0)
                val k = 1.0 - p
                v.envLevel = v.releaseFrom * k * k
                if (p >= 1.0) kill(v)
            }
        }
    }

    private fun interpolate(v: Voice, z: SoundFont.ResolvedZone): Double {
        val phase = v.phase
        val i = phase.toInt()
        if (i < v.startWord) return 0.0
        if (v.loopMode == LOOP_NONE && i >= v.endWord - 1) {
            // Natural end of a one-shot sample: fade handled by env; hold last frame.
            return sf.sampleAt(v.endWord - 1).toDouble() / 32768.0
        }
        val frac = phase - i
        val s0 = sf.sampleAt(i).toDouble() / 32768.0
        val next = when {
            v.loopMode != LOOP_NONE && i + 1 >= v.endLoop -> v.startLoop
            else -> i + 1
        }
        val s1 = sf.sampleAt(next).toDouble() / 32768.0
        return s0 + (s1 - s0) * frac
    }

    private fun advancePhase(v: Voice) {
        v.phase += v.wordsPerFrame * bendFactor[v.channel]
        if (v.loopMode != LOOP_NONE) {
            val len = (v.endLoop - v.startLoop).coerceAtLeast(1)
            while (v.phase >= v.endLoop) v.phase -= len
        } else if (v.phase >= v.endWord - 1) {
            // One-shot finished: silence it (env stage will drop the voice).
            v.envLevel = 0.0
            kill(v)
        }
    }

    // ---------------------------------------------------------------- math

    private fun attenuationScale(cb: Int): Double {
        if (cb <= 0) return 1.0
        return Math.pow(10.0, -cb / 200.0)
    }

    private fun softLimit(x: Double): Float {
        val v = x * OUTPUT_HEADROOM
        return when {
            v > 1.0 -> 1.0f
            v < -1.0 -> -1.0f
            else -> v.toFloat()
        }
    }

    companion object {
        const val CC_VOLUME = 7
        const val CC_PAN = 10
        const val CC_SUSTAIN = 64
        const val CC_ALL_SOUND_OFF = 120
        const val CC_ALL_NOTES_OFF = 123

        const val PERCUSSION_BANK = 128
        const val BEND_RANGE_SEMITONES = 2.0

        const val LOOP_NONE = 0
        const val LOOP_CONTINUOUS = 1
        const val LOOP_UNTIL_RELEASE = 3

        private const val STAGE_OFF = 0
        private const val STAGE_DELAY = 1
        private const val STAGE_ATTACK = 2
        private const val STAGE_HOLD = 3
        private const val STAGE_DECAY = 4
        private const val STAGE_SUSTAIN = 5
        private const val STAGE_RELEASE = 6

        /** Mix headroom before the soft clip - a full chord must not square off. */
        private const val OUTPUT_HEADROOM = 0.85
    }
}
