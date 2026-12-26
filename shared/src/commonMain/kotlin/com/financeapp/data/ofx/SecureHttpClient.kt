package com.financeapp.data.ofx

import io.ktor.client.*

/**
 * Creates a secure HTTP client with certificate pinning support.
 * Platform implementations use OkHttp (JVM) with certificate validation.
 */
expect fun createSecureHttpClient(certificatePins: Map<String, List<String>>): HttpClient

/**
 * Validates that a string contains only safe characters for use in external processes.
 * Prevents command injection attacks.
 */
fun validateSafeString(input: String, fieldName: String, maxLength: Int = 256): Result<String> {
    if (input.length > maxLength) {
        return Result.failure(SecurityException("$fieldName exceeds maximum length of $maxLength"))
    }

    // Allow alphanumeric, common punctuation, but block shell metacharacters
    val dangerousChars = listOf(';', '&', '|', '$', '`', '\\', '"', '\'', '<', '>', '\n', '\r', '\u0000')
    for (char in dangerousChars) {
        if (input.contains(char)) {
            return Result.failure(SecurityException("$fieldName contains invalid character"))
        }
    }

    return Result.success(input)
}

/**
 * Validates a bank user ID. The bank decides which characters it may hold: it is only ever sent
 * XML-escaped in the request body, so just control characters are refused.
 */
fun validateUserId(userId: String): Result<String> {
    if (userId.isBlank()) {
        return Result.failure(SecurityException("User ID cannot be empty"))
    }
    if (userId.length > 128) {
        return Result.failure(SecurityException("User ID exceeds maximum length of 128"))
    }
    if (userId.any { it.isISOControl() }) {
        return Result.failure(SecurityException("User ID contains invalid character"))
    }
    return Result.success(userId)
}

/**
 * Validates a bank password. The bank sets its length and character rules, so only an empty one, an
 * absurdly long one or control characters (which can't be stored) are refused.
 */
fun validatePassword(password: String): Result<String> {
    if (password.isEmpty()) {
        return Result.failure(SecurityException("Password cannot be empty"))
    }
    if (password.length > 256) {
        return Result.failure(SecurityException("Password exceeds maximum length"))
    }
    if (password.any { it.isISOControl() }) {
        return Result.failure(SecurityException("Password contains invalid characters"))
    }
    return Result.success(password)
}

/**
 * Validates bank name.
 */
fun validateBankName(bankName: String): Result<String> {
    if (bankName.isBlank()) {
        return Result.failure(SecurityException("Bank name cannot be empty"))
    }
    return validateSafeString(bankName, "Bank name", 128)
}

class SecurityException(message: String) : Exception(message)
