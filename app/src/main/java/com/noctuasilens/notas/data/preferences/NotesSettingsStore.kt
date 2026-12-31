package com.noctuasilens.notas.data.preferences

import android.content.Context
import androidx.core.content.edit
import com.noctuasilens.core.crypto.DuressPinManager
import com.noctuasilens.core.crypto.DuressPinRecord
import com.noctuasilens.core.design.NoctuaThemeMode
import com.noctuasilens.core.design.designsystem.NoctuaPersonality
import com.noctuasilens.notas.domain.model.NotesSettings

/**
 * Tracks consecutive invalid PIN attempts and computes persisted exponential backoff cooldowns
 * (5 invalid attempts -> 30s cooldown, doubling up to 15 min).
 */
data class PinBackoffState(
    val failedAttempts: Int = 0,
    val lockedUntilMs: Long = 0L
) {
    fun remainingCooldownMs(nowMs: Long): Long {
        if (lockedUntilMs <= nowMs) return 0L
        return (lockedUntilMs - nowMs).coerceAtMost(MAX_COOLDOWN_MS)
    }

    fun recordInvalid(nowMs: Long): PinBackoffState {
        val nextAttempts = if (failedAttempts == Int.MAX_VALUE) Int.MAX_VALUE else failedAttempts + 1
        val nextLockedUntil = if (nextAttempts >= MAX_FREE_ATTEMPTS) {
            val exponent = (nextAttempts - MAX_FREE_ATTEMPTS).coerceAtMost(MAX_BACKOFF_EXPONENT)
            val cooldown = (BASE_COOLDOWN_MS shl exponent).coerceAtMost(MAX_COOLDOWN_MS)
            nowMs + cooldown
        } else {
            0L
        }
        return PinBackoffState(
            failedAttempts = nextAttempts,
            lockedUntilMs = nextLockedUntil
        )
    }

    companion object {
        const val MAX_FREE_ATTEMPTS = 5
        const val BASE_COOLDOWN_MS = 30_000L
        const val MAX_COOLDOWN_MS = 15L * 60_000L
        private const val MAX_BACKOFF_EXPONENT = 5
        val RESET = PinBackoffState(failedAttempts = 0, lockedUntilMs = 0L)
    }
}

/**
 * Persists [NotesSettings] in private app [android.content.SharedPreferences].
 */
class NotesSettingsStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    fun load(): NotesSettings {
        val defaults = NotesSettings()
        val storedTheme = prefs.getString(KEY_THEME_MODE, defaults.themeMode.name)
        val themeMode = if (storedTheme != null) {
            runCatching { NoctuaThemeMode.valueOf(storedTheme) }.getOrDefault(defaults.themeMode)
        } else {
            defaults.themeMode
        }

        val personality = NoctuaPersonality.fromStorageValue(
            prefs.getString(KEY_PERSONALITY, defaults.personality.name)
        )

        return NotesSettings(
            themeMode = themeMode,
            personality = personality,
            biometricLockEnabled = prefs.getBoolean(
                KEY_BIOMETRIC_LOCK_ENABLED,
                defaults.biometricLockEnabled
            ),
            autoLockTimeoutMs = prefs.getLong(
                KEY_AUTO_LOCK_TIMEOUT_MS,
                defaults.autoLockTimeoutMs
            ),
            flagSecureEnabled = prefs.getBoolean(
                KEY_FLAG_SECURE_ENABLED,
                defaults.flagSecureEnabled
            ),
            antiPeepingEnabled = prefs.getBoolean(
                KEY_ANTI_PEEPING_ENABLED,
                defaults.antiPeepingEnabled
            ),
            onboardingCompleted = prefs.getBoolean(
                KEY_ONBOARDING_COMPLETED,
                defaults.onboardingCompleted
            ),
            duressPinConfigured = loadDuressPinRecord() != null
        )
    }

    fun loadDuressPinRecord(): DuressPinRecord? {
        val raw = prefs.getString(KEY_DURESS_PIN_RECORD, null)
        return DuressPinManager.decode(raw)
    }

    fun saveDuressPinRecord(record: DuressPinRecord?) {
        prefs.edit {
            if (record == null) {
                remove(KEY_DURESS_PIN_RECORD)
            } else {
                putString(KEY_DURESS_PIN_RECORD, DuressPinManager.encode(record))
            }
        }
    }

    fun loadPinBackoff(): PinBackoffState = PinBackoffState(
        failedAttempts = prefs.getInt(KEY_PIN_FAILED_ATTEMPTS, 0).coerceAtLeast(0),
        lockedUntilMs = prefs.getLong(KEY_PIN_LOCKED_UNTIL_MS, 0L).coerceAtLeast(0L)
    )

    fun savePinBackoff(state: PinBackoffState) {
        prefs.edit(commit = true) {
            if (state.failedAttempts == 0 && state.lockedUntilMs == 0L) {
                remove(KEY_PIN_FAILED_ATTEMPTS)
                remove(KEY_PIN_LOCKED_UNTIL_MS)
            } else {
                putInt(KEY_PIN_FAILED_ATTEMPTS, state.failedAttempts.coerceAtLeast(0))
                putLong(KEY_PIN_LOCKED_UNTIL_MS, state.lockedUntilMs.coerceAtLeast(0L))
            }
        }
    }

    fun save(settings: NotesSettings) {
        prefs.edit {
            putString(KEY_THEME_MODE, settings.themeMode.name)
            putString(KEY_PERSONALITY, settings.personality.name)
            putBoolean(KEY_BIOMETRIC_LOCK_ENABLED, settings.biometricLockEnabled)
            putLong(KEY_AUTO_LOCK_TIMEOUT_MS, settings.autoLockTimeoutMs)
            putBoolean(KEY_FLAG_SECURE_ENABLED, settings.flagSecureEnabled)
            putBoolean(KEY_ANTI_PEEPING_ENABLED, settings.antiPeepingEnabled)
            putBoolean(KEY_ONBOARDING_COMPLETED, settings.onboardingCompleted)
        }
    }

    companion object {
        private const val PREFS_NAME = "noctua_notas_prefs"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_PERSONALITY = "ui_personality"
        private const val KEY_BIOMETRIC_LOCK_ENABLED = "biometric_lock_enabled"
        private const val KEY_AUTO_LOCK_TIMEOUT_MS = "auto_lock_timeout_ms"
        private const val KEY_FLAG_SECURE_ENABLED = "flag_secure_enabled"
        private const val KEY_ANTI_PEEPING_ENABLED = "anti_peeping_enabled"
        private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
        private const val KEY_DURESS_PIN_RECORD = "duress_pin_record"
        private const val KEY_PIN_FAILED_ATTEMPTS = "pin_failed_attempts"
        private const val KEY_PIN_LOCKED_UNTIL_MS = "pin_locked_until_ms"
    }
}
