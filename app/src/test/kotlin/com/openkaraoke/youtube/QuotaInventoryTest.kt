package com.openkaraoke.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * The router's spending order and the day's arithmetic — the two rules a party
 * notices: whose keys go first, and when everyone gets their quota back.
 */
class QuotaInventoryTest {

    private var clock = 1_750_000_000_000L // fixed instant; tests move it
    private val inventory = QuotaInventory { clock }

    private fun report(
        id: String,
        name: String = id,
        keys: Int = 1,
        healthy: Int = 1,
        preferFirst: Boolean = false,
    ) = inventory.report(id, name, keys, healthy, preferFirst)

    @Test
    fun `the host serves first while it has capacity`() {
        inventory.refreshHost(keyCount = 2, healthyKeys = 2)
        report("g1", keys = 3, healthy = 3)
        val order = inventory.order(masterClientId = null)
        assertEquals(listOf(QuotaInventory.HOST_ID, "g1"), order.map { it.guestId })
    }

    @Test
    fun `an out-of-quota host falls through to the members`() {
        inventory.refreshHost(keyCount = 1, healthyKeys = 0)
        report("g1", keys = 1, healthy = 1)
        report("g2", keys = 2, healthy = 2)
        val order = inventory.order(masterClientId = null)
        // Most capacity first among the members: g2 (200) before g1 (100).
        assertEquals(listOf("g2", "g1"), order.map { it.guestId })
    }

    @Test
    fun `a keyless host never blocks the room`() {
        inventory.refreshHost(keyCount = 0, healthyKeys = 0)
        report("g1", keys = 1, healthy = 1)
        assertEquals(listOf("g1"), inventory.order(null).map { it.guestId })
    }

    @Test
    fun `the master's preferFirst choice outranks even the host`() {
        inventory.refreshHost(keyCount = 2, healthyKeys = 2)
        report("master", keys = 1, healthy = 1, preferFirst = true)
        report("g2", keys = 5, healthy = 5)
        val order = inventory.order(masterClientId = "master")
        // The toggle is an explicit "spend mine first" — rank 0, then host, then
        // the fullest remaining member.
        assertEquals(listOf("master", QuotaInventory.HOST_ID, "g2"), order.map { it.guestId })
    }

    @Test
    fun `preferFirst only applies while that phone holds master control`() {
        inventory.refreshHost(keyCount = 1, healthyKeys = 1)
        report("master", keys = 1, healthy = 1, preferFirst = true)
        // Master moved to nobody: the boost is gone, capacity order resumes.
        val order = inventory.order(masterClientId = null)
        assertEquals(listOf(QuotaInventory.HOST_ID, "master"), order.map { it.guestId })
    }

    @Test
    fun `exhausted and keyless members are absent from the order`() {
        inventory.refreshHost(keyCount = 1, healthyKeys = 1)
        report("nokeys", keys = 0, healthy = 0)
        report("empty", keys = 2, healthy = 0)
        report("ok", keys = 1, healthy = 1)
        assertEquals(
            listOf(QuotaInventory.HOST_ID, "ok"),
            inventory.order(null).map { it.guestId }
        )
    }

    @Test
    fun `a member on cooldown is skipped until it passes`() {
        inventory.refreshHost(keyCount = 0, healthyKeys = 0)
        report("sleepy", keys = 1, healthy = 1)
        inventory.markUnavailable("sleepy", clock + 30_000)
        assertTrue("cooldown should hide the member", inventory.order(null).isEmpty())
        clock += 30_001
        assertEquals(listOf("sleepy"), inventory.order(null).map { it.guestId })
    }

    @Test
    fun `a quota verdict empties a member until the daily reset`() {
        inventory.refreshHost(keyCount = 0, healthyKeys = 0)
        report("g1", keys = 2, healthy = 2)
        inventory.markQuotaExhausted("g1")
        assertTrue(inventory.order(null).isEmpty())
        // Ground truth beats the estimate: remaining is zero, capacity unchanged.
        assertEquals(0, inventory.entry("g1")!!.healthyKeys)
        assertEquals(200, inventory.entry("g1")!!.capacity)
        assertEquals(0, inventory.entry("g1")!!.remaining)
    }

    @Test
    fun `served searches draw down the member's remaining capacity`() {
        inventory.refreshHost(keyCount = 1, healthyKeys = 1)
        report("g1", keys = 1, healthy = 1)
        repeat(3) { inventory.recordServed(QuotaInventory.HOST_ID) }
        inventory.recordServed("g1")
        assertEquals(97, inventory.hostEntry()!!.remaining)
        assertEquals(99, inventory.entry("g1")!!.remaining)
        // The snapshot the whole room sees carries the same numbers.
        val snap = inventory.snapshot().associateBy { it.guestId }
        assertEquals(97, snap[QuotaInventory.HOST_ID]!!.remaining)
        assertTrue(snap[QuotaInventory.HOST_ID]!!.available)
    }

    @Test
    fun `counters reset at the next Pacific midnight`() {
        inventory.refreshHost(keyCount = 1, healthyKeys = 1)
        report("g1", keys = 1, healthy = 1)
        repeat(5) { inventory.recordServed(QuotaInventory.HOST_ID) }
        inventory.markQuotaExhausted("g1")

        val resetAt = QuotaInventory.nextResetMs(clock)
        assertTrue("reset must be in the future", resetAt > clock)
        clock = resetAt + 1
        inventory.tick()

        assertEquals(0, inventory.hostEntry()!!.usedToday)
        assertEquals(100, inventory.hostEntry()!!.remaining)
        // An exhausted member gets its keys back with the new day.
        assertEquals(1, inventory.entry("g1")!!.healthyKeys)
    }

    @Test
    fun `the reset time follows Pacific daylight saving`() {
        // Winter (PST, UTC-8): noon UTC on Jan 15 → midnight PT on Jan 16 = 08:00 UTC.
        val winter = utc(2026, Calendar.JANUARY, 15, 12)
        assertEquals(utc(2026, Calendar.JANUARY, 16, 8), QuotaInventory.nextResetMs(winter))
        // Summer (PDT, UTC-7): noon UTC on Jul 15 → midnight PT on Jul 16 = 07:00 UTC.
        val summer = utc(2026, Calendar.JULY, 15, 12)
        assertEquals(utc(2026, Calendar.JULY, 16, 7), QuotaInventory.nextResetMs(summer))
    }

    @Test
    fun `a leaver's capacity leaves with them`() {
        inventory.refreshHost(keyCount = 1, healthyKeys = 1)
        report("g1", keys = 1, healthy = 1)
        inventory.remove("g1")
        assertEquals(null, inventory.entry("g1"))
        assertEquals(listOf(QuotaInventory.HOST_ID), inventory.order(null).map { it.guestId })
        assertTrue(inventory.snapshot().none { it.guestId == "g1" })
    }

    @Test
    fun `availability in the snapshot matches canServe`() {
        inventory.refreshHost(keyCount = 1, healthyKeys = 1)
        report("ok", keys = 1, healthy = 1)
        report("dead", keys = 1, healthy = 0)
        val snap = inventory.snapshot().associateBy { it.guestId }
        assertTrue(snap.getValue("ok").available)
        assertFalse(snap.getValue("dead").available)
        assertFalse(snap.getValue("dead").available && snap.getValue("dead").remaining > 0)
    }

    private fun utc(year: Int, month: Int, day: Int, hour: Int): Long =
        Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(year, month, day, hour, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
}
