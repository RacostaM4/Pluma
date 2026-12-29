package com.noctuasilens.notas.domain.model

import androidx.compose.runtime.Immutable
import com.noctuasilens.core.design.NoctuaThemeMode
import com.noctuasilens.core.design.designsystem.NoctuaPersonality
import kotlinx.serialization.Serializable

@Serializable
enum class NoteFontStyle(val label: String) {
    SANS("Moderna"),
    SERIF("Editorial"),
    MONO("Código")
}

@Serializable
enum class NoteTextSize(val label: String, val bodySp: Float) {
    SMALL("Pequeña", 14f),
    NORMAL("Normal", 16f),
    LARGE("Grande", 19f)
}

@Serializable
enum class NoteAccentColor(val label: String, val hexArgb: Long) {
    DEFAULT("Obsidiana", 0xFF10B981),
    EMERALD("Esmeralda", 0xFF10B981),
    CYAN("Cian", 0xFF38BDF8),
    AMBER("Ámbar", 0xFFF59E0B),
    ROSE("Rubí", 0xFFF43F5E),
    VIOLET("Amatista", 0xFFA78BFA)
}

@Immutable
@Serializable
data class NoteCategory(
    val id: String,
    val name: String,
    val accent: NoteAccentColor = NoteAccentColor.EMERALD,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Immutable
@Serializable
data class ChecklistItem(
    val id: String,
    val text: String,
    val checked: Boolean = false
)

@Immutable
@Serializable
data class ImageAttachment(
    val id: String,
    val createdAtMs: Long = System.currentTimeMillis(),
    val widthPx: Int = 0,
    val heightPx: Int = 0
)

@Immutable
@Serializable
data class VoiceAttachment(
    val id: String,
    val durationMs: Long = 0L,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Immutable
@Serializable
data class NoteRevision(
    val timestampMillis: Long,
    val title: String,
    val body: String
)

@Immutable
@Serializable
data class NoteDocument(
    val id: String,
    val title: String = "",
    val body: String = "",
    val categoryId: String? = null,
    val accent: NoteAccentColor = NoteAccentColor.DEFAULT,
    val fontStyle: NoteFontStyle = NoteFontStyle.SANS,
    val textSize: NoteTextSize = NoteTextSize.NORMAL,
    val isPinned: Boolean = false,
    val checklist: List<ChecklistItem> = emptyList(),
    val images: List<ImageAttachment> = emptyList(),
    val voiceNotes: List<VoiceAttachment> = emptyList(),
    val revisions: List<NoteRevision> = emptyList(),
    val expiresAtMillis: Long? = null,
    val sketchData: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

object NoteRetentionPolicy {
    const val MAX_REVISIONS = 5
    const val MIN_REVISION_INTERVAL_MS = 60_000L
    const val MIN_REVISION_CHAR_DELTA = 12

    const val EXPIRY_ONE_HOUR_MS = 60L * 60L * 1000L
    const val EXPIRY_TWENTY_FOUR_HOURS_MS = 24L * EXPIRY_ONE_HOUR_MS
    const val EXPIRY_SEVEN_DAYS_MS = 7L * EXPIRY_TWENTY_FOUR_HOURS_MS

    /**
     * Returns only notes whose optional [NoteDocument.expiresAtMillis] has not elapsed.
     */
    fun purgeExpired(notes: List<NoteDocument>, nowMs: Long): List<NoteDocument> =
        notes.filter { note ->
            val expiry = note.expiresAtMillis
            expiry == null || expiry > nowMs
        }

    /**
     * Returns notes that have expired as of [nowMs] so their encrypted media files can be wiped.
     */
    fun findExpired(notes: List<NoteDocument>, nowMs: Long): List<NoteDocument> =
        notes.filter { note ->
            val expiry = note.expiresAtMillis
            expiry != null && expiry <= nowMs
        }

    /**
     * Prepends a snapshot of [previous] to [revisions] when a significant edit occurred,
     * capping the retained history to [maxRevisions] (newest first).
     */
    fun recordRevisionIfSignificant(
        previous: NoteDocument,
        updated: NoteDocument,
        nowMs: Long = updated.updatedAtMs,
        maxRevisions: Int = MAX_REVISIONS,
        minCharDelta: Int = MIN_REVISION_CHAR_DELTA,
        minIntervalMs: Long = MIN_REVISION_INTERVAL_MS
    ): List<NoteRevision> {
        val prevContentPresent = previous.title.isNotBlank() || previous.body.isNotBlank()
        if (!prevContentPresent) return updated.revisions.take(maxRevisions)

        val contentChanged = previous.title != updated.title || previous.body != updated.body
        if (!contentChanged) return updated.revisions.take(maxRevisions)

        val charDelta = kotlin.math.abs(updated.body.length - previous.body.length) +
            kotlin.math.abs(updated.title.length - previous.title.length)
        val latestRevision = previous.revisions.firstOrNull()
        val elapsedSinceLast = if (latestRevision != null) nowMs - latestRevision.timestampMillis else Long.MAX_VALUE

        val shouldSnapshot = latestRevision == null ||
            elapsedSinceLast >= minIntervalMs ||
            charDelta >= minCharDelta

        if (!shouldSnapshot) return updated.revisions.take(maxRevisions)

        val alreadySame = latestRevision != null &&
            latestRevision.title == previous.title &&
            latestRevision.body == previous.body
        if (alreadySame) return updated.revisions.take(maxRevisions)

        val snapshot = NoteRevision(
            timestampMillis = nowMs,
            title = previous.title,
            body = previous.body
        )
        return (listOf(snapshot) + previous.revisions).take(maxRevisions)
    }

    /**
     * Explicitly appends a revision snapshot (e.g., before restoring an older revision),
     * capping the retained history to [maxRevisions].
     */
    fun pushRevision(
        current: NoteDocument,
        nowMs: Long = System.currentTimeMillis(),
        maxRevisions: Int = MAX_REVISIONS
    ): List<NoteRevision> {
        val snapshot = NoteRevision(
            timestampMillis = nowMs,
            title = current.title,
            body = current.body
        )
        return (listOf(snapshot) + current.revisions).take(maxRevisions)
    }
}

@Immutable
@Serializable
data class VaultSnapshot(
    val schemaVersion: Int = 1,
    val categories: List<NoteCategory> = emptyList(),
    val notes: List<NoteDocument> = emptyList()
)

@Immutable
data class NotesSettings(
    val themeMode: NoctuaThemeMode = NoctuaThemeMode.DARK,
    val personality: NoctuaPersonality = NoctuaPersonality.CLASSIC,
    val biometricLockEnabled: Boolean = false,
    val autoLockTimeoutMs: Long = 60_000L,
    val flagSecureEnabled: Boolean = true,
    val antiPeepingEnabled: Boolean = false,
    val onboardingCompleted: Boolean = false,
    val duressPinConfigured: Boolean = false
)
