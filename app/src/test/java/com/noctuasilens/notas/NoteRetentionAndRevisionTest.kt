package com.noctuasilens.notas

import com.noctuasilens.notas.domain.model.NoteDocument
import com.noctuasilens.notas.domain.model.NoteRetentionPolicy
import com.noctuasilens.notas.domain.model.NoteRevision
import com.noctuasilens.notas.domain.model.VaultSnapshot
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteRetentionAndRevisionTest {

    @Test
    fun purgeExpiredRemovesElapsedNotesAndKeepsIndefiniteAndFutureNotes() {
        val now = 1_000_000L
        val notes = listOf(
            NoteDocument(id = "indefinite", title = "Keep", expiresAtMillis = null),
            NoteDocument(id = "future", title = "Soon", expiresAtMillis = now + 5_000L),
            NoteDocument(id = "exact", title = "Expired exact", expiresAtMillis = now),
            NoteDocument(id = "past", title = "Expired past", expiresAtMillis = now - 1L)
        )

        val surviving = NoteRetentionPolicy.purgeExpired(notes, nowMs = now)
        val expired = NoteRetentionPolicy.findExpired(notes, nowMs = now)

        assertEquals(listOf("indefinite", "future"), surviving.map { it.id })
        assertEquals(listOf("exact", "past"), expired.map { it.id })
    }

    @Test
    fun recordRevisionCapsHistoryAtFiveNewestFirst() {
        var note = NoteDocument(
            id = "n1",
            title = "Title 0",
            body = "Initial body text long enough to trigger snapshots.",
            createdAtMs = 1_000L,
            updatedAtMs = 1_000L
        )

        for (step in 1..8) {
            val now = 1_000L + step * 120_000L
            val edited = note.copy(
                title = "Title $step",
                body = "${note.body} edit-$step-extra-content",
                updatedAtMs = now
            )
            val updatedRevisions = NoteRetentionPolicy.recordRevisionIfSignificant(
                previous = note,
                updated = edited,
                nowMs = now
            )
            note = edited.copy(revisions = updatedRevisions)
        }

        assertEquals(NoteRetentionPolicy.MAX_REVISIONS, note.revisions.size)
        assertEquals(5, note.revisions.size)
        assertEquals("Title 7", note.revisions.first().title)
        assertEquals("Title 3", note.revisions.last().title)
    }

    @Test
    fun recordRevisionSkipsTrivialEditWithinInterval() {
        val prev = NoteDocument(
            id = "n2",
            title = "Plan",
            body = "Draft text",
            revisions = listOf(NoteRevision(timestampMillis = 10_000L, title = "Old", body = "Old body")),
            updatedAtMs = 10_000L
        )
        val edited = prev.copy(body = "Draft text!", updatedAtMs = 12_000L)

        val result = NoteRetentionPolicy.recordRevisionIfSignificant(
            previous = prev,
            updated = edited,
            nowMs = 12_000L
        )

        assertEquals(1, result.size)
        assertEquals("Old", result.first().title)
    }

    @Test
    fun legacyVaultJsonWithoutNewFieldsDecodesWithDefaults() {
        val json = Json { ignoreUnknownKeys = true }
        val legacyPayload = """
            {
              "schemaVersion": 1,
              "categories": [],
              "notes": [
                {
                  "id": "legacy-1",
                  "title": "Legacy",
                  "body": "Still works"
                }
              ]
            }
        """.trimIndent()

        val snapshot = json.decodeFromString(VaultSnapshot.serializer(), legacyPayload)
        assertEquals(1, snapshot.notes.size)
        val note = snapshot.notes.first()
        assertTrue(note.revisions.isEmpty())
        assertNull(note.expiresAtMillis)
        assertNull(note.sketchData)
    }
}
