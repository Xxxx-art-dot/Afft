package com.akramhub.music

import com.akramhub.music.auth.SubsonicAuth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubsonicAuthTest {
    @Test
    fun matchesSubsonicSpecMd5Vector() {
        val token = SubsonicAuth.createToken(password = "sesame", salt = "c19b2d")
        assertEquals("c19b2d", token.salt)
        assertEquals("26719a1196d2a940705a59634eb18eab", token.token)
    }

    @Test
    fun generatesRandomHexSaltsAndUniqueTokens() {
        val first = SubsonicAuth.createToken("my-secret-password")
        val second = SubsonicAuth.createToken("my-secret-password")

        assertEquals(24, first.salt.length)
        assertEquals(32, first.token.length)
        assertTrue(first.salt.all { it in '0'..'9' || it in 'a'..'f' })
        assertNotEquals(first.salt, second.salt)
        assertNotEquals(first.token, second.token)
    }
}
