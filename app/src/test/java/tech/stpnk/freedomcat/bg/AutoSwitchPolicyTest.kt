package tech.stpnk.freedomcat.bg

import org.junit.Assert.*
import org.junit.Test

class AutoSwitchPolicyTest {
    @Test fun switchOnlyAfterThreeConsecutiveFailures() {
        val policy = AutoSwitchPolicy()
        policy.recordFailure()
        policy.recordFailure()
        assertFalse(policy.shouldSwitch())
        policy.recordSuccess()
        policy.recordFailure()
        assertFalse(policy.shouldSwitch())
        policy.recordFailure()
        policy.recordFailure()
        assertTrue(policy.shouldSwitch())
    }

    @Test fun retryIntervalIsOneThirdAndBounded() {
        assertEquals(60_000L, AutoSwitchPolicy.retryDelayMillis(3))
        assertEquals(20_000L, AutoSwitchPolicy.retryDelayMillis(0))
        assertEquals(14_400_000L, AutoSwitchPolicy.retryDelayMillis(999))
    }

    @Test fun chooseFastestPositiveResultOrNone() {
        assertEquals(3L, AutoSwitchPolicy.bestCandidate(listOf(1L to 150, 2L to -1, 3L to 60)))
        assertNull(AutoSwitchPolicy.bestCandidate(listOf(1L to 0, 2L to -1)))
        assertNull(AutoSwitchPolicy.bestCandidate(emptyList()))
    }
}
