package com.openkaraoke.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MasterSearchPolicyTest {

    @Test
    fun `a plain guest always searches through the host`() {
        assertEquals(
            MasterSearchPolicy.Route.HOST,
            MasterSearchPolicy.route("bohemian rhapsody", hasMasterControl = false, preferLocal = false, localKeys = 0)
        )
        // Even with their own key: a guest without master control is asking the room to
        // answer, and the room's answer is the one the TV host will act on.
        assertEquals(
            MasterSearchPolicy.Route.HOST,
            MasterSearchPolicy.route("bohemian rhapsody", hasMasterControl = false, preferLocal = true, localKeys = 3)
        )
    }

    @Test
    fun `a master borrows the host's keys by default`() {
        assertEquals(
            MasterSearchPolicy.Route.HOST,
            MasterSearchPolicy.route("adele hello", hasMasterControl = true, preferLocal = false, localKeys = 3)
        )
    }

    @Test
    fun `a master who opted in spends their own keys`() {
        assertEquals(
            MasterSearchPolicy.Route.LOCAL,
            MasterSearchPolicy.route("adele hello", hasMasterControl = true, preferLocal = true, localKeys = 1)
        )
    }

    @Test
    fun `opting in without a key falls back to the host rather than failing`() {
        assertEquals(
            MasterSearchPolicy.Route.HOST,
            MasterSearchPolicy.route("adele hello", hasMasterControl = true, preferLocal = true, localKeys = 0)
        )
    }

    @Test
    fun `a pasted link never needs a key on either side`() {
        listOf(
            "https://youtu.be/dQw4w9WgXcQ",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "dQw4w9WgXcQ",
        ).forEach { query ->
            assertEquals(
                "should resolve locally: $query",
                MasterSearchPolicy.Route.LOCAL,
                MasterSearchPolicy.route(query, hasMasterControl = false, preferLocal = false, localKeys = 0)
            )
        }
    }

    @Test
    fun `ordinary words are not mistaken for video ids`() {
        assertFalse(MasterSearchPolicy.isDirectReference("hello"))
        assertFalse(MasterSearchPolicy.isDirectReference("adele hello"))
        assertFalse(MasterSearchPolicy.isDirectReference(""))
        assertFalse(MasterSearchPolicy.isDirectReference("abcdefghij"))   // 10 chars
        assertFalse(MasterSearchPolicy.isDirectReference("abcdefghijkl")) // 12 chars
        assertFalse(MasterSearchPolicy.isDirectReference("abc def ghij"))  // has a space
        assertTrue(MasterSearchPolicy.isDirectReference("abcdefghijk"))   // 11 chars
    }

    @Test
    fun `the note tells the truth about where the search ran`() {
        assertTrue(
            MasterSearchPolicy.describe(MasterSearchPolicy.Route.LOCAL, hasMasterControl = true, hostKeyCount = 3)
                .contains("this phone")
        )
        assertTrue(
            MasterSearchPolicy.describe(MasterSearchPolicy.Route.HOST, hasMasterControl = true, hostKeyCount = 3)
                .contains("3 keys")
        )
        assertTrue(
            MasterSearchPolicy.describe(MasterSearchPolicy.Route.HOST, hasMasterControl = true, hostKeyCount = 1)
                .contains("the host's key")
        )
        assertTrue(
            MasterSearchPolicy.describe(MasterSearchPolicy.Route.HOST, hasMasterControl = false, hostKeyCount = 0)
                .contains("host")
        )
    }

    @Test
    fun `a null pool counts as zero keys`() {
        assertEquals(0, MasterSearchPolicy.localKeyCount(null))
        assertEquals(2, MasterSearchPolicy.localKeyCount(com.openkaraoke.youtube.ApiKeyPool(listOf(
            "AIzaSyAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            "AIzaSyBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB"
        ))))
    }
}
