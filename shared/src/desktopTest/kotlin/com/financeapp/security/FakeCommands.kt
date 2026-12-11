package com.financeapp.security

import java.util.Base64

/** A scripted [CommandRunner]: records every command and answers with [respond]. */
internal class FakeRunner(
    var respond: (command: List<String>, stdin: String?) -> ProcessRunner.Result = { _, _ -> ok("") }
) : CommandRunner {
    val calls = mutableListOf<List<String>>()
    val stdins = mutableListOf<String>()

    override fun run(command: List<String>, timeoutSeconds: Long, mergeStderr: Boolean): ProcessRunner.Result {
        calls += command
        return respond(command, null)
    }

    override fun runWithStdin(command: List<String>, stdinContent: String, timeoutSeconds: Long): ProcessRunner.Result {
        calls += command
        stdins += stdinContent
        return respond(command, stdinContent)
    }

    fun ran(vararg prefix: String) = calls.any { it.take(prefix.size) == prefix.toList() }

    companion object {
        fun ok(stdout: String) = ProcessRunner.Result(0, stdout, "")
        fun fail(code: Int = 1, stderr: String = "") = ProcessRunner.Result(code, "", stderr)

        /** The PowerShell script inside a `-EncodedCommand` invocation. */
        fun powerShellScript(command: List<String>): String? {
            val i = command.indexOf("-EncodedCommand")
            if (i < 0) return null
            return String(Base64.getDecoder().decode(command[i + 1]), Charsets.UTF_16LE)
        }
    }
}

/** An in-memory Secret Service. */
internal class FakeSecretService(var available: Boolean = true) : SecretServiceBackend {
    val secrets = mutableMapOf<String, String>()
    var failStores = false
    override fun isAvailable() = available
    override fun store(attribute: String, label: String, value: String): Boolean {
        if (failStores) return false
        secrets[attribute] = value
        return true
    }
    override fun lookup(attribute: String): String? = secrets[attribute]
    override fun clear(attribute: String): Boolean = secrets.remove(attribute) != null
}
