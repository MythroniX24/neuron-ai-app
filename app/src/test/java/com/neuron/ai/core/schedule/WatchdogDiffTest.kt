package com.neuron.ai.core.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchdogDiffTest {

    @Test
    fun `first baseline captures hash without notifying and detects unchanged snapshots`() {
        val monitor = WatchdogMonitor(
            id = "wd-1",
            title = "Release Watch",
            targetUrl = "https://github.com/kotlin/kotlinx.coroutines/releases",
            mode = WatchdogMode.GITHUB_RELEASE,
            createdAtEpochMs = 1_000L
        )
        val first = WatchdogDiff.evaluate(monitor, "  Release v1.9.0  \nBug fixes and speedups.")
        assertFalse(first.changed)
        assertFalse(first.shouldNotify)

        val savedMonitor = monitor.copy(
            lastSnapshotHash = first.newHash,
            lastSnapshotText = first.normalizedText
        )
        val secondSame = WatchdogDiff.evaluate(savedMonitor, "Release   v1.9.0\nBug fixes and speedups.")
        assertFalse(secondSame.changed)
        assertFalse(secondSame.shouldNotify)

        val thirdChanged = WatchdogDiff.evaluate(savedMonitor, "Release v1.10.0\nNew stable release!")
        assertTrue(thirdChanged.changed)
        assertTrue(thirdChanged.shouldNotify)
        assertTrue(thirdChanged.summary.contains("v1.10.0"))
    }

    @Test
    fun `price_drop mode notifies only when detected price drops to or below threshold`() {
        val monitor = WatchdogMonitor(
            id = "wd-price",
            title = "Laptop Deal",
            targetUrl = "https://example.com/laptop",
            mode = WatchdogMode.PRICE_DROP,
            targetThreshold = 60000.0,
            lastSnapshotHash = WatchdogDiff.sha256("Laptop Pro Price: ₹65,990"),
            lastSnapshotText = "Laptop Pro Price: ₹65,990",
            createdAtEpochMs = 1_000L
        )

        val stillExpensive = WatchdogDiff.evaluate(monitor, "Laptop Pro Price: ₹63,499")
        assertTrue(stillExpensive.changed)
        assertFalse(stillExpensive.shouldNotify)
        assertEquals(63499.0, stillExpensive.detectedPrice!!, 0.1)

        val droppedBelowThreshold = WatchdogDiff.evaluate(monitor, "Laptop Pro Special Price: ₹58,999")
        assertTrue(droppedBelowThreshold.changed)
        assertTrue(droppedBelowThreshold.shouldNotify)
        assertEquals(58999.0, droppedBelowThreshold.detectedPrice!!, 0.1)
    }
}
