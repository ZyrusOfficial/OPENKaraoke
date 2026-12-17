package com.openkaraoke.synth

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal SoundFont 2 reader - just what karaoke playback needs.
 *
 * Parses the RIFF/sfbk container (INFO skipped, sdta/smpl kept as a byte buffer,
 * pdta fully parsed) and resolves preset+key+velocity to playable [ResolvedZone]s
 * following the SF2.04 zone rules: preset zones filter and override instrument
 * zones, pan and attenuation sum, sample data comes from the instrument side.
 *
 * Sample bytes stay in the provided [ByteBuffer] (a memory-mapped file on device,
 * a plain array in tests) - a 32 MB bank never lands on the app heap.
 *
 * Pure Kotlin + java.nio - unit tested on the JVM with a synthetic SF2 built
 * byte-by-byte in the test.
 */
class SoundFont private constructor(
    private val smpl: ByteBuffer,
    val presets: List<Preset>,
    val instruments: List<Instrument>,
    val samples: List<SampleInfo>,
) {
    class Preset(val bank: Int, val program: Int, val name: String, val zones: List<Zone>)

    class Instrument(val name: String, val zones: List<Zone>)

    /** A key/vel-filtered zone with generator values already merged. */
    class Zone(
        val keyLo: Int,
        val keyHi: Int,
        val velLo: Int,
        val velHi: Int,
        val gens: Map<Int, Int>,
    ) {
        fun matches(key: Int, vel: Int): Boolean = key in keyLo..keyHi && vel in velLo..velHi

        fun gen(id: Int, default: Int): Int = gens[id] ?: default
    }

    class SampleInfo(
        val name: String,
        val start: Int,      // 16-bit word offsets into smpl
        val end: Int,
        val startLoop: Int,
        val endLoop: Int,
        val sampleRate: Int,
        val originalKey: Int,
        val correction: Int,
    )

    /** A zone fully prepared for the engine: filters applied, gens merged, defaults set. */
    class ResolvedZone(
        val sample: SampleInfo,
        val sampleMode: Int,          // 0 = none, 1 = continuous loop, 3 = loop until release
        val exclusiveClass: Int,
        val rootKey: Int,             // effective root (override or originalKey)
        val coarseTune: Int,
        val fineTune: Int,
        val scaleTuning: Int,
        val attenuationCb: Int,
        val pan: Int,                 // -500..500 (0.1% units)
        val delaySec: Float,
        val attackSec: Float,
        val holdSec: Float,
        val decaySec: Float,
        val sustainCb: Int,
        val releaseSec: Float,
        val keyLo: Int,
        val keyHi: Int,
    )

    fun findPreset(bank: Int, program: Int): Preset? =
        presets.firstOrNull { it.bank == bank && it.program == program }
            ?: presets.firstOrNull { it.program == program && it.bank == 0 }
            ?: presets.firstOrNull { it.bank == bank }

    /**
     * All zones that should sound for [bank]/[program]/[key]/[vel]. Preset zone
     * generators override instrument zone generators, except pan and attenuation
     * which sum (SF2.04 section 8.1.3).
     */
    fun resolve(bank: Int, program: Int, key: Int, vel: Int): List<ResolvedZone> {
        val preset = findPreset(bank, program) ?: return emptyList()
        val out = ArrayList<ResolvedZone>(4)
        for (pz in preset.zones) {
            if (!pz.matches(key, vel)) continue
            val instIdx = pz.gen(GEN_INSTRUMENT, -1)
            if (instIdx !in instruments.indices) continue
            for (iz in instruments[instIdx].zones) {
                if (!iz.matches(key, vel)) continue
                val sampleIdx = iz.gen(GEN_SAMPLEID, -1)
                if (sampleIdx !in samples.indices) continue
                val gens = HashMap(iz.gens)
                for ((g, v) in pz.gens) {
                    if (g == GEN_PAN || g == GEN_ATTENUATION) {
                        gens[g] = (gens[g] ?: 0) + v
                    } else if (g != GEN_INSTRUMENT) {
                        gens[g] = v
                    }
                }
                out.add(resolvedZone(samples[sampleIdx], Zone(iz.keyLo, iz.keyHi, iz.velLo, iz.velHi, gens)))
            }
        }
        return out
    }

    private fun resolvedZone(sample: SampleInfo, z: Zone): ResolvedZone {
        val rootOverride = z.gen(GEN_OVERRIDING_ROOT_KEY, -1)
        return ResolvedZone(
            sample = sample,
            sampleMode = z.gen(GEN_SAMPLE_MODES, 0),
            exclusiveClass = z.gen(GEN_EXCLUSIVE_CLASS, 0),
            rootKey = if (rootOverride in 0..127) rootOverride else sample.originalKey,
            coarseTune = z.gen(GEN_COARSE_TUNE, 0),
            fineTune = z.gen(GEN_FINE_TUNE, 0) + sample.correction,
            scaleTuning = z.gen(GEN_SCALE_TUNING, 100),
            attenuationCb = z.gen(GEN_ATTENUATION, 0),
            pan = z.gen(GEN_PAN, 0).coerceIn(-500, 500),
            delaySec = timecentsToSec(z.gen(GEN_DELAY, DEFAULT_TIMECENTS)),
            attackSec = timecentsToSec(z.gen(GEN_ATTACK, DEFAULT_TIMECENTS)),
            holdSec = timecentsToSec(z.gen(GEN_HOLD, DEFAULT_TIMECENTS)),
            decaySec = timecentsToSec(z.gen(GEN_DECAY, DEFAULT_TIMECENTS)),
            sustainCb = z.gen(GEN_SUSTAIN, 0).coerceAtLeast(0),
            releaseSec = timecentsToSec(z.gen(GEN_RELEASE, DEFAULT_TIMECENTS)).coerceAtLeast(0.001f),
            keyLo = z.keyLo,
            keyHi = z.keyHi,
        )
    }

    /** Absolute 16-bit sample read (word index -> little-endian PCM). */
    fun sampleAt(wordIdx: Int): Int = smpl.getShort(wordIdx * 2).toInt()

    companion object {
        const val GEN_DELAY = 33
        const val GEN_ATTACK = 34
        const val GEN_HOLD = 35
        const val GEN_DECAY = 36
        const val GEN_SUSTAIN = 37
        const val GEN_RELEASE = 38
        const val GEN_INSTRUMENT = 41
        const val GEN_KEY_RANGE = 43
        const val GEN_VEL_RANGE = 44
        const val GEN_ATTENUATION = 48
        const val GEN_PAN = 17
        const val GEN_COARSE_TUNE = 51
        const val GEN_FINE_TUNE = 52
        const val GEN_SAMPLEID = 53
        const val GEN_SAMPLE_MODES = 54
        const val GEN_SCALE_TUNING = 56
        const val GEN_EXCLUSIVE_CLASS = 57
        const val GEN_OVERRIDING_ROOT_KEY = 58

        /** -12000 timecents is the SF2 default for envelope stages (effectively zero). */
        const val DEFAULT_TIMECENTS = -12000

        private fun timecentsToSec(tc: Int): Float =
            Math.pow(2.0, tc / 1200.0).toFloat()

        // ------------------------------------------------------------------
        // API 28 compatibility (this app's minSdk). ByteBuffer's covariant
        // setters - position(int)/limit(int) returning ByteBuffer instead of
        // Buffer - only exist from Android 13; code compiled against a modern
        // android.jar emits their descriptors and dies with NoSuchMethodError
        // on older devices. Unit tests on a desktop JVM never see that, so the
        // rule here is mechanical: every setter runs through a Buffer-typed
        // receiver, whose descriptors exist on every API level.
        // ------------------------------------------------------------------

        private fun seekTo(b: java.nio.Buffer, pos: Int): java.nio.Buffer {
            b.position(pos)
            return b
        }

        private fun limitTo(b: java.nio.Buffer, end: Int): java.nio.Buffer {
            b.limit(end)
            return b
        }

        /**
         * The [pos, pos+len) window of [src] as an independent little-endian
         * buffer (a duplicate is windowed, so [src] itself is untouched).
         */
        private fun window(src: ByteBuffer, pos: Int, len: Int): ByteBuffer {
            val dup = src.duplicate()
            // Buffer-typed alias for position/limit (covariant overrides are API 34);
            // slice() must stay on the ByteBuffer receiver — Buffer#slice is also API 34.
            val view: java.nio.Buffer = dup
            view.position(pos)
            view.limit(pos + len)
            return dup.slice()
        }

        /** Parses an SF2 (whatever the file extension - .ksf, .sf2, ...). */
        fun parse(bytes: ByteBuffer): SoundFont {
            val buf = bytes.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            if (buf.remaining() < 12) throw IllegalArgumentException("soundfont too small")
            val magic = ByteArray(4)
            buf.get(magic)
            if (String(magic, Charsets.US_ASCII) != "RIFF") throw IllegalArgumentException("not a RIFF soundfont")
            buf.int // riff size
            buf.get(magic)
            if (String(magic, Charsets.US_ASCII) != "sfbk") throw IllegalArgumentException("not an sfbk soundfont")

            var smplBuf: ByteBuffer? = null
            val pdta = HashMap<String, ByteBuffer>()
            while (buf.remaining() >= 8) {
                buf.get(magic)
                val id = String(magic, Charsets.US_ASCII)
                val size = buf.int
                if (size < 0 || size > buf.remaining()) throw IllegalArgumentException("bad chunk size for $id")
                val chunkStart = buf.position()
                if (id == "LIST") {
                    buf.get(magic)
                    val form = String(magic, Charsets.US_ASCII)
                    val listEnd = chunkStart + 4 + size - 4
                    if (form == "sdta") {
                        while (buf.position() + 8 <= listEnd) {
                            buf.get(magic)
                            val sub = String(magic, Charsets.US_ASCII)
                            val subSize = buf.int
                            if (sub == "smpl") {
                                smplBuf = window(bytes, buf.position(), subSize)
                                    .order(ByteOrder.LITTLE_ENDIAN)
                            }
                            seekTo(buf, buf.position() + subSize + (subSize and 1))
                        }
                    } else if (form == "pdta") {
                        while (buf.position() + 8 <= listEnd) {
                            buf.get(magic)
                            val sub = String(magic, Charsets.US_ASCII)
                            val subSize = buf.int
                            pdta[sub] = window(bytes, buf.position(), subSize)
                                .order(ByteOrder.LITTLE_ENDIAN)
                            seekTo(buf, buf.position() + subSize + (subSize and 1))
                        }
                    }
                }
                seekTo(buf, chunkStart + size + (size and 1))
            }

            val smplData = smplBuf ?: throw IllegalArgumentException("soundfont has no sample data")
            val phdr = pdta["phdr"] ?: throw IllegalArgumentException("missing phdr")
            val pbag = pdta["pbag"] ?: throw IllegalArgumentException("missing pbag")
            val pgen = pdta["pgen"] ?: throw IllegalArgumentException("missing pgen")
            val inst = pdta["inst"] ?: throw IllegalArgumentException("missing inst")
            val ibag = pdta["ibag"] ?: throw IllegalArgumentException("missing ibag")
            val igen = pdta["igen"] ?: throw IllegalArgumentException("missing igen")
            val shdr = pdta["shdr"] ?: throw IllegalArgumentException("missing shdr")

            // shdr -> samples (drop the terminal EOS record)
            val samples = ArrayList<SampleInfo>(512)
            val shdrCount = shdr.remaining() / 46
            for (i in 0 until shdrCount - 1) {
                seekTo(shdr, i * 46)
                samples.add(readSample(shdr))
            }

            // instruments (drop terminal EOI)
            val instCount = inst.remaining() / 22
            val instBagStart = IntArray(instCount)
            val instBagEnd = IntArray(instCount)
            for (i in 0 until instCount) {
                seekTo(inst, i * 22 + 20)
                instBagStart[i] = shrt(inst.getShort())
            }
            for (i in 0 until instCount - 1) instBagEnd[i] = instBagStart[i + 1]
            instBagEnd[instCount - 1] = ibag.remaining() / 4

            val instruments = ArrayList<Instrument>(instCount)
            for (i in 0 until instCount - 1) {
                seekTo(inst, i * 22)
                val name = readName(inst)
                val zones = readZones(ibag, igen, instBagStart[i], instBagEnd[i])
                instruments.add(Instrument(name, zones))
            }

            // presets (drop terminal EOP)
            val presetCount = phdr.remaining() / 38
            val presetBagStart = IntArray(presetCount)
            val presetBagEnd = IntArray(presetCount)
            for (i in 0 until presetCount) {
                seekTo(phdr, i * 38 + 24)
                presetBagStart[i] = shrt(phdr.getShort())
            }
            for (i in 0 until presetCount - 1) presetBagEnd[i] = presetBagStart[i + 1]
            presetBagEnd[presetCount - 1] = pbag.remaining() / 4

            val presets = ArrayList<Preset>(presetCount)
            for (i in 0 until presetCount - 1) {
                seekTo(phdr, i * 38)
                val name = readName(phdr)
                val program = shrt(phdr.getShort())
                val bank = shrt(phdr.getShort())
                val zones = readZones(pbag, pgen, presetBagStart[i], presetBagEnd[i])
                presets.add(Preset(bank, program, name, zones))
            }
            if (presets.isEmpty()) throw IllegalArgumentException("soundfont has no presets")

            return SoundFont(smplData, presets, instruments, samples)
        }

        private fun shrt(v: Short): Int = v.toInt() and 0xFFFF

        private fun readName(buf: ByteBuffer): String {
            val b = ByteArray(20)
            buf.get(b)
            val end = b.indexOfFirst { it.toInt() == 0 }.let { if (it < 0) 20 else it }
            return String(b, 0, end, Charsets.US_ASCII)
        }

        private fun readSample(shdr: ByteBuffer): SampleInfo {
            val name = readName(shdr)
            val start = shdr.int
            val end = shdr.int
            val startLoop = shdr.int
            val endLoop = shdr.int
            val rate = shdr.int
            val key = shdr.get().toInt() and 0xFF
            val corr = shdr.get().toInt()
            return SampleInfo(name, start, end, startLoop, endLoop, rate, key, corr)
        }

        /** Zones for bags [from, to): each zone's gens span [genIdx(next bag) range]. */
        private fun readZones(ibag: ByteBuffer, igen: ByteBuffer, from: Int, to: Int): List<Zone> {
            val bagCount = ibag.limit() / 4 // limit, not remaining: prior calls move position
            val totalGens = igen.limit() / 4
            val genStart = IntArray(to + 1)
            for (b in from until to) {
                seekTo(ibag, b * 4)
                genStart[b - from] = shrt(ibag.getShort())
            }
            genStart[to - from] = if (to < bagCount) {
                seekTo(ibag, to * 4)
                shrt(ibag.getShort())
            } else {
                totalGens // last zone runs to the end of the generator list
            }
            val zones = ArrayList<Zone>(to - from)
            for (z in from until to) {
                val g0 = genStart[z - from]
                val g1 = if (z + 1 < to) genStart[z + 1 - from] else genStart[to - from]
                val gens = HashMap<Int, Int>(g1 - g0 + 4)
                var keyLo = 0
                var keyHi = 127
                var velLo = 0
                var velHi = 127
                for (g in g0 until g1) {
                    seekTo(igen, g * 4)
                    val oper = shrt(igen.getShort())
                    val amount = igen.short
                    when (oper) {
                        GEN_KEY_RANGE -> { keyLo = amount.toInt() and 0xFF; keyHi = (amount.toInt() ushr 8) and 0xFF }
                        GEN_VEL_RANGE -> { velLo = amount.toInt() and 0xFF; velHi = (amount.toInt() ushr 8) and 0xFF }
                        else -> gens[oper] = amount.toInt()
                    }
                }
                zones.add(Zone(keyLo, keyHi, velLo, velHi, gens))
            }
            return zones
        }
    }
}
