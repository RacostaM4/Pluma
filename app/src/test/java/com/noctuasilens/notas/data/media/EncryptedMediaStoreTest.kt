package com.noctuasilens.notas.data.media

import com.noctuasilens.core.crypto.AesGcmCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import java.util.UUID

class EncryptedMediaStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `valid UUID attachment IDs resolve inside mediaDir`() {
        val key = AesGcmCipher.generateKey()
        val mediaDir = tempFolder.newFolder("media")
        val store = EncryptedMediaStore(mediaDir) { key }
        val id = UUID.randomUUID().toString()

        val img = store.imageFile(id)
        val voice = store.voiceFile(id)

        assertEquals(mediaDir.canonicalFile, img.canonicalFile.parentFile)
        assertEquals(mediaDir.canonicalFile, voice.canonicalFile.parentFile)
        assertEquals("img_$id.enc", img.name)
        assertEquals("voice_$id.enc", voice.name)
    }

    @Test
    fun `malformed or traversal attachment IDs are rejected for image and voice files`() {
        val key = AesGcmCipher.generateKey()
        val mediaDir = tempFolder.newFolder("media")
        val store = EncryptedMediaStore(mediaDir) { key }

        val badIds = listOf(
            "",
            "../secret",
            "..\\secret",
            "../../etc/passwd",
            "foo/bar",
            "abc_123",
            "img_123.enc",
            "zzzz-zzzz",
            "a".repeat(65)
        )

        for (badId in badIds) {
            try {
                store.imageFile(badId)
                fail("Expected IllegalArgumentException for imageFile('$badId')")
            } catch (_: IllegalArgumentException) {
                // expected
            }

            try {
                store.voiceFile(badId)
                fail("Expected IllegalArgumentException for voiceFile('$badId')")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun `encryptVoiceFileAndWipe rejects oversized file and deletes temp file`() {
        val key = AesGcmCipher.generateKey()
        val mediaDir = tempFolder.newFolder("media")
        val store = EncryptedMediaStore(mediaDir) { key }
        val oversizedFile = tempFolder.newFile("too_big.m4a")
        RandomAccessFile(oversizedFile, "rw").use { raf ->
            raf.setLength(EncryptedMediaStore.MAX_VOICE_FILE_BYTES + 1L)
        }

        try {
            store.encryptVoiceFileAndWipe(oversizedFile, "note-1", durationMs = 1_000L)
            fail("Expected IllegalArgumentException for oversized voice file")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        assertFalse("Temp audio file must be deleted even on rejection", oversizedFile.exists())
    }

    @Test
    fun `encryptVoiceFileAndWipe rejects over-duration file and deletes temp file`() {
        val key = AesGcmCipher.generateKey()
        val mediaDir = tempFolder.newFolder("media")
        val store = EncryptedMediaStore(mediaDir) { key }
        val validSmallFile = tempFolder.newFile("long_dur.m4a")
        validSmallFile.writeBytes(byteArrayOf(1, 2, 3, 4))

        try {
            store.encryptVoiceFileAndWipe(
                validSmallFile,
                "note-1",
                durationMs = EncryptedMediaStore.MAX_VOICE_DURATION_MS + 1L
            )
            fail("Expected IllegalArgumentException for over-duration voice file")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        assertFalse("Temp audio file must be deleted even on rejection", validSmallFile.exists())
    }

    @Test
    fun `encryptVoiceFileAndWipe succeeds within bounds and wipes temp file`() {
        val key = AesGcmCipher.generateKey()
        val mediaDir = tempFolder.newFolder("media")
        val store = EncryptedMediaStore(mediaDir) { key }
        val validFile = tempFolder.newFile("ok.m4a")
        validFile.writeBytes("test-audio-bytes".toByteArray(Charsets.UTF_8))

        val attachment = store.encryptVoiceFileAndWipe(validFile, "note-1", durationMs = 5_000L)

        assertFalse(validFile.exists())
        assertTrue(store.voiceFile(attachment.id).exists())
        assertEquals(5_000L, attachment.durationMs)
    }
}
