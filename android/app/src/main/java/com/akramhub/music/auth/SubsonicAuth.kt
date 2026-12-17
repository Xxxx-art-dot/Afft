package com.akramhub.music.auth

import java.security.MessageDigest
import java.security.SecureRandom

data class SubsonicToken(
    val salt: String,
    val token: String,
)

object SubsonicAuth {
    const val API_VERSION = "1.16.1"
    const val CLIENT_NAME = "akram-hub"
    private const val SALT_BYTES = 12
    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    fun generateSalt(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(SALT_BYTES)
        random.nextBytes(bytes)
        return bytes.toHexString()
    }

    fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return digest.toHexString()
    }

    fun createToken(
        password: String,
        salt: String = generateSalt(),
    ): SubsonicToken = SubsonicToken(
        salt = salt,
        token = md5Hex(password + salt),
    )

    private fun ByteArray.toHexString(): String {
        val out = CharArray(size * 2)
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            out[i * 2] = HEX_CHARS[v ushr 4]
            out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(out)
    }
}
