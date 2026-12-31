package com.noctuasilens.notas.ui.viewmodel

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.noctuasilens.core.crypto.DuressPinManager
import com.noctuasilens.core.crypto.DuressPinOutcome
import com.noctuasilens.core.design.NoctuaThemeMode
import com.noctuasilens.core.design.designsystem.NoctuaPersonality
import com.noctuasilens.core.security.InactivityLockManager
import com.noctuasilens.notas.data.media.EncryptedMediaStore
import com.noctuasilens.notas.data.media.VoiceNoteRecorder
import com.noctuasilens.notas.data.preferences.NotesSettingsStore
import com.noctuasilens.notas.data.preferences.PinBackoffState
import com.noctuasilens.notas.data.storage.EncryptedFileIO
import com.noctuasilens.notas.data.vault.EncryptedVaultRepository
import com.noctuasilens.notas.domain.model.NoteAccentColor
import com.noctuasilens.notas.domain.model.NoteCategory
import com.noctuasilens.notas.domain.model.NoteDocument
import com.noctuasilens.notas.domain.model.NoteRetentionPolicy
import com.noctuasilens.notas.domain.model.NoteRevision
import com.noctuasilens.notas.domain.model.NotesSettings
import com.noctuasilens.notas.domain.model.VaultSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

enum class ActiveScreen {
    HOME,
    EDITOR,
    SETTINGS,
    BRAND_STUDIO,
    ABOUT
}

@Immutable
data class NotesUiState(
    val settings: NotesSettings = NotesSettings(),
    val isLocked: Boolean = false,
    val isDecoySession: Boolean = false,
    val activeScreen: ActiveScreen = ActiveScreen.HOME,
    val categories: List<NoteCategory> = emptyList(),
    val notes: List<NoteDocument> = emptyList(),
    val selectedCategoryId: String? = null,
    val searchQuery: String = "",
    val editingNote: NoteDocument? = null,
    val isRecordingVoice: Boolean = false,
    val recordingElapsedMs: Long = 0L,
    val isReplayingOnboarding: Boolean = false,
    val statusMessage: String? = null
) {
    val filteredNotes: List<NoteDocument>
        get() {
            val validCategoryIds = categories.mapTo(HashSet()) { it.id }
            val query = searchQuery.trim()
            return notes
                .asSequence()
                .filter { note ->
                    when (selectedCategoryId) {
                        null -> true
                        UNCATEGORIZED_CATEGORY_ID ->
                            note.categoryId == null || note.categoryId !in validCategoryIds
                        else -> note.categoryId == selectedCategoryId
                    }
                }
                .filter { note ->
                    if (query.isEmpty()) {
                        true
                    } else {
                        note.title.contains(query, ignoreCase = true) ||
                            note.body.contains(query, ignoreCase = true) ||
                            note.checklist.any { it.text.contains(query, ignoreCase = true) }
                    }
                }
                .sortedWith(
                    compareByDescending<NoteDocument> { it.isPinned }
                        .thenByDescending { it.updatedAtMs }
                )
                .toList()
        }

    companion object {
        const val UNCATEGORIZED_CATEGORY_ID = "__UNCATEGORIZED__"
        const val AUTO_LOCK_DISABLED_MS = Long.MAX_VALUE
    }
}

class NotesViewModel(application: Application) : AndroidViewModel(application) {

    private val vaultRepository = EncryptedVaultRepository.createDefault(application)
    val mediaStore: EncryptedMediaStore = EncryptedMediaStore.createDefault(application)
    private val settingsStore = NotesSettingsStore(application)
    private val voiceRecorder = VoiceNoteRecorder()

    private val saveMutex = Mutex()
    private val pinVerifyMutex = Mutex()
    @Volatile
    private var vaultLoadedSuccessfully: Boolean = false
    private var recordingTimerJob: Job? = null

    private val initialSettings = settingsStore.load()
    private val initialLockRequired = isLockRequired(initialSettings)
    private var lockManager = InactivityLockManager(
        timeoutMs = sanitizeTimeoutMs(initialSettings.autoLockTimeoutMs),
        startLocked = initialLockRequired
    )

    private val _uiState = MutableStateFlow(
        NotesUiState(
            settings = initialSettings,
            isLocked = initialLockRequired
        )
    )
    val uiState: StateFlow<NotesUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val voiceTmpDir = File(application.cacheDir, "voice_tmp")
                if (voiceTmpDir.exists() && voiceTmpDir.isDirectory) {
                    voiceTmpDir.listFiles()?.forEach { file ->
                        EncryptedFileIO.secureDelete(file)
                    }
                }
            }
            loadRealVaultSnapshot()
        }
    }

    private suspend fun loadRealVaultSnapshot() {
        runCatching { vaultRepository.loadSnapshot() }
            .onSuccess { snapshot ->
                vaultLoadedSuccessfully = true
                val nowMs = System.currentTimeMillis()
                val expiredFromDisk = NoteRetentionPolicy.findExpired(snapshot.notes, nowMs)
                val survivingFromDisk = NoteRetentionPolicy.purgeExpired(snapshot.notes, nowMs)

                _uiState.update { state ->
                    if (state.isDecoySession) {
                        state
                    } else {
                        state.copy(
                            categories = snapshot.categories,
                            notes = survivingFromDisk
                        )
                    }
                }

                purgeExpiredNotesLocked(nowMs)

                if (expiredFromDisk.isNotEmpty() && !_uiState.value.isDecoySession) {
                    expiredFromDisk.forEach { note ->
                        runCatching { mediaStore.deleteAllForNote(note) }
                    }
                    persistVaultNow()
                }
            }
            .onFailure {
                _uiState.update { state ->
                    state.copy(statusMessage = "No se pudo abrir la bóveda cifrada")
                }
            }
    }

    private suspend fun purgeExpiredNotesLocked(nowMs: Long = System.currentTimeMillis()) {
        var expired: List<NoteDocument> = emptyList()
        _uiState.update { state ->
            if (state.isDecoySession) {
                return@update state
            }
            val foundExpired = NoteRetentionPolicy.findExpired(state.notes, nowMs)
            val editingExpired = state.editingNote?.let { editing ->
                val exp = editing.expiresAtMillis
                exp != null && exp <= nowMs
            } == true
            if (foundExpired.isEmpty() && !editingExpired) {
                return@update state
            }
            expired = foundExpired
            val expiredIds = foundExpired.mapTo(HashSet()) { it.id }
            val surviving = NoteRetentionPolicy.purgeExpired(state.notes, nowMs)
            val clearedEditing = state.editingNote?.takeUnless { it.id in expiredIds || editingExpired }
            val nextScreen = if (
                state.editingNote != null &&
                clearedEditing == null &&
                state.activeScreen == ActiveScreen.EDITOR
            ) {
                ActiveScreen.HOME
            } else {
                state.activeScreen
            }
            state.copy(
                notes = surviving,
                editingNote = clearedEditing,
                activeScreen = nextScreen
            )
        }
        if (expired.isNotEmpty()) {
            expired.forEach { note ->
                runCatching { mediaStore.deleteAllForNote(note) }
            }
            persistVaultNow()
        }
    }

    fun onAppBackground() {
        if (_uiState.value.isRecordingVoice || voiceRecorder.isRecording) {
            cancelVoiceRecording()
        }
        val currentSettings = _uiState.value.settings
        if (!isLockRequired(currentSettings) || isAutoLockDisabled(currentSettings.autoLockTimeoutMs)) {
            return
        }
        lockManager.onBackground()
        if (lockManager.isLocked) {
            _uiState.update {
                it.copy(
                    isLocked = true,
                    editingNote = null,
                    activeScreen = ActiveScreen.HOME
                )
            }
        }
    }

    fun onAppForeground() {
        viewModelScope.launch(Dispatchers.IO) {
            purgeExpiredNotesLocked()
        }
        val currentSettings = _uiState.value.settings
        if (!isLockRequired(currentSettings) || isAutoLockDisabled(currentSettings.autoLockTimeoutMs)) {
            return
        }
        val locked = lockManager.onForeground()
        if (locked) {
            _uiState.update {
                it.copy(
                    isLocked = true,
                    editingNote = null,
                    activeScreen = ActiveScreen.HOME
                )
            }
        }
    }

    fun onUserInteraction() {
        val currentSettings = _uiState.value.settings
        if (!isLockRequired(currentSettings) || isAutoLockDisabled(currentSettings.autoLockTimeoutMs)) {
            return
        }
        lockManager.onUserInteraction()
        if (lockManager.isLocked) {
            _uiState.update { it.copy(isLocked = true) }
        }
    }

    fun lockVaultNow() {
        if (_uiState.value.isRecordingVoice || voiceRecorder.isRecording) {
            cancelVoiceRecording()
        }
        if (!isLockRequired(_uiState.value.settings)) return
        lockManager.lockNow()
        _uiState.update {
            it.copy(
                isLocked = true,
                isDecoySession = false,
                editingNote = null,
                activeScreen = ActiveScreen.HOME
            )
        }
    }

    fun unlockVault() {
        val wasDecoy = _uiState.value.isDecoySession
        lockManager.unlock()
        _uiState.update { it.copy(isLocked = false, isDecoySession = false) }
        viewModelScope.launch(Dispatchers.IO) {
            if (wasDecoy) {
                loadRealVaultSnapshot()
            } else {
                purgeExpiredNotesLocked()
            }
        }
    }

    fun verifyPinUnlock(
        candidatePin: CharArray,
        onOutcome: (DuressPinOutcome, Long) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            var outcome = DuressPinOutcome.INVALID
            var remainingCooldownMs = 0L
            try {
                pinVerifyMutex.withLock {
                    val nowMs = System.currentTimeMillis()
                    val backoff = withContext(Dispatchers.IO) { settingsStore.loadPinBackoff() }
                    val activeCooldown = backoff.remainingCooldownMs(nowMs)
                    if (activeCooldown > 0L) {
                        remainingCooldownMs = activeCooldown
                        return@withLock
                    }
                    val record = withContext(Dispatchers.IO) { settingsStore.loadDuressPinRecord() }
                        ?: return@withLock
                    outcome = withContext(Dispatchers.Default) {
                        DuressPinManager.verify(record, candidatePin)
                    }
                    when (outcome) {
                        DuressPinOutcome.PRIMARY_UNLOCK -> {
                            withContext(Dispatchers.IO) {
                                settingsStore.savePinBackoff(PinBackoffState.RESET)
                            }
                            val wasDecoy = _uiState.value.isDecoySession
                            lockManager.unlock()
                            _uiState.update { it.copy(isLocked = false, isDecoySession = false) }
                            withContext(Dispatchers.IO) {
                                if (wasDecoy || _uiState.value.notes.isEmpty()) {
                                    loadRealVaultSnapshot()
                                } else {
                                    purgeExpiredNotesLocked()
                                }
                            }
                        }
                        DuressPinOutcome.DURESS_UNLOCK -> {
                            withContext(Dispatchers.IO) {
                                settingsStore.savePinBackoff(PinBackoffState.RESET)
                            }
                            lockManager.unlock()
                            _uiState.update {
                                it.copy(
                                    isLocked = false,
                                    isDecoySession = true,
                                    categories = emptyList(),
                                    notes = emptyList(),
                                    editingNote = null,
                                    selectedCategoryId = null,
                                    searchQuery = "",
                                    activeScreen = ActiveScreen.HOME
                                )
                            }
                        }
                        DuressPinOutcome.INVALID -> {
                            val failNow = System.currentTimeMillis()
                            val nextBackoff = backoff.recordInvalid(failNow)
                            withContext(Dispatchers.IO) {
                                settingsStore.savePinBackoff(nextBackoff)
                            }
                            remainingCooldownMs = nextBackoff.remainingCooldownMs(failNow)
                        }
                    }
                }
            } finally {
                candidatePin.fill('\u0000')
            }
            onOutcome(outcome, remainingCooldownMs)
        }
    }

    fun configureDuressPin(primaryPin: CharArray, duressPin: CharArray?): Result<Unit> = runCatching {
        val record = try {
            DuressPinManager.createRecord(primaryPin = primaryPin, duressPin = duressPin)
        } finally {
            primaryPin.fill('\u0000')
            duressPin?.fill('\u0000')
        }
        settingsStore.saveDuressPinRecord(record)
        settingsStore.savePinBackoff(PinBackoffState.RESET)
        val updated = _uiState.value.settings.copy(duressPinConfigured = true)
        _uiState.update { it.copy(settings = updated) }
        lockManager = InactivityLockManager(
            timeoutMs = sanitizeTimeoutMs(updated.autoLockTimeoutMs),
            startLocked = false
        )
    }

    fun clearDuressPin() {
        settingsStore.saveDuressPinRecord(null)
        settingsStore.savePinBackoff(PinBackoffState.RESET)
        val updated = _uiState.value.settings.copy(duressPinConfigured = false)
        _uiState.update { state ->
            state.copy(
                settings = updated,
                isLocked = if (updated.biometricLockEnabled) state.isLocked else false
            )
        }
        if (!updated.biometricLockEnabled) {
            lockManager.unlock()
        }
    }

    fun updateTheme(mode: NoctuaThemeMode) {
        updateSettings { it.copy(themeMode = mode) }
    }

    fun updatePersonality(personality: NoctuaPersonality) {
        updateSettings { it.copy(personality = personality) }
    }

    fun updateBiometricLock(enabled: Boolean) {
        val updated = updateSettings { it.copy(biometricLockEnabled = enabled) }
        if (!enabled) {
            if (!updated.duressPinConfigured) {
                lockManager.unlock()
                _uiState.update { it.copy(isLocked = false) }
            }
        } else {
            lockManager = InactivityLockManager(
                timeoutMs = sanitizeTimeoutMs(updated.autoLockTimeoutMs),
                startLocked = false
            )
        }
    }

    fun updateAutoLockTimeout(timeoutMs: Long) {
        val sanitized = if (timeoutMs < 0L) NotesUiState.AUTO_LOCK_DISABLED_MS else timeoutMs
        updateSettings { it.copy(autoLockTimeoutMs = sanitized) }
        lockManager = InactivityLockManager(
            timeoutMs = sanitizeTimeoutMs(sanitized),
            startLocked = _uiState.value.isLocked
        )
    }

    fun updateFlagSecure(enabled: Boolean) {
        updateSettings { it.copy(flagSecureEnabled = enabled) }
    }

    fun updateAntiPeeping(enabled: Boolean) {
        updateSettings { it.copy(antiPeepingEnabled = enabled) }
    }

    fun completeOnboarding() {
        updateSettings { it.copy(onboardingCompleted = true) }
        _uiState.update { it.copy(isReplayingOnboarding = false) }
    }

    fun replayOnboarding() {
        _uiState.update {
            it.copy(
                isReplayingOnboarding = true,
                activeScreen = ActiveScreen.HOME
            )
        }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun selectCategory(categoryId: String?) {
        _uiState.update { it.copy(selectedCategoryId = categoryId) }
    }

    fun createCategory(name: String, accent: NoteAccentColor) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val category = NoteCategory(
            id = UUID.randomUUID().toString(),
            name = trimmed,
            accent = accent,
            createdAtMs = System.currentTimeMillis()
        )
        _uiState.update { state ->
            state.copy(categories = state.categories + category)
        }
        persistVaultAsync()
    }

    fun renameCategory(categoryId: String, newName: String, accent: NoteAccentColor) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        _uiState.update { state ->
            state.copy(
                categories = state.categories.map { category ->
                    if (category.id == categoryId) {
                        category.copy(name = trimmed, accent = accent)
                    } else {
                        category
                    }
                }
            )
        }
        persistVaultAsync()
    }

    fun deleteCategory(categoryId: String) {
        _uiState.update { state ->
            val updatedCategories = state.categories.filterNot { it.id == categoryId }
            val updatedNotes = state.notes.map { note ->
                if (note.categoryId == categoryId) note.copy(categoryId = null) else note
            }
            val updatedEditing = state.editingNote?.let { editing ->
                if (editing.categoryId == categoryId) editing.copy(categoryId = null) else editing
            }
            val updatedSelection = if (state.selectedCategoryId == categoryId) {
                null
            } else {
                state.selectedCategoryId
            }
            state.copy(
                categories = updatedCategories,
                notes = updatedNotes,
                editingNote = updatedEditing,
                selectedCategoryId = updatedSelection
            )
        }
        persistVaultAsync()
    }

    fun openNewNote() {
        val state = _uiState.value
        val initialCategoryId = state.selectedCategoryId?.takeIf { selectedId ->
            selectedId != NotesUiState.UNCATEGORIZED_CATEGORY_ID &&
                state.categories.any { it.id == selectedId }
        }
        val now = System.currentTimeMillis()
        val newNote = NoteDocument(
            id = UUID.randomUUID().toString(),
            categoryId = initialCategoryId,
            createdAtMs = now,
            updatedAtMs = now
        )
        _uiState.update {
            it.copy(
                editingNote = newNote,
                activeScreen = ActiveScreen.EDITOR
            )
        }
    }

    fun openNote(noteId: String) {
        val target = _uiState.value.notes.find { it.id == noteId } ?: return
        _uiState.update {
            it.copy(
                editingNote = target,
                activeScreen = ActiveScreen.EDITOR
            )
        }
    }

    fun closeEditor() {
        if (_uiState.value.isRecordingVoice) {
            cancelVoiceRecording()
        }
        _uiState.update {
            it.copy(
                editingNote = null,
                activeScreen = ActiveScreen.HOME
            )
        }
    }

    fun updateEditingNote(transform: (NoteDocument) -> NoteDocument) {
        var didUpdate = false
        _uiState.update { state ->
            val current = state.editingNote ?: return@update state
            val nowMs = System.currentTimeMillis()
            val transformed = transform(current)
            val updatedRevisions = NoteRetentionPolicy.recordRevisionIfSignificant(
                previous = current,
                updated = transformed,
                nowMs = nowMs
            )
            val updated = transformed.copy(
                revisions = updatedRevisions,
                updatedAtMs = nowMs
            )
            val exists = state.notes.any { it.id == updated.id }
            val updatedNotes = if (exists) {
                state.notes.map { if (it.id == updated.id) updated else it }
            } else {
                listOf(updated) + state.notes
            }
            didUpdate = true
            state.copy(
                editingNote = updated,
                notes = updatedNotes
            )
        }
        if (didUpdate) {
            persistVaultAsync()
        }
    }

    fun restoreRevision(revision: NoteRevision) {
        val nowMs = System.currentTimeMillis()
        updateEditingNote { current ->
            val pushedHistory = NoteRetentionPolicy.pushRevision(current, nowMs = nowMs)
            current.copy(
                title = revision.title,
                body = revision.body,
                revisions = pushedHistory
            )
        }
    }

    fun setNoteExpiration(durationMs: Long?) {
        val expiresAt = durationMs?.let { System.currentTimeMillis() + it }
        updateEditingNote { current ->
            current.copy(expiresAtMillis = expiresAt)
        }
    }

    fun togglePinNote(noteId: String) {
        var didUpdate = false
        _uiState.update { state ->
            val updatedNotes = state.notes.map { note ->
                if (note.id == noteId) {
                    didUpdate = true
                    note.copy(isPinned = !note.isPinned)
                } else {
                    note
                }
            }
            val updatedEditing = state.editingNote?.let { editing ->
                if (editing.id == noteId) editing.copy(isPinned = !editing.isPinned) else editing
            }
            state.copy(notes = updatedNotes, editingNote = updatedEditing)
        }
        if (didUpdate) {
            persistVaultAsync()
        }
    }

    fun deleteNote(noteId: String) {
        val deletingEditing = _uiState.value.editingNote?.id == noteId
        if (deletingEditing && _uiState.value.isRecordingVoice) {
            cancelVoiceRecording()
        }

        var removedNote: NoteDocument? = null
        _uiState.update { state ->
            removedNote = state.notes.find { it.id == noteId }
                ?: state.editingNote?.takeIf { it.id == noteId }
            val updatedNotes = state.notes.filterNot { it.id == noteId }
            state.copy(
                notes = updatedNotes,
                editingNote = if (deletingEditing) null else state.editingNote,
                activeScreen = if (deletingEditing && state.activeScreen == ActiveScreen.EDITOR) {
                    ActiveScreen.HOME
                } else {
                    state.activeScreen
                }
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            removedNote?.let { note ->
                runCatching { mediaStore.deleteAllForNote(note) }
            }
            persistVaultNow()
        }
    }

    fun attachImage(uri: Uri) {
        val noteId = _uiState.value.editingNote?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                mediaStore.importImageFromUri(getApplication(), uri, noteId)
            }
            val attachment = result.getOrNull()
            if (attachment != null) {
                val attached = appendToNoteIfPresent(noteId) { note ->
                    note.copy(images = note.images + attachment)
                }
                if (!attached) {
                    runCatching { mediaStore.deleteImage(attachment.id) }
                }
            } else {
                _uiState.update {
                    it.copy(statusMessage = "No se pudo adjuntar la imagen")
                }
            }
        }
    }

    fun removeImage(attachmentId: String) {
        updateEditingNote { note ->
            note.copy(images = note.images.filterNot { it.id == attachmentId })
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { mediaStore.deleteImage(attachmentId) }
        }
    }

    fun startVoiceRecording() {
        if (_uiState.value.editingNote == null) return
        val started = runCatching {
            voiceRecorder.startRecording(getApplication())
        }
        if (started.isFailure) {
            _uiState.update {
                it.copy(
                    isRecordingVoice = false,
                    recordingElapsedMs = 0L,
                    statusMessage = "No se pudo iniciar la grabación de voz"
                )
            }
            return
        }

        val startClock = SystemClock.elapsedRealtime()
        _uiState.update {
            it.copy(
                isRecordingVoice = true,
                recordingElapsedMs = 0L
            )
        }
        recordingTimerJob?.cancel()
        recordingTimerJob = viewModelScope.launch {
            while (isActive) {
                delay(200L)
                val elapsed = (SystemClock.elapsedRealtime() - startClock).coerceAtLeast(0L)
                _uiState.update { state ->
                    if (state.isRecordingVoice) state.copy(recordingElapsedMs = elapsed) else state
                }
            }
        }
    }

    fun stopVoiceRecording() {
        recordingTimerJob?.cancel()
        recordingTimerJob = null

        val noteId = _uiState.value.editingNote?.id
        if (noteId == null) {
            voiceRecorder.cancelRecording()
            _uiState.update { it.copy(isRecordingVoice = false, recordingElapsedMs = 0L) }
            return
        }

        _uiState.update { it.copy(isRecordingVoice = false, recordingElapsedMs = 0L) }

        viewModelScope.launch(Dispatchers.IO) {
            val attachment = runCatching {
                voiceRecorder.stopRecordingAndEncrypt(mediaStore, noteId)
            }.getOrNull()
            if (attachment != null) {
                val attached = appendToNoteIfPresent(noteId) { note ->
                    note.copy(voiceNotes = note.voiceNotes + attachment)
                }
                if (!attached) {
                    runCatching { mediaStore.deleteVoice(attachment.id) }
                }
            } else {
                _uiState.update {
                    it.copy(statusMessage = "Nota de voz demasiado corta o vacía")
                }
            }
        }
    }

    fun cancelVoiceRecording() {
        recordingTimerJob?.cancel()
        recordingTimerJob = null
        voiceRecorder.cancelRecording()
        _uiState.update { it.copy(isRecordingVoice = false, recordingElapsedMs = 0L) }
    }

    fun removeVoiceNote(attachmentId: String) {
        updateEditingNote { note ->
            note.copy(voiceNotes = note.voiceNotes.filterNot { it.id == attachmentId })
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { mediaStore.deleteVoice(attachmentId) }
        }
    }

    fun openSettings() {
        _uiState.update { it.copy(activeScreen = ActiveScreen.SETTINGS) }
    }

    fun closeSettings() {
        _uiState.update { it.copy(activeScreen = ActiveScreen.HOME) }
    }

    fun openBrandStudio() {
        _uiState.update { it.copy(activeScreen = ActiveScreen.BRAND_STUDIO) }
    }

    fun closeBrandStudio() {
        _uiState.update { it.copy(activeScreen = ActiveScreen.SETTINGS) }
    }

    fun openAbout() {
        _uiState.update { it.copy(activeScreen = ActiveScreen.ABOUT) }
    }

    fun closeAbout() {
        _uiState.update { it.copy(activeScreen = ActiveScreen.SETTINGS) }
    }

    fun exportBackupBytes(passphrase: CharArray): Result<ByteArray> = runCatching {
        val state = _uiState.value
        val snapshot = VaultSnapshot(
            categories = state.categories,
            notes = state.notes
        )
        vaultRepository.exportEncryptedBackup(snapshot, passphrase)
    }

    fun importBackupBytes(bytes: ByteArray, passphrase: CharArray): Result<Int> = runCatching {
        val imported = vaultRepository.importEncryptedBackup(bytes, passphrase)
        require(imported.notes.size <= EncryptedVaultRepository.MAX_NOTES) {
            "Backup exceeds maximum note count (${EncryptedVaultRepository.MAX_NOTES})"
        }
        require(imported.categories.size <= EncryptedVaultRepository.MAX_CATEGORIES) {
            "Backup exceeds maximum category count (${EncryptedVaultRepository.MAX_CATEGORIES})"
        }
        val nowMs = System.currentTimeMillis()
        val survivingIncoming = NoteRetentionPolicy.purgeExpired(imported.notes, nowMs)
        val importedCount = survivingIncoming.size
        _uiState.update { state ->
            val mergedCategories = (state.categories + imported.categories)
                .distinctBy { it.id }
            val mergedNotes = LinkedHashMap<String, NoteDocument>(state.notes.size + survivingIncoming.size)
            state.notes.forEach { mergedNotes[it.id] = it }
            survivingIncoming.forEach { incoming ->
                val bounded = if (incoming.revisions.size > EncryptedVaultRepository.MAX_REVISIONS) {
                    incoming.copy(revisions = incoming.revisions.take(EncryptedVaultRepository.MAX_REVISIONS))
                } else {
                    incoming
                }
                val current = mergedNotes[bounded.id]
                if (current == null || bounded.updatedAtMs >= current.updatedAtMs) {
                    mergedNotes[bounded.id] = bounded
                }
            }
            state.copy(
                categories = mergedCategories,
                notes = mergedNotes.values.toList(),
                statusMessage = "Respaldo importado: $importedCount nota(s)"
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            purgeExpiredNotesLocked(nowMs)
            persistVaultNow()
        }
        importedCount
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    override fun onCleared() {
        super.onCleared()
        recordingTimerJob?.cancel()
        voiceRecorder.cancelRecording()
    }

    private fun appendToNoteIfPresent(
        noteId: String,
        transform: (NoteDocument) -> NoteDocument
    ): Boolean {
        var didUpdate = false
        _uiState.update { state ->
            val editing = state.editingNote?.takeIf { it.id == noteId }
            val existing = state.notes.find { it.id == noteId }
            val target = editing ?: existing ?: return@update state
            val updated = transform(target).copy(updatedAtMs = System.currentTimeMillis())
            val updatedNotes = if (existing != null) {
                state.notes.map { if (it.id == noteId) updated else it }
            } else {
                listOf(updated) + state.notes
            }
            didUpdate = true
            state.copy(
                editingNote = if (editing != null) updated else state.editingNote,
                notes = updatedNotes
            )
        }
        if (didUpdate) {
            persistVaultAsync()
        }
        return didUpdate
    }

    private fun updateSettings(transform: (NotesSettings) -> NotesSettings): NotesSettings {
        var updated = _uiState.value.settings
        _uiState.update { state ->
            updated = transform(state.settings)
            state.copy(settings = updated)
        }
        settingsStore.save(updated)
        return updated
    }

    private fun persistVaultAsync() {
        viewModelScope.launch(Dispatchers.IO) {
            persistVaultNow()
        }
    }

    private suspend fun persistVaultNow() {
        saveMutex.withLock {
            val state = _uiState.value
            // Never overwrite the real encrypted vault while in a duress decoy session.
            if (state.isDecoySession) return
            // Fail closed if the existing vault failed to load from disk.
            if (!vaultLoadedSuccessfully) {
                _uiState.update {
                    it.copy(statusMessage = "No se guardó para proteger la bóveda cifrada existente")
                }
                return
            }
            val snapshot = VaultSnapshot(
                categories = state.categories,
                notes = state.notes
            )
            runCatching { vaultRepository.saveSnapshot(snapshot) }
                .onFailure {
                    _uiState.update {
                        it.copy(statusMessage = "Error al guardar la bóveda cifrada")
                    }
                }
        }
    }

    private fun isLockRequired(settings: NotesSettings): Boolean =
        settings.biometricLockEnabled || settings.duressPinConfigured

    private fun sanitizeTimeoutMs(timeoutMs: Long): Long =
        if (timeoutMs < 0L) Long.MAX_VALUE else timeoutMs

    private fun isAutoLockDisabled(timeoutMs: Long): Boolean =
        timeoutMs < 0L || timeoutMs == NotesUiState.AUTO_LOCK_DISABLED_MS
}
