package com.financeapp.security

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BankLoginCleanupTest {
    private lateinit var dir: File
    private val runner = FakeRunner()
    private val secrets = FakeSecretService()

    @BeforeTest fun setUp() { dir = Files.createTempDirectory("logins").toFile() }
    @AfterTest fun tearDown() { dir.deleteRecursively() }

    private fun cleanup(os: String) = BankLoginCleanup(os, dir, runner, secrets)

    /** The file the app kept connection 1's login in: "cred_" and half the SHA-256 of "bank_connection_1". */
    private fun savedLogin(): File {
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest("bank_connection_1".toByteArray())
            .take(16).joinToString("") { "%02x".format(it) }
        return File(dir, "credentials/cred_$hash").apply { parentFile.mkdirs(); writeText("secret") }
    }

    @Test
    fun `off macOS the login files and the key that protected them are deleted`() {
        for (os in listOf("Linux", "Windows 11")) {
            val login = savedLogin()
            val oldKey = File(dir, ".credkey").apply { writeText("key") }
            secrets.secrets["credential-master-key"] = "key"
            secrets.secrets["other"] = "kept"

            assertTrue(cleanup(os).removeAll(listOf(1, 2)), os)

            assertFalse(login.exists() || login.parentFile.exists() || oldKey.exists(), os)
            assertEquals(setOf("other"), secrets.secrets.keys, os)
            assertEquals(emptyList(), runner.calls, os)
        }
    }

    @Test
    fun `with no connections nothing is touched`() {
        val login = savedLogin()
        assertTrue(cleanup("Linux").removeAll(emptyList()))
        assertTrue(cleanup("Mac OS X").removeAll(emptyList()))
        assertTrue(login.exists())
        assertEquals(emptyList(), runner.calls)
    }

    @Test
    fun `a Keychain that can't be reached is reported, after trying every login`() {
        runner.respond = { command, _ -> if ("bank_connection_1" in command) throw java.io.IOException("no security tool") else FakeRunner.ok("") }
        assertFalse(cleanup("Mac OS X").removeAll(listOf(1, 2)))
        assertEquals(2, runner.calls.size)
    }
}
