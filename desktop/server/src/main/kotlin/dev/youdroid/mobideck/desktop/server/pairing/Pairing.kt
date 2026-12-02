// Pairing (SERVER-CORE, phase 1): 6-digit codes (CSPRNG, zero-padded), single use, rotated after
// 5 failed attempts (TOO_MANY_ATTEMPTS); 32-byte base64url tokens of which only the SHA-256 (hex) is
// stored; constant-time comparisons. Reference: desktop-companion/src/pairing.ts, rate-limit.ts.
// The QR pairing link is built with :shared:protocol `buildPairingUri`.
package dev.youdroid.mobideck.desktop.server.pairing
