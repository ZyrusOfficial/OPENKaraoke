package com.openkaraoke.security

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The host's karaoke PIN, stored as a PBKDF2 hash.
 *
 * Threat model, stated plainly: this is a room full of friends on a shared Wi-Fi. The
 * PIN protects the host's controls from a bored guest with a packet sniffer and the app
 * installed — not from someone with the phone in their hand. It is still stored properly
 * because a 4-digit code stored in plaintext in SharedPreferences is a gift: any other
 * app with backup access (or a stolen phone) reads it.
 *
 * Design:
 *  - PBKDF2-HMAC-SHA256, 120 000 iterations, 16-byte random salt per PIN. A 4-digit
 *    space is only 10 000 values, so the iteration count is what buys time against an
 *    offline attacker; it is stored with the record so it can be raised later without
 *    invalidating existing PINs.
 *  - The PIN never crosses the network. Guests send a guess, the host compares hashes
 *    and answers yes/no (see [com.openkaraoke.network.PinThrottle] for the rate limit).
 *  - Comparison is constant-time, so a response-time side channel cannot narrow the
 *    space.
 */
object PinVault {

    private const val ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16

    const val MIN_LENGTH = 4
    const val MAX_LENGTH = 8

    data class Record(
        val salt: ByteArray,
        val hash: ByteArray,
        val iterations: Int = ITERATIONS,
    )

    /** Thrown for input that is not a valid PIN shape (length/digits), never for a wrong PIN. */
    class InvalidPin(message: String) : IllegalArgumentException(message)

    private val random = SecureRandom()

    fun isValidShape(pin: String): Boolean =
        pin.length in MIN_LENGTH..MAX_LENGTH && pin.all { it.isDigit() }

    fun validate(pin: String) {
        if (pin.length !in MIN_LENGTH..MAX_LENGTH) {
            throw InvalidPin("The PIN must be $MIN_LENGTH–$MAX_LENGTH digits.")
        }
        if (!pin.all { it.isDigit() }) {
            throw InvalidPin("The PIN can only contain digits.")
        }
    }

    fun create(pin: String, iterations: Int = ITERATIONS): Record {
        validate(pin)
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        return Record(salt = salt, hash = derive(pin, salt, iterations), iterations = iterations)
    }

    /** True when [pin] matches the record. Constant-time per candidate. */
    fun verify(pin: String, record: Record): Boolean {
        if (pin.isEmpty()) return false
        val candidate = derive(pin, record.salt, record.iterations)
        return MessageDigest.isEqual(candidate, record.hash)
    }

    /** Rehash with the current iteration count, when a record was made by an older build. */
    fun needsUpgrade(record: Record): Boolean = record.iterations < ITERATIONS

    /**
     * Rejects the PINs a karaoke crowd types first: 1234, 0000, 1111, 2580 and the like.
     * Called at creation time only — an existing weak PIN keeps working, because locking
     * a host out of their own room mid-party is worse than a guessable code.
     */
    fun isTooObvious(pin: String): Boolean {
        if (pin.length < 4) return true
        if (pin.all { it == pin[0] }) return true
        if (pin == "1234" || pin == "12345" || pin == "0123" || pin == "2580") return true
        val ascending = pin.zipWithNext().all { (a, b) -> b - a == 1 }
        val descending = pin.zipWithNext().all { (a, b) -> a - b == 1 }
        return ascending || descending
    }

    private fun derive(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    // --- serialization for SharedPreferences (no JSON dependency needed) ---

    fun encode(record: Record): String =
        "${record.iterations}:${record.salt.toHex()}:${record.hash.toHex()}"

    fun decode(encoded: String?): Record? {
        if (encoded.isNullOrBlank()) return null
        val parts = encoded.split(':')
        if (parts.size != 3) return null
        val iterations = parts[0].toIntOrNull() ?: return null
        val salt = parts[1].hexToBytes() ?: return null
        val hash = parts[2].hexToBytes() ?: return null
        if (salt.isEmpty() || hash.isEmpty() || iterations <= 0) return null
        return Record(salt, hash, iterations)
    }

    private fun ByteArray.toHex(): String =
        joinToString(separator = "") { "%02x".format(it) }

    private fun String.hexToBytes(): ByteArray? {
        if (length % 2 != 0) return null
        return try {
            ByteArray(length / 2) { i -> substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        } catch (_: NumberFormatException) {
            null
        }
    }
}
