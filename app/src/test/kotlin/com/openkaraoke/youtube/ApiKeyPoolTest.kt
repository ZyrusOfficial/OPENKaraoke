package com.openkaraoke.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiKeyPoolTest {

    private val keyA = "AIzaSyAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    private val keyB = "AIzaSyBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB"
    private val keyC = "AIzaSyCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC"

    @Test
    fun `ignores blank and too-short keys`() {
        val pool = ApiKeyPool(listOf("", "   ", "short", keyA))
        assertEquals(1, pool.size)
        assertEquals(listOf(keyA), pool.ordered(nowMs = 0))
    }

    @Test
    fun `deduplicates on construction and add`() {
        val pool = ApiKeyPool(listOf(keyA, keyA, " $keyA "))
        assertEquals(1, pool.size)
        assertFalse(pool.add(keyA))
        assertTrue(pool.add(keyB))
        assertEquals(2, pool.size)
    }

    @Test
    fun `remove drops a key`() {
        val pool = ApiKeyPool(listOf(keyA, keyB))
        assertTrue(pool.remove(keyB))
        assertEquals(listOf(keyA), pool.ordered(nowMs = 0))
        assertFalse(pool.remove("not-there"))
    }

    @Test
    fun `all healthy keys are offered`() {
        val pool = ApiKeyPool(listOf(keyA, keyB))
        val ordered = pool.ordered(nowMs = 0)
        assertEquals(2, ordered.size)
        assertTrue(ordered.containsAll(listOf(keyA, keyB)))
    }

    @Test
    fun `an exhausted key is skipped while its pause lasts`() {
        val pool = ApiKeyPool(listOf(keyA, keyB))
        pool.markFailed(keyA, ApiKeyPool.State.EXHAUSTED, nowMs = 1_000, pauseMs = 60_000)

        val during = pool.ordered(nowMs = 2_000)
        assertEquals(listOf(keyB), during)

        val after = pool.ordered(nowMs = 1_000 + 60_000 + 1)
        assertTrue(after.contains(keyA))
    }

    @Test
    fun `a failed key is tried after the healthy ones`() {
        val pool = ApiKeyPool(listOf(keyA, keyB, keyC))
        // A transient failure: still in rotation, but last.
        pool.markFailed(keyB, ApiKeyPool.State.HEALTHY, nowMs = 5, pauseMs = 0)
        val ordered = pool.ordered(nowMs = 10)
        assertEquals(keyB, ordered.last())
        assertEquals(3, ordered.size)
    }

    @Test
    fun `quota errors are classified`() {
        assertTrue(ApiKeyPool.isQuotaError("The request cannot be completed because you have exceeded your quota."))
        assertTrue(ApiKeyPool.isQuotaError("dailyLimitExceeded"))
        assertTrue(ApiKeyPool.isQuotaError("rateLimitExceeded"))
        assertFalse(ApiKeyPool.isQuotaError("Video not found"))
        assertFalse(ApiKeyPool.isQuotaError(null))
    }

    @Test
    fun `invalid key errors are classified`() {
        assertTrue(ApiKeyPool.isInvalidKeyError("API key not valid. Please pass a valid API key."))
        assertTrue(ApiKeyPool.isInvalidKeyError("keyInvalid"))
        assertFalse(ApiKeyPool.isInvalidKeyError("quota exceeded"))
        assertFalse(ApiKeyPool.isInvalidKeyError(""))
    }

    @Test
    fun `quota and invalid are not confused`() {
        val quota = "The request cannot be completed because you have exceeded your quota."
        assertFalse(ApiKeyPool.isInvalidKeyError(quota))
        val invalid = "API key not valid. Please pass a valid API key."
        assertFalse(ApiKeyPool.isQuotaError(invalid))
    }

    @Test
    fun `labels never reveal a whole key`() {
        val pool = ApiKeyPool(listOf(keyA))
        val label = pool.label(keyA)
        assertFalse(label.contains(keyA))
        assertTrue(label.contains("AIza"))
        // Two different keys must not produce the same label.
        assertNotEquals(pool.label(keyA), pool.label(keyB))
        assertEquals("••••", pool.label("short"))
    }

    @Test
    fun `statuses report the state and recover after the pause`() {
        val pool = ApiKeyPool(listOf(keyA))
        pool.markFailed(keyA, ApiKeyPool.State.EXHAUSTED, nowMs = 0, pauseMs = 1_000)
        assertEquals(ApiKeyPool.State.EXHAUSTED, pool.statuses(nowMs = 500).single().state)
        assertEquals(ApiKeyPool.State.HEALTHY, pool.statuses(nowMs = 2_000).single().state)
    }

    @Test
    fun `markHealthy brings a key back immediately`() {
        val pool = ApiKeyPool(listOf(keyA, keyB))
        pool.markFailed(keyA, ApiKeyPool.State.INVALID, nowMs = 0, pauseMs = 10_000_000)
        assertEquals(listOf(keyB), pool.ordered(nowMs = 1))
        pool.markHealthy(keyA)
        assertEquals(2, pool.ordered(nowMs = 1).size)
    }

    @Test
    fun `empty pool reports empty`() {
        val pool = ApiKeyPool()
        assertTrue(pool.isEmpty())
        assertTrue(pool.ordered(nowMs = 0).isEmpty())
    }
}
