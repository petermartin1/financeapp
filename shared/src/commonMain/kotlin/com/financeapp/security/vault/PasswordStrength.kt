package com.financeapp.security.vault

/**
 * Lightweight password policy (not full zxcvbn): a password is acceptable if it is either
 * a passphrase of >= 4 words (each >= 3 chars) or >= 12 characters with some variety, and
 * is neither trivially repetitive nor a well-known common password.
 */
object PasswordStrength {

    data class Result(val acceptable: Boolean, val reason: String?)

    private val COMMON = setOf(
        "password", "password1234", "123456789012", "qwertyuiop12", "letmein12345"
    )

    fun evaluate(password: CharArray): Result {
        val pw = String(password)
        val lower = pw.lowercase()

        if (COMMON.contains(lower)) return Result(false, "This is a commonly used password.")
        if (isRepetitive(pw)) return Result(false, "Too repetitive.")

        // A passphrase needs four *different* words: "abc abc abc abc" is one word (TODO 0.52).
        val words = pw.trim().split(Regex("\\s+")).filter { it.length >= 3 }.map { it.lowercase() }
        if (words.toSet().size >= 4) return Result(true, null)
        if (words.size >= 4) return Result(false, "Use four different words.")

        if (pw.length < 12) return Result(false, "Use at least 12 characters or a 4-word passphrase.")

        val variety = listOf(
            pw.any { it.isLowerCase() },
            pw.any { it.isUpperCase() },
            pw.any { it.isDigit() },
            pw.any { !it.isLetterOrDigit() }
        ).count { it }
        if (variety < 2) return Result(false, "Mix letters with numbers or symbols.")

        return Result(true, null)
    }

    private fun isRepetitive(pw: String): Boolean {
        if (pw.isEmpty()) return true
        if (pw.toSet().size <= 2) return true
        // One short chunk repeated to length, e.g. "abc1abc1abc1" or "abc abc abc abc".
        val compact = pw.lowercase().filterNot { it.isWhitespace() }
        return (1..compact.length / 2).any { unit ->
            compact.length % unit == 0 && compact.chunked(unit).toSet().size == 1
        }
    }
}
