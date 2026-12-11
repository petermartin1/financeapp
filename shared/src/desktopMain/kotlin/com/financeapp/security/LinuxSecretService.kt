package com.financeapp.security

/** The key-store operations the app needs from the freedesktop.org Secret Service. */
internal interface SecretServiceBackend {
    fun isAvailable(): Boolean
    fun store(attribute: String, label: String, value: String): Boolean
    fun lookup(attribute: String): String?
    fun clear(attribute: String): Boolean
}

/**
 * Wrapper around the freedesktop.org `secret-tool` CLI for Linux keyring integration.
 * Falls back gracefully if secret-tool is not installed.
 */
internal object LinuxSecretService : SecretServiceBackend by SecretToolCli(ProcessRunner)

/** [SecretServiceBackend] over the `secret-tool` CLI, run through [runner]. */
internal class SecretToolCli(private val runner: CommandRunner) : SecretServiceBackend {
    private var available: Boolean? = null

    override fun isAvailable(): Boolean {
        available?.let { return it }
        val result = try {
            runner.run(listOf("which", "secret-tool"), timeoutSeconds = 5)
        } catch (e: Exception) {
            return false.also { available = it }
        }
        return (result.exitCode == 0).also { available = it }
    }

    override fun store(attribute: String, label: String, value: String): Boolean {
        return try {
            val result = runner.runWithStdin(
                command = listOf(
                    "secret-tool", "store",
                    "--label", label,
                    "application", "com.financeapp",
                    "attribute", attribute
                ),
                stdinContent = value,
                timeoutSeconds = 10
            )
            result.exitCode == 0
        } catch (e: Exception) {
            false
        }
    }

    override fun lookup(attribute: String): String? {
        return try {
            val result = runner.run(
                listOf(
                    "secret-tool", "lookup",
                    "application", "com.financeapp",
                    "attribute", attribute
                ),
                timeoutSeconds = 10
            )
            if (result.exitCode == 0 && result.stdout.isNotEmpty()) result.stdout else null
        } catch (e: Exception) {
            null
        }
    }

    override fun clear(attribute: String): Boolean {
        return try {
            val result = runner.run(
                listOf(
                    "secret-tool", "clear",
                    "application", "com.financeapp",
                    "attribute", attribute
                ),
                timeoutSeconds = 10
            )
            result.exitCode == 0
        } catch (e: Exception) {
            false
        }
    }
}
