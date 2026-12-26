package com.tailrace.app.domain.model

enum class HashAlgorithm(val label: String, val hexLength: Int, val isSecure: Boolean) {
    SHA256("SHA-256", 64, true),
    SHA512("SHA-512", 128, true),
    SHA1("SHA-1", 40, false),
    MD5("MD5", 32, false),
    CRC32("CRC32", 8, false),
    BLAKE3("BLAKE3", 64, true);

    companion object {
        val Default = SHA256
    }
}

enum class VerifyState { NONE, PENDING, VERIFYING, VERIFIED, MISMATCH }

data class HashCheck(
    val algorithm: HashAlgorithm = HashAlgorithm.Default,
    val expected: String? = null,
    val auto: Boolean = true,
    val state: VerifyState = VerifyState.NONE,
    val computed: String? = null,
)
