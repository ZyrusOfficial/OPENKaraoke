package com.openkaraoke.synth

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Builds a minimal but *valid* SF2 in memory: one preset (bank 0, program 0)
 * -> one instrument -> one looping square-wave sample. Byte-for-byte the same
 * layout the real .ksf files use, so [SoundFont.parse] exercises its real code
 * paths (chunk walking, record parsing, zone resolution) on the JVM.
 */
object SynthFixtures {

    const val SAMPLE_WORDS = 64
    const val SAMPLE_RATE = 48_000
    const val ORIGINAL_KEY = 60

    /** A loud square wave: every window of the loop has audible energy. */
    fun squareSampleWords(): IntArray =
        IntArray(SAMPLE_WORDS) { i -> if (i % 2 == 0) 12_000 else -12_000 }

    fun buildSf2(
        sampleWords: IntArray = squareSampleWords(),
        sampleRate: Int = SAMPLE_RATE,
        originalKey: Int = ORIGINAL_KEY,
        sampleModes: Int = 1, // 1 = continuous loop
        loopEndOffset: Int = 0, // >0 mimics GeneralUser GS: loopEnd = end + 1
    ): ByteBuffer {
        // ---- sdta/smpl ----
        val smplBody = ByteArray(sampleWords.size * 2)
        for (i in sampleWords.indices) {
            val v = sampleWords[i]
            smplBody[i * 2] = (v and 0xFF).toByte()
            smplBody[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        val sdta = list("sdta", chunk("smpl", smplBody))

        // ---- pdta ----
        // phdr: preset zone bag 0; terminal EOP at bag 1.
        val phdr = chunk(
            "phdr",
            record20("Piano") + le16(0) + le16(0) + le16(0) + le32(0) + le32(0) + le32(0) +
                record20("EOP") + le16(0) + le16(0) + le16(1) + le32(0) + le32(0) + le32(0)
        )
        // pbag: zone 0 -> gens [0,1); terminal bag starts at gen 1.
        val pbag = chunk("pbag", le16(0) + le16(0) + le16(1) + le16(0))
        // pgen: instrument = 0.
        val pgen = chunk("pgen", le16(41) + le16(0))
        // inst: instrument zone bag 0; terminal EOI at bag 1.
        val inst = chunk(
            "inst",
            record20("Inst0") + le16(0) + record20("EOI") + le16(1)
        )
        // ibag: zone 0 -> gens [0,3); terminal bag starts at gen 3.
        val ibag = chunk("ibag", le16(0) + le16(0) + le16(3) + le16(0))
        // igen: sampleID 0, sampleModes (loop), key range 0..127.
        val igen = chunk(
            "igen",
            le16(53) + le16(0) +
                le16(54) + le16(sampleModes) +
                le16(43) + le16(0x7F00) // keyLo=0, keyHi=127
        )
        // shdr: one sample + terminal EOS.
        val shdr = chunk(
            "shdr",
            record20("square") +
                le32(0) + le32(sampleWords.size) + le32(0) + le32(sampleWords.size + loopEndOffset) +
                le32(sampleRate) +
                byteArrayOf(originalKey.toByte(), 0) + le16(0) + le16(1) +
                record20("EOS") +
                le32(0) + le32(0) + le32(0) + le32(0) + le32(0) +
                byteArrayOf(0, 0) + le16(0) + le16(0)
        )
        val pdta = list("pdta", phdr + pbag + pgen + inst + ibag + igen + shdr)

        // ---- INFO is parsed only for its form; content is skipped ----
        val info = list("INFO", ByteArray(0))

        val inner = info + sdta + pdta
        // RIFF(4) + size(4) + "sfbk"(4) + payload
        val out = ByteArray(4 + 4 + 4 + inner.size)
        "RIFF".toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        le32(4 + inner.size).copyInto(out, 4)
        "sfbk".toByteArray(Charsets.US_ASCII).copyInto(out, 8)
        inner.copyInto(out, 12)
        return ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
    }

    // ------------------------------------------------------------- bytes

    private fun le16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())

    private fun le32(v: Int) = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte(),
    )

    /** 20-byte zero-padded ASCII name field. */
    private fun record20(name: String): ByteArray {
        val b = ByteArray(20)
        val bytes = name.toByteArray(Charsets.US_ASCII)
        bytes.copyInto(b, 0, 0, minOf(20, bytes.size))
        return b
    }

    private fun chunk(id: String, body: ByteArray): ByteArray {
        val head = id.toByteArray(Charsets.US_ASCII) + le32(body.size)
        return if (body.size and 1 == 1) head + body + byteArrayOf(0) else head + body
    }

    private fun list(form: String, body: ByteArray): ByteArray {
        val inner = form.toByteArray(Charsets.US_ASCII) + body
        val head = "LIST".toByteArray(Charsets.US_ASCII) + le32(inner.size)
        return if (inner.size and 1 == 1) head + inner + byteArrayOf(0) else head + inner
    }
}
