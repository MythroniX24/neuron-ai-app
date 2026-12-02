package com.neuron.ai.data.permissions

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.permissions.PermissionMode
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Verifies grant/deny flow and session-scoped persistence of capabilities. */
class SessionPermissionManagerTest {

    @Test
    fun `request suspends until granted`() = runTest {
        val manager = SessionPermissionManager()
        val decision = async { manager.request(Capability.FILESYSTEM_READ, "read a file", "fs.read") }

        // The request should appear as pending while suspended.
        withTimeout(2_000) {
            while (manager.pendingRequests.first().isEmpty()) kotlinx.coroutines.delay(10)
        }
        val request = manager.pendingRequests.first().single()
        assertEquals(Capability.FILESYSTEM_READ, request.capability)
        assertEquals("fs.read", request.requestedBy)

        manager.grant(request.id)
        assertTrue(decision.await())
        assertTrue(manager.isGranted(Capability.FILESYSTEM_READ))
    }

    @Test
    fun `network access is on by default so web search needs no prompt`() = runTest {
        val manager = SessionPermissionManager()

        assertTrue(manager.isGranted(Capability.NETWORK))
        assertTrue(manager.request(Capability.NETWORK, "search the web", "web.search"))
        assertTrue(manager.pendingRequests.first().isEmpty())
    }

    @Test
    fun `deny resolves the request as false without granting`() = runTest {
        val manager = SessionPermissionManager()
        val decision = async { manager.request(Capability.FILESYSTEM_READ, "read a file", "fs.read") }

        withTimeout(2_000) {
            while (manager.pendingRequests.first().isEmpty()) kotlinx.coroutines.delay(10)
        }
        manager.deny(manager.pendingRequests.first().single().id)

        assertFalse(decision.await())
        assertFalse(manager.isGranted(Capability.FILESYSTEM_READ))
        assertTrue(manager.pendingRequests.first().isEmpty())
    }

    @Test
    fun `granted capability short-circuits future requests`() = runTest {
        val manager = SessionPermissionManager()
        manager.grant("anything") // no-op for unknown id

        // First request must be granted manually…
        val decision = async { manager.request(Capability.TERMINAL, "run cmd", "terminal") }
        withTimeout(2_000) {
            while (manager.pendingRequests.first().isEmpty()) kotlinx.coroutines.delay(10)
        }
        manager.grant(manager.pendingRequests.first().single().id)
        assertTrue(decision.await())

        // …then subsequent requests resolve immediately without a new prompt.
        assertTrue(manager.request(Capability.TERMINAL, "run again", "terminal"))
        assertTrue(manager.pendingRequests.first().isEmpty())
    }

    @Test
    fun `revoke removes a granted capability`() = runTest {
        val manager = SessionPermissionManager()
        val decision = async { manager.request(Capability.BROWSER, "open page", "browser") }
        withTimeout(2_000) {
            while (manager.pendingRequests.first().isEmpty()) kotlinx.coroutines.delay(10)
        }
        manager.grant(manager.pendingRequests.first().single().id)
        assertTrue(manager.isGranted(Capability.BROWSER))

        manager.revoke(Capability.BROWSER)
        assertFalse(manager.isGranted(Capability.BROWSER))
    }

    @Test
    fun `fully automated auto-grants non-destructive tools but still prompts destructive`() = runTest {
        val manager = SessionPermissionManager()
        manager.setMode(PermissionMode.FULLY_AUTOMATED)

        assertTrue(manager.request(Capability.TERMINAL, "run build", "shell", RiskLevel.ELEVATED))
        assertTrue(manager.pendingRequests.first().isEmpty())

        val destructive = async {
            manager.request(Capability.FILESYSTEM_DELETE, "delete folder", "fs.delete", RiskLevel.DESTRUCTIVE)
        }
        withTimeout(2_000) {
            while (manager.pendingRequests.first().isEmpty()) kotlinx.coroutines.delay(10)
        }
        val req = manager.pendingRequests.first().single()
        assertEquals(Capability.FILESYSTEM_DELETE, req.capability)
        manager.deny(req.id)
        assertFalse(destructive.await())
    }

    @Test
    fun `ask every time re-prompts even after session grant`() = runTest {
        val manager = SessionPermissionManager()
        val first = async { manager.request(Capability.TERMINAL, "run 1", "shell") }
        withTimeout(2_000) {
            while (manager.pendingRequests.first().isEmpty()) kotlinx.coroutines.delay(10)
        }
        manager.grant(manager.pendingRequests.first().single().id)
        assertTrue(first.await())

        manager.setMode(PermissionMode.ASK_EVERY_TIME)
        val second = async { manager.request(Capability.TERMINAL, "run 2", "shell") }
        withTimeout(2_000) {
            while (manager.pendingRequests.first().isEmpty()) kotlinx.coroutines.delay(10)
        }
        manager.deny(manager.pendingRequests.first().single().id)
        assertFalse(second.await())
    }
}
