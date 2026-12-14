package com.openkaraoke.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PinVaultTest {

    // A low iteration count keeps the suite fast; the production value is 120 000 and the
    // logic under test is independent of it.
    private val fast = 1_000

    @Test
    fun `accepts the right pin`() {
        val record = PinVault.create("4821", fast)
        assertTrue(PinVault.verify("4821", record))
    }

    @Test
    fun `rejects the wrong pin`() {
        val record = PinVault.create("4821", fast)
        assertFalse(PinVault.verify("4822", record))
        assertFalse(PinVault.verify("482", record))
        assertFalse(PinVault.verify("48210", record))
        assertFalse(PinVault.verify("", record))
    }

    @Test
    fun `salts are unique so equal pins hash differently`() {
        val a = PinVault.create("1234", fast)
        val b = PinVault.create("1234", fast)
        assertFalse(a.salt.contentEquals(b.salt))
        assertFalse(a.hash.contentEquals(b.hash))
        // …but both still verify the same PIN.
        assertTrue(PinVault.verify("1234", a))
        assertTrue(PinVault.verify("1234", b))
    }

    @Test
    fun `shape validation rejects letters and wrong lengths`() {
        assertTrue(PinVault.isValidShape("1234"))
        assertTrue(PinVault.isValidShape("12345678"))
        assertFalse(PinVault.isValidShape("123"))
        assertFalse(PinVault.isValidShape("123456789"))
        assertFalse(PinVault.isValidShape("12a4"))
        assertFalse(PinVault.isValidShape(""))
    }

    @Test(expected = PinVault.InvalidPin::class)
    fun `create refuses a non numeric pin`() {
        PinVault.create("abcd")
    }

    @Test
    fun `round trips through storage encoding`() {
        val record = PinVault.create("918273", fast)
        val decoded = PinVault.decode(PinVault.encode(record))
        assertNotNull(decoded)
        assertEquals(record.iterations, decoded!!.iterations)
        assertTrue(PinVault.verify("918273", decoded))
    }

    @Test
    fun `decode rejects junk instead of throwing`() {
        assertNull(PinVault.decode(null))
        assertNull(PinVault.decode(""))
        assertNull(PinVault.decode("not-a-record"))
        assertNull(PinVault.decode("1000:zz:zz"))
        assertNull(PinVault.decode("abc:aabb:ccdd"))
        assertNull(PinVault.decode("0::"))
    }

    @Test
    fun `obvious pins are flagged but still usable`() {
        assertTrue(PinVault.isTooObvious("0000"))
        assertTrue(PinVault.isTooObvious("1111"))
        assertTrue(PinVault.isTooObvious("1234"))
        assertTrue(PinVault.isTooObvious("4321"))
        assertTrue(PinVault.isTooObvious("123456"))
        assertTrue(PinVault.isTooObvious("2580"))
        assertFalse(PinVault.isTooObvious("4821"))
        assertFalse(PinVault.isTooObvious("1963"))
        // A weak code must still verify: the host is never locked out of their own party.
        val record = PinVault.create("1234", fast)
        assertTrue(PinVault.verify("1234", record))
    }

    @Test
    fun `old records are flagged for upgrade`() {
        // A record made by an older build with a lower work factor.
        assertTrue(PinVault.needsUpgrade(PinVault.create("4821", iterations = 10_000)))
        // A record written with the current (default) work factor needs no upgrade.
        assertFalse(PinVault.needsUpgrade(PinVault.create("4821")))
        // The upgrade path verifies the old record before anything is rewritten.
        val legacy = PinVault.create("4821", iterations = 1_000)
        assertTrue(PinVault.verify("4821", legacy))
        assertFalse(PinVault.verify("9999", legacy))
    }
}
