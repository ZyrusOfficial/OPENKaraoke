package com.openkaraoke.catalog

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/**
 * The bundled-soundfont install path: CI drops the hash-verified GeneralUser
 * GS into APK assets and first use copies it into the cache. These tests pin
 * the copy helper the Android glue calls - present, absent, and mid-stream
 * failure - because a half-written font would break every local song.
 */
class SoundFontBundlingTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val payload = "RIFF-bundled-general-user-gs".toByteArray()

    @Test
    fun bundledAssetIsCopiedIntoPlace() {
        // Parent directory deliberately absent: the helper must create it.
        val dest = File(tmp.root, "catalog/soundfont.ksf")
        val ok = copyBundled({ ByteArrayInputStream(payload) }, dest)
        assertTrue("copy should succeed", ok)
        assertArrayEquals("file must hold the exact asset bytes", payload, dest.readBytes())
        assertFalse(
            "part file must be gone after the rename",
            File(dest.parentFile, "soundfont.ksf.part").exists(),
        )
    }

    @Test
    fun missingAssetFallsBackWithoutLeftovers() {
        val dest = File(tmp.root, "catalog/soundfont.ksf")
        val ok = copyBundled({ throw FileNotFoundException("no bundled asset") }, dest)
        assertFalse("absent asset must signal fallback", ok)
        assertFalse("no destination file", dest.exists())
        assertFalse("no part file", File(dest.parentFile, "soundfont.ksf.part").exists())
    }

    @Test
    fun midStreamFailureLeavesNoPartialFile() {
        val dest = File(tmp.root, "catalog/soundfont.ksf")
        val boom: InputStream = object : InputStream() {
            private var n = 0
            override fun read(): Int {
                if (n++ > 3) throw IOException("read failed")
                return 0x52 // 'R'
            }
        }
        val ok = copyBundled({ boom }, dest)
        assertFalse("failed copy must signal fallback", ok)
        assertFalse("no half-written destination", dest.exists())
        assertFalse("no half-written part", File(dest.parentFile, "soundfont.ksf.part").exists())
    }
}
