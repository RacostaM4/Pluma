package com.noctuasilens.notas.data.vault

import com.noctuasilens.core.crypto.AesGcmCipher
import com.noctuasilens.core.crypto.Argon2idKeyDerivation
import com.noctuasilens.core.crypto.PassphraseKeyDerivation
import com.noctuasilens.notas.domain.model.ChecklistItem
import com.noctuasilens.notas.domain.model.ImageAttachment
import com.noctuasilens.notas.domain.model.NoteAccentColor
import com.noctuasilens.notas.domain.model.NoteCategory
import com.noctuasilens.notas.domain.model.NoteDocument
import com.noctuasilens.notas.domain.model.NoteFontStyle
import com.noctuasilens.notas.domain.model.NoteRevision
import com.noctuasilens.notas.domain.model.NoteTextSize
import com.noctuasilens.notas.domain.model.VaultSnapshot
import com.noctuasilens.notas.domain.model.VoiceAttachment
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.AEADBadTagException

class EncryptedVaultRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `empty directory returns empty VaultSnapshot`() {
        val key = AesGcmCipher.generateKey()
        val repo = EncryptedVaultRepository(tempFolder.newFolder("vault")) { key }

        val snapshot = repo.loadSnapshot()

        assertEquals(VaultSnapshot(), snapshot)
    }

    @Test
    fun `save and load snapshot round-trip preserves all note and category fields`() {
        val key = AesGcmCipher.generateKey()
        val repo = EncryptedVaultRepository(tempFolder.newFolder("vault")) { key }

        val expected = sampleSnapshot()
        repo.saveSnapshot(expected)

        val loaded = repo.loadSnapshot()
        assertEquals(expected, loaded)
    }

    @Test
    fun `ciphertext vault file does not contain plaintext title or body`() {
        val key = AesGcmCipher.generateKey()
        val vaultDir = tempFolder.newFolder("vault")
        val repo = EncryptedVaultRepository(vaultDir) { key }

        val secretTitle = "ClaveMaestraBancaria2026"
        val secretBody = "ContenidoConfidencialDePruebaSinFugas"
        val snapshot = VaultSnapshot(
            notes = listOf(
                NoteDocument(
                    id = "note-secret",
                    title = secretTitle,
                    body = secretBody
                )
            )
        )

        repo.saveSnapshot(snapshot)

        val vaultFile = File(vaultDir, EncryptedVaultRepository.VAULT_FILE_NAME)
        assertTrue(vaultFile.exists())
        val rawFileText = vaultFile.readBytes().toString(Charsets.UTF_8)
        assertFalse(rawFileText.contains(secretTitle))
        assertFalse(rawFileText.contains(secretBody))
    }

    @Test(expected = AEADBadTagException::class)
    fun `tampering a byte in vault file throws AEADBadTagException`() {
        val key = AesGcmCipher.generateKey()
        val vaultDir = tempFolder.newFolder("vault")
        val repo = EncryptedVaultRepository(vaultDir) { key }
        repo.saveSnapshot(sampleSnapshot())

        val vaultFile = File(vaultDir, EncryptedVaultRepository.VAULT_FILE_NAME)
        val bytes = vaultFile.readBytes()
        val tamperIndex = bytes.lastIndex
        bytes[tamperIndex] = (bytes[tamperIndex].toInt() xor 0xFF).toByte()
        vaultFile.writeBytes(bytes)

        repo.loadSnapshot()
    }

    @Test
    fun `portable passphrase backup round-trip succeeds and wrong passphrase throws AEADBadTagException`() {
        val key = AesGcmCipher.generateKey()
        val repo = EncryptedVaultRepository(tempFolder.newFolder("vault")) { key }
        val expected = sampleSnapshot()

        val correctPassphrase = "noctua-strong-passphrase".toCharArray()
        val backupBytes = repo.exportEncryptedBackup(expected, correctPassphrase)
        assertEquals(Argon2idKeyDerivation.BACKUP_VERSION_2, backupBytes[0])
        val restored = repo.importEncryptedBackup(backupBytes, correctPassphrase)
        assertEquals(expected, restored)

        val wrongPassphrase = "wrong-passphrase".toCharArray()
        var threwBadTag = false
        try {
            repo.importEncryptedBackup(backupBytes, wrongPassphrase)
        } catch (_: AEADBadTagException) {
            threwBadTag = true
        }
        assertTrue("Expected AEADBadTagException for wrong passphrase", threwBadTag)
    }

    @Test
    fun `legacy v1 PBKDF2 backup decrypts cleanly via importEncryptedBackup`() {
        val key = AesGcmCipher.generateKey()
        val repo = EncryptedVaultRepository(tempFolder.newFolder("vault")) { key }
        val expected = sampleSnapshot()
        val passphrase = "legacy-passphrase-2026".toCharArray()
        val backupAad = "noctua.notas.backup.v1".toByteArray(Charsets.UTF_8)

        val jsonBytes = Json { ignoreUnknownKeys = true; encodeDefaults = true }
            .encodeToString(VaultSnapshot.serializer(), expected)
            .toByteArray(Charsets.UTF_8)
        val v1Bytes = PassphraseKeyDerivation.encryptWithPassphrase(jsonBytes, passphrase, backupAad)
        assertEquals(0x01.toByte(), v1Bytes[0])

        val restored = repo.importEncryptedBackup(v1Bytes, passphrase)
        assertEquals(expected, restored)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `importEncryptedBackup rejects snapshots exceeding MAX_NOTES`() {
        val key = AesGcmCipher.generateKey()
        val repo = EncryptedVaultRepository(tempFolder.newFolder("vault")) { key }
        val passphrase = "bounds-passphrase-2026".toCharArray()
        val notes = List(EncryptedVaultRepository.MAX_NOTES + 1) { idx ->
            NoteDocument(id = "n-$idx", title = "T$idx")
        }
        val backupBytes = repo.exportEncryptedBackup(VaultSnapshot(notes = notes), passphrase)
        repo.importEncryptedBackup(backupBytes, passphrase)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `importEncryptedBackup rejects snapshots exceeding MAX_CATEGORIES`() {
        val key = AesGcmCipher.generateKey()
        val repo = EncryptedVaultRepository(tempFolder.newFolder("vault")) { key }
        val passphrase = "bounds-passphrase-2026".toCharArray()
        val categories = List(EncryptedVaultRepository.MAX_CATEGORIES + 1) { idx ->
            NoteCategory(id = "c-$idx", name = "C$idx")
        }
        val backupBytes = repo.exportEncryptedBackup(VaultSnapshot(categories = categories), passphrase)
        repo.importEncryptedBackup(backupBytes, passphrase)
    }

    @Test
    fun `importEncryptedBackup caps revisions per note to MAX_REVISIONS`() {
        val key = AesGcmCipher.generateKey()
        val repo = EncryptedVaultRepository(tempFolder.newFolder("vault")) { key }
        val passphrase = "bounds-passphrase-2026".toCharArray()
        val manyRevisions = List(12) { idx ->
            NoteRevision(timestampMillis = 1_700_000_000_000L + idx, title = "R$idx", body = "B$idx")
        }
        val note = NoteDocument(id = "n-rev", title = "Main", revisions = manyRevisions)
        val backupBytes = repo.exportEncryptedBackup(VaultSnapshot(notes = listOf(note)), passphrase)

        val imported = repo.importEncryptedBackup(backupBytes, passphrase)
        assertEquals(1, imported.notes.size)
        assertEquals(EncryptedVaultRepository.MAX_REVISIONS, imported.notes.first().revisions.size)
    }

    private fun sampleSnapshot(): VaultSnapshot {
        val category = NoteCategory(
            id = "cat-1",
            name = "Seguridad",
            accent = NoteAccentColor.CYAN,
            createdAtMs = 1_700_000_000_000L
        )
        val note = NoteDocument(
            id = "note-1",
            title = "Auditoria Noctua",
            body = "Verificar cifrado AES-256-GCM y limpieza de memoria.",
            categoryId = category.id,
            accent = NoteAccentColor.VIOLET,
            fontStyle = NoteFontStyle.MONO,
            textSize = NoteTextSize.LARGE,
            isPinned = true,
            checklist = listOf(
                ChecklistItem(id = "chk-1", text = "Revisar Keystore", checked = true),
                ChecklistItem(id = "chk-2", text = "Verificar EXIF stripping", checked = false)
            ),
            images = listOf(
                ImageAttachment(
                    id = "img-1",
                    createdAtMs = 1_700_000_001_000L,
                    widthPx = 1280,
                    heightPx = 720
                )
            ),
            voiceNotes = listOf(
                VoiceAttachment(
                    id = "voice-1",
                    durationMs = 14_500L,
                    createdAtMs = 1_700_000_002_000L
                )
            ),
            createdAtMs = 1_700_000_000_500L,
            updatedAtMs = 1_700_000_003_000L
        )
        return VaultSnapshot(
            schemaVersion = 1,
            categories = listOf(category),
            notes = listOf(note)
        )
    }
}
