package com.openkaraoke.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MasterSearchPolicyTest {

    @Test
    fun `catalog search notes never mention YouTube`() {
        // The default search must not promise quota it never spends; only the
        // explicit fallback may say YouTube.
        assertFalse(MasterSearchPolicy.SEARCHING_CATALOG.contains("youtube", ignoreCase = true))
        assertFalse(MasterSearchPolicy.ANSWERED_CATALOG.contains("youtube", ignoreCase = true))
        assertTrue(MasterSearchPolicy.SEARCHING_YOUTUBE.contains("YouTube"))
        assertTrue(MasterSearchPolicy.SEARCHING_CATALOG.isNotBlank())
    }

    @Test
    fun `ordinary words always go to the room's router`() {
        // Whether this phone holds master control or owns keys no longer changes the
        // route: the host's router decides whose keys spend, and this phone's keys
        // are part of that inventory (reported with QuotaReport), not a side door.
        assertEquals(
            MasterSearchPolicy.Route.HOST,
            MasterSearchPolicy.route("bohemian rhapsody")
        )
        assertEquals(
            MasterSearchPolicy.Route.HOST,
            MasterSearchPolicy.route("adele hello")
        )
        assertEquals(
            MasterSearchPolicy.Route.HOST,
            MasterSearchPolicy.route("  take on me  ")
        )
    }

    @Test
    fun `a pasted link never needs a key or a round trip`() {
        listOf(
            "https://youtu.be/dQw4w9WgXcQ",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "dQw4w9WgXcQ",
        ).forEach { query ->
            assertEquals(
                "should resolve locally: $query",
                MasterSearchPolicy.Route.LOCAL,
                MasterSearchPolicy.route(query)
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
    fun `the note tells the truth about where the search runs`() {
        assertTrue(
            MasterSearchPolicy.describe(MasterSearchPolicy.Route.LOCAL, hasMasterControl = true)
                .contains("this phone")
        )
        assertTrue(
            MasterSearchPolicy.describe(MasterSearchPolicy.Route.HOST, hasMasterControl = true)
                .contains("your keys are preferred")
        )
        assertTrue(
            MasterSearchPolicy.describe(MasterSearchPolicy.Route.HOST, hasMasterControl = false)
                .contains("shared YouTube quota")
        )
    }
}
