package dev.youdroid.mobideck.desktop.server.pairing

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import okio.ByteString.Companion.encodeUtf8

// Pairing primitives. Reference: desktop-companion/src/pairing.ts.

const val CODE_LENGTH = 6
const val MAX_FAILED_ATTEMPTS = 5
const val TOKEN_BYTES = 32

private val secureRandom = SecureRandom()
private const val CODE_SPACE = 1_000_000 // 10^CODE_LENGTH

/** A uniformly random 6-digit code from a CSPRNG, zero-padded so `004213` keeps six digits. */
fun generatePairingCode(random: SecureRandom = secureRandom): String =
    random.nextInt(CODE_SPACE).toString().padStart(CODE_LENGTH, '0')

/** 32 random bytes as unpadded base64url (43 chars). */
fun generateToken(random: SecureRandom = secureRandom): String {
    val bytes = ByteArray(TOKEN_BYTES).also(random::nextBytes)
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}

/** SHA-256 of the token's UTF-8 bytes, lowercase hex: the only form a token is ever stored in. */
fun hashToken(token: String): String = token.encodeUtf8().sha256().hex()

/** Constant-time comparison of equal-length strings; a length mismatch is not secret. */
fun safeEqual(a: String, b: String): Boolean {
    val ba = a.encodeToByteArray()
    val bb = b.encodeToByteArray()
    return ba.size == bb.size && MessageDigest.isEqual(ba, bb)
}

fun verifyToken(token: String, tokenHash: String): Boolean = safeEqual(hashToken(token), tokenHash)
