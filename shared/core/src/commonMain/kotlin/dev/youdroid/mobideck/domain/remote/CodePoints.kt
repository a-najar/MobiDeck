package dev.youdroid.mobideck.domain.remote

/**
 * Multiplatform stand-ins for `String.codePointCount` / `String.offsetByCodePoints` (JVM-only).
 * Same semantics: a valid surrogate pair is one code point, an unpaired surrogate counts as one.
 */
internal fun String.codePointCount(): Int {
    var count = 0
    var i = 0
    while (i < length) {
        i = nextCodePointIndex(i)
        count++
    }
    return count
}

/** The index just past the first [codePoints] code points (clamped to [String.length]). */
internal fun String.offsetByCodePoints(codePoints: Int): Int {
    var i = 0
    var remaining = codePoints
    while (remaining > 0 && i < length) {
        i = nextCodePointIndex(i)
        remaining--
    }
    return i
}

private fun String.nextCodePointIndex(index: Int): Int =
    if (this[index].isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate()) index + 2 else index + 1
