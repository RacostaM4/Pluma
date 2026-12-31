package com.noctuasilens.notas.domain.model

import com.noctuasilens.notas.data.preferences.PinBackoffState
import org.junit.Assert.assertEquals
import org.junit.Test

class NoteRetentionPolicyTest {

    @Test
    fun `findExpired and purgeExpired handle null, future, boundary, and past expiries`() {
        val now = 1_700_000_000_000L
        val permanent = NoteDocument(id = "perm", title = "Keep", expiresAtMillis = null)
        val future = NoteDocument(id = "future", title = "Keep too", expiresAtMillis = now + 1L)
        val exact = NoteDocument(id = "exact", title = "Expired now", expiresAtMillis = now)
        val past = NoteDocument(id = "past", title = "Expired earlier", expiresAtMillis = now - 5_000L)
        val all = listOf(permanent, future, exact, past)

        val expired = NoteRetentionPolicy.findExpired(all, now)
        val surviving = NoteRetentionPolicy.purgeExpired(all, now)

        assertEquals(listOf("exact", "past"), expired.map { it.id })
        assertEquals(listOf("perm", "future"), surviving.map { it.id })
    }

    @Test
    fun `PinBackoffState applies exponential backoff starting at 5th invalid attempt up to 15 min`() {
        val t0 = 1_000_000L
        var state = PinBackoffState.RESET

        // Attempts 1..4: no cooldown
        repeat(4) {
            state = state.recordInvalid(t0)
            assertEquals(0L, state.remainingCooldownMs(t0))
        }

        // Attempt 5: 30s
        state = state.recordInvalid(t0)
        assertEquals(30_000L, state.remainingCooldownMs(t0))

        // Attempt 6: 60s
        state = state.recordInvalid(t0)
        assertEquals(60_000L, state.remainingCooldownMs(t0))

        // Attempt 7: 120s
        state = state.recordInvalid(t0)
        assertEquals(120_000L, state.remainingCooldownMs(t0))

        // Attempt 8: 240s
        state = state.recordInvalid(t0)
        assertEquals(240_000L, state.remainingCooldownMs(t0))

        // Attempt 9: 480s
        state = state.recordInvalid(t0)
        assertEquals(480_000L, state.remainingCooldownMs(t0))

        // Attempt 10+: capped at 15 minutes (900_000 ms)
        state = state.recordInvalid(t0)
        assertEquals(900_000L, state.remainingCooldownMs(t0))
        state = state.recordInvalid(t0)
        assertEquals(900_000L, state.remainingCooldownMs(t0))
    }

    @Test
    fun `PinBackoffState clamps cooldown if device clock rolls backward`() {
        val futureLocked = PinBackoffState(failedAttempts = 5, lockedUntilMs = 10_000_000L)
        val rolledBackNow = 1_000L
        assertEquals(PinBackoffState.MAX_COOLDOWN_MS, futureLocked.remainingCooldownMs(rolledBackNow))
    }
}
