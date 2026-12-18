package app.focusfilter.core

/**
 * Time-based one-time codes (RFC 6238, the kind any authenticator app makes), used for the friend-code lock: a friend holds
 * the key in their authenticator and reads out a code when they agree to let something loosen.
 */
object Totp {
    const val STEP_SECONDS = 30L
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun validSecret(s: String): Boolean = s.length in 16..64 && s.all { it in ALPHABET }

    fun base32(bytes: ByteArray): String {
        val sb = StringBuilder(); var buf = 0; var bits = 0
        for (b in bytes) {
            buf = (buf shl 8) or (b.toInt() and 0xff); bits += 8
            while (bits >= 5) { sb.append(ALPHABET[(buf shr (bits - 5)) and 31]); bits -= 5 }
        }
        if (bits > 0) sb.append(ALPHABET[(buf shl (5 - bits)) and 31])
        return sb.toString()
    }

    fun decode(s: String): ByteArray? {
        val out = java.io.ByteArrayOutputStream(); var buf = 0; var bits = 0
        for (ch in s.uppercase().filter { it != ' ' && it != '=' }) {
            val v = ALPHABET.indexOf(ch); if (v < 0) return null
            buf = (buf shl 5) or v; bits += 5
            if (bits >= 8) { out.write((buf shr (bits - 8)) and 0xff); bits -= 8 }
        }
        return out.toByteArray()
    }

    /** A new random key: 20 bytes, as base32 (32 characters). */
    fun newSecret(): String = base32(ByteArray(20).also { java.security.SecureRandom().nextBytes(it) })

    fun code(key: ByteArray, counter: Long, digits: Int = 6): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA1")
        mac.init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA1"))
        val msg = java.nio.ByteBuffer.allocate(8).putLong(counter).array()
        val h = mac.doFinal(msg)
        val o = h[h.size - 1].toInt() and 0x0f
        val bin = ((h[o].toInt() and 0x7f) shl 24) or ((h[o + 1].toInt() and 0xff) shl 16) or ((h[o + 2].toInt() and 0xff) shl 8) or (h[o + 3].toInt() and 0xff)
        var m = 1; repeat(digits) { m *= 10 }
        return (bin % m).toString().padStart(digits, '0')
    }

    fun codeAt(secret: String, nowMs: Long): String? = decode(secret)?.let { code(it, nowMs / 1000 / STEP_SECONDS) }

    /** Whether [entered] is the code for the current 30 seconds, or the step either side (for clock drift and typing time). */
    fun verify(secret: String, entered: String, nowMs: Long): Boolean {
        val e = entered.filter { it.isDigit() }
        if (e.length != 6) return false
        val key = decode(secret) ?: return false
        val c = nowMs / 1000 / STEP_SECONDS
        var ok = false
        for (d in -1..1) if (code(key, c + d) == e) ok = true
        return ok
    }

    /**
     * Like [verify], but a code is accepted only once: returns the time step it matched, which must be later than
     * [lastStep] (the last one accepted), or null. Storing the result and passing it back refuses a replayed code.
     */
    fun acceptStep(secret: String, entered: String, nowMs: Long, lastStep: Long): Long? {
        val e = entered.filter { it.isDigit() }
        if (e.length != 6) return null
        val key = decode(secret) ?: return null
        val c = nowMs / 1000 / STEP_SECONDS
        for (d in -1..1) { val st = c + d; if (st > lastStep && code(key, st) == e) return st }
        return null
    }

    /** The link an authenticator app reads (shown as text to send to the friend; not a QR code). */
    fun uri(secret: String, label: String = "Focus Filter Suite"): String = "otpauth://totp/" + label.replace(" ", "%20") + "?secret=" + secret + "&issuer=" + label.replace(" ", "%20")
}
