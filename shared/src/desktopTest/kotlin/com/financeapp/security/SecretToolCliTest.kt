package com.financeapp.security

import com.financeapp.security.FakeRunner.Companion.fail
import com.financeapp.security.FakeRunner.Companion.ok
import kotlin.test.*

class SecretToolCliTest {

    @Test
    fun `secret-tool is available when which finds it, and the answer is cached`() {
        val runner = FakeRunner { cmd, _ -> if (cmd == listOf("which", "secret-tool")) ok("/usr/bin/secret-tool") else fail() }
        val cli = SecretToolCli(runner)
        assertTrue(cli.isAvailable())
        assertTrue(cli.isAvailable())
        assertEquals(1, runner.calls.size, "the PATH lookup runs once")
    }

    @Test
    fun `secret-tool is unavailable when which fails or cannot run`() {
        assertFalse(SecretToolCli(FakeRunner { _, _ -> fail(1) }).isAvailable())

        val throwing = FakeRunner { _, _ -> throw java.io.IOException("no which") }
        val cli = SecretToolCli(throwing)
        assertFalse(cli.isAvailable())
        assertFalse(cli.isAvailable())
        assertEquals(1, throwing.calls.size)
    }

    @Test
    fun `storing passes the secret on stdin, never on the command line`() {
        val runner = FakeRunner { _, _ -> ok("") }
        assertTrue(SecretToolCli(runner).store("db-key", "FinanceApp Key", "s3cr3t-value"))

        val cmd = runner.calls.single()
        assertEquals(
            listOf("secret-tool", "store", "--label", "FinanceApp Key", "application", "com.financeapp", "attribute", "db-key"),
            cmd
        )
        assertFalse(cmd.any { it.contains("s3cr3t-value") })
        assertEquals(listOf("s3cr3t-value"), runner.stdins)
    }

    @Test
    fun `a failed or crashing store reports false`() {
        assertFalse(SecretToolCli(FakeRunner { _, _ -> fail(1) }).store("a", "l", "v"))
        assertFalse(SecretToolCli(FakeRunner { _, _ -> throw java.io.IOException() }).store("a", "l", "v"))
    }

    @Test
    fun `lookup returns the stored value only on success with output`() {
        val found = FakeRunner { cmd, _ ->
            assertEquals(listOf("secret-tool", "lookup", "application", "com.financeapp", "attribute", "db-key"), cmd)
            ok("abc==")
        }
        assertEquals("abc==", SecretToolCli(found).lookup("db-key"))
        assertNull(SecretToolCli(FakeRunner { _, _ -> fail(1) }).lookup("db-key"))
        assertNull(SecretToolCli(FakeRunner { _, _ -> ok("") }).lookup("db-key"))
        assertNull(SecretToolCli(FakeRunner { _, _ -> throw java.io.IOException() }).lookup("db-key"))
    }

    @Test
    fun `clear reports whether secret-tool succeeded`() {
        val runner = FakeRunner { _, _ -> ok("") }
        assertTrue(SecretToolCli(runner).clear("db-key"))
        assertEquals(listOf("secret-tool", "clear", "application", "com.financeapp", "attribute", "db-key"), runner.calls.single())
        assertFalse(SecretToolCli(FakeRunner { _, _ -> fail(1) }).clear("db-key"))
        assertFalse(SecretToolCli(FakeRunner { _, _ -> throw java.io.IOException() }).clear("db-key"))
    }
}
