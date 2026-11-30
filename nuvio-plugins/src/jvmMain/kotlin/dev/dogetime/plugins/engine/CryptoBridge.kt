package dev.dogetime.plugins.engine

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Hashes, HMAC, PBKDF2 and AES for the CryptoJS shim. Bytes cross the bridge as hex strings. */
internal object CryptoBridge {
    private val random = SecureRandom()

    fun digest(algorithm: String, dataHex: String): String =
        MessageDigest.getInstance(digestName(algorithm)).digest(dataHex.unhex()).hex()

    fun hmac(algorithm: String, keyHex: String, dataHex: String): String {
        val name = macName(algorithm)
        val mac = Mac.getInstance(name)
        // An empty key isn't allowed by SecretKeySpec; HMAC treats it as one zero byte padded out anyway.
        val key = keyHex.unhex().orOneZero()
        mac.init(SecretKeySpec(key, name))
        return mac.doFinal(dataHex.unhex()).hex()
    }

    /** PBKDF2 over raw bytes (the JDK's version only takes a char[] password). */
    fun pbkdf2(algorithm: String, passwordHex: String, saltHex: String, iterations: Int, keyBytes: Int): String {
        val name = macName(algorithm)
        val mac = Mac.getInstance(name)
        mac.init(SecretKeySpec(passwordHex.unhex().orOneZero(), name))
        val salt = saltHex.unhex()
        val out = ByteArray(keyBytes)
        var block = 1
        var offset = 0
        while (offset < keyBytes) {
            mac.update(salt)
            mac.update(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
            var u = mac.doFinal()
            val t = u.copyOf()
            repeat(iterations - 1) {
                u = mac.doFinal(u)
                for (i in t.indices) t[i] = (t[i].toInt() xor u[i].toInt()).toByte()
            }
            val n = minOf(t.size, keyBytes - offset)
            t.copyInto(out, offset, 0, n)
            offset += n
            block++
        }
        return out.hex()
    }

    /** AES without padding (the shim pads the way CryptoJS does). [mode] is CBC, ECB, CTR, CFB or OFB. */
    fun aes(encrypt: Boolean, mode: String, keyHex: String, ivHex: String, dataHex: String): String {
        val key = keyHex.unhex()
        require(key.size == 16 || key.size == 24 || key.size == 32) { "AES key must be 16, 24 or 32 bytes, not ${key.size}" }
        val m = mode.uppercase()
        val cipher = Cipher.getInstance("AES/$m/NoPadding")
        val op = if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE
        if (m == "ECB") {
            cipher.init(op, SecretKeySpec(key, "AES"))
        } else {
            val iv = ivHex.unhex().copyOf(16) // CryptoJS pads a short IV with zeros
            cipher.init(op, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        }
        return cipher.doFinal(dataHex.unhex()).hex()
    }

    fun randomHex(bytes: Int): String = ByteArray(bytes.coerceIn(0, 65536)).also(random::nextBytes).hex()

    private fun digestName(algorithm: String): String = when (algorithm.uppercase().replace("_", "-")) {
        "MD5" -> "MD5"
        "SHA1", "SHA-1" -> "SHA-1"
        "SHA224", "SHA-224" -> "SHA-224"
        "SHA256", "SHA-256" -> "SHA-256"
        "SHA384", "SHA-384" -> "SHA-384"
        "SHA512", "SHA-512" -> "SHA-512"
        else -> throw IllegalArgumentException("unsupported hash $algorithm")
    }

    private const val DIGITS = "0123456789abcdef"

    private fun ByteArray.hex(): String {
        val out = CharArray(size * 2)
        for (i in indices) {
            val v = this[i].toInt() and 0xff
            out[i * 2] = DIGITS[v ushr 4]
            out[i * 2 + 1] = DIGITS[v and 15]
        }
        return String(out)
    }

    private fun String.unhex(): ByteArray = ByteArray(length / 2) { i ->
        ((Character.digit(this[i * 2], 16) shl 4) or Character.digit(this[i * 2 + 1], 16)).toByte()
    }

    private fun ByteArray.orOneZero(): ByteArray = if (isEmpty()) ByteArray(1) else this

    private fun macName(algorithm: String): String = "Hmac" + digestName(algorithm).replace("-", "")
}
