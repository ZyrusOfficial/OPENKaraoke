package com.openkaraoke.security

import android.content.Context

/**
 * The host PIN as the app sees it: hashed at rest, verified through a rate limiter.
 *
 * Kept separate from [PinVault] (pure crypto) and [PinThrottle] (pure rate limiting) so
 * both of those are unit-testable on the JVM with no Android stubs, while this class is
 * the thin, obvious glue that touches SharedPreferences.
 *
 * Master control is a per-room permission, so it lives in memory: restarting the app or
 * closing the room revokes it. A guest who had master control does not keep it after the
 * host restarts the party, which is the behaviour people expect from "the PIN I typed
 * once tonight".
 */
class PinStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val throttle = PinThrottle()

    /** True once the host has created a PIN (or explicitly skipped it). */
    fun hasPin(): Boolean = PinVault.decode(prefs.getString(KEY_PIN_RECORD, null)) != null

    fun hasSkippedSetup(): Boolean = prefs.getBoolean(KEY_SKIPPED, false)

    /**
     * True when onboarding still has to run: no PIN and the host has not said "not now".
     * Asking again on every cold start would be nagging; asking once is onboarding.
     */
    fun needsOnboarding(): Boolean = !hasPin() && !hasSkippedSetup()

    /**
     * Creates or replaces the PIN.
     *
     * @throws PinVault.InvalidPin when the code is the wrong shape. Obvious codes
     *   (1234, 0000) are *not* rejected: the caller shows a warning instead, because
     *   locking someone out of their own party over a weak code is worse.
     */
    fun setPin(pin: String) {
        val record = PinVault.create(pin)
        prefs.edit()
            .putString(KEY_PIN_RECORD, PinVault.encode(record))
            .putBoolean(KEY_SKIPPED, false)
            .apply()
        throttle.reset()
    }

    /** Removes the PIN entirely, e.g. when the host turns master control off. */
    fun clearPin() {
        prefs.edit().remove(KEY_PIN_RECORD).apply()
        throttle.reset()
    }

    /** "Not now" on the onboarding screen. */
    fun skipSetup() {
        prefs.edit().putBoolean(KEY_SKIPPED, true).apply()
    }

    data class Result(
        val granted: Boolean,
        /** Shown to the guest either way. */
        val message: String,
        /** When the guest may try again, 0 if now. */
        val retryAfterMs: Long = 0,
    )

    /**
     * Checks a guest's guess, with throttling and an upgrade path.
     *
     * @param clientId the socket the guess came from, so one phone cannot spray guesses.
     */
    fun attempt(clientId: String, pin: String, nowMs: Long = System.currentTimeMillis()): Result {
        val record = PinVault.decode(prefs.getString(KEY_PIN_RECORD, null))
            ?: return Result(false, "The host has not set a PIN. Ask them for the room code instead.")

        val verdict = throttle.canAttempt(clientId, nowMs)
        if (!verdict.allowed) {
            return Result(false, verdict.reason, verdict.retryAfterMs)
        }

        if (!PinVault.isValidShape(pin)) {
            // Count a malformed guess as a failure: otherwise "guess 1" costs nothing.
            val after = throttle.recordResult(clientId, correct = false, nowMs = nowMs)
            val range = "${PinVault.MIN_LENGTH}–${PinVault.MAX_LENGTH}"
            return Result(
                false,
                "Enter the $range-digit PIN the host shows on their phone.",
                after.retryAfterMs
            )
        }

        val correct = PinVault.verify(pin, record)
        val after = throttle.recordResult(clientId, correct = correct, nowMs = nowMs)
        if (!correct) {
            return Result(false, after.reason.ifBlank { "Wrong PIN." }, after.retryAfterMs)
        }
        if (PinVault.needsUpgrade(record)) {
            // Transparent: the host keeps the same PIN, only the stored hash is renewed.
            setPin(pin)
        }
        return Result(true, "Master control unlocked.")
    }

    fun forgetClient(clientId: String) = throttle.forget(clientId)

    companion object {
        private const val PREFS_NAME = "openkaraoke_security"
        private const val KEY_PIN_RECORD = "host_pin_record"
        private const val KEY_SKIPPED = "pin_setup_skipped"
    }
}
