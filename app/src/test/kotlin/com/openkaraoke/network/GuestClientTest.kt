package com.openkaraoke.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The join path's failure behaviour: a first join must give up quickly and hand the
 * lobby the operating system's own reason, because that reason is what separates
 * "host not listening" from "packets never arrived" — see [LinkDiagnostics.afterFailure].
 */
class GuestClientTest {

    @Test
    fun `a join that never connects gives up quickly with the os reason`() = runBlocking {
        val reasons = mutableListOf<String?>()
        val reconnecting = mutableListOf<Int>()
        val done = CountDownLatch(1)
        // A port nothing listens on: the connect is refused immediately, the way a
        // reachable host with no room open refuses it.
        val deadPort = ServerSocket(0).use { it.localPort }
        val client = GuestClient(
            hostAddress = "127.0.0.1",
            port = deadPort,
            guestId = "guest-under-test",
            guestName = "Test",
            sampleRate = 44_100,
            onReconnecting = { reconnecting += it },
            onDisconnected = { reason ->
                reasons += reason
                done.countDown()
            },
            mainDispatcher = Dispatchers.Unconfined,
        )
        val startedAt = System.currentTimeMillis()
        client.connect()
        assertTrue("join never gave up", done.await(20, TimeUnit.SECONDS))
        val elapsed = System.currentTimeMillis() - startedAt
        client.disconnect()
        assertTrue("took ${elapsed}ms — the reconnect ladder is back", elapsed < 10_000)
        val reason = reasons.single()
        assertTrue(
            "unexpected reason: $reason",
            reason != null && reason.contains("refused", ignoreCase = true)
        )
        assertTrue(
            "a first join must not claim to be reconnecting: $reconnecting",
            reconnecting.isEmpty()
        )
    }
}
