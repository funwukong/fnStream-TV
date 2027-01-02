package app.fnstream.mobile

import app.fnstream.mobile.core.LiveAttemptGuard
import org.junit.Assert.*
import org.junit.Test

class LiveAttemptGuardTest {
    @Test fun oldAttemptCannotStartOrClearRecovery() {
        val guard = LiveAttemptGuard()
        val old = guard.manualStart()
        assertTrue(guard.beginRecovery(old, 100))
        val active = guard.manualStart()
        assertNull(guard.autoStart(old, 101))
        assertTrue(guard.beginRecovery(active, 102))
        guard.stable(old)
        assertNotNull(guard.autoStart(active, 103))
    }

    @Test fun maximumStartsAndTimeDoNotResetOnRetry() {
        val guard = LiveAttemptGuard(budgetMs = 100, maxAutoStarts = 2)
        val first = guard.manualStart()
        assertTrue(guard.beginRecovery(first, 0))
        val second = guard.autoStart(first, 20)!!
        val third = guard.autoStart(second, 50)!!
        assertNull(guard.autoStart(third, 60))
        assertTrue(guard.expired(100))
        guard.stable(third)
        assertFalse(guard.expired(100))
        assertNull(guard.autoStart(third, 101))
        assertTrue(guard.beginRecovery(third, 101))
        assertNotNull(guard.autoStart(third, 102))
    }

    @Test fun delayedRetryCannotStartAtDeadline() {
        val guard = LiveAttemptGuard(budgetMs = 100)
        val first = guard.manualStart()
        assertTrue(guard.beginRecovery(first, 5))
        assertNull(guard.autoStart(first, 105))
        assertTrue(guard.isCurrent(first))
    }
}
