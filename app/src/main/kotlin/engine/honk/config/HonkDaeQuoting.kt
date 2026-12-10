// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.honk.config

/**
 * Quoting and sanitization helpers for the honk `.dae` configuration dialect.
 *
 * Per `honk/doc/en/configuration.md`:
 * - Quoted text is literal and must close on the same physical line.
 * - A backslash only keeps the next quote from closing the string.
 * - Control characters (newlines, CR, NUL) are stripped to prevent line-splitting injection.
 * - Group headers and routing targets (`-> target`, `fallback: target`) are unquoted identifiers.
 */
internal object HonkDaeQuoting {
    private val reservedOutboundNames = setOf("direct", "block")
    private val reservedDnsUpstreamNames = setOf("reject", "asis", "accept", "fallback", "default")
    private val whitespaceRegex = Regex("\\s+")
    private val unsafeIdentifierChars = Regex("[{}\\[\\]\"'#,:;()\\\\<>|&`\$]")
    private val lowerSafeIdentifierChars = Regex("[^a-z0-9_-]+")
    private val tailscaleSafeIdentifierChars = Regex("[^A-Za-z0-9_-]+")
    private val durationRegex = Regex("^(\\d+)\\s*(ms|s|m|h)?$", RegexOption.IGNORE_CASE)

    /**
     * Quotes [raw] as a single-line `.dae` string literal (`'...'` or `"..."`).
     *
     * Strips all ASCII control characters (`< 0x20` and `0x7F`). `honk-config` never decodes escapes
     * (a backslash only skips the next byte while finding the closing quote), so values without a
     * `'`, or without a `"`, and not ending in a backslash are quoted byte-exact. Other values cannot be
     * written literally; the fallback escapes them so the literal always terminates, at the cost of
     * the escape backslashes becoming part of the value.
     */
    fun quoteSingle(raw: String): String {
        val singleLine = stripControlChars(raw)
        val endsWithBackslash = singleLine.endsWith('\\')
        if ('\'' !in singleLine && !endsWithBackslash) {
            return "'$singleLine'"
        }
        if ('"' !in singleLine && !endsWithBackslash) {
            return "\"$singleLine\""
        }
        val escaped = buildString(singleLine.length + 8) {
            for (ch in singleLine) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '\'' -> append("\\'")
                    else -> append(ch)
                }
            }
        }
        return "'$escaped'"
    }

    /**
     * Quotes [raw] only when it contains whitespace or `.dae` syntax characters, otherwise returns
     * the sanitized bare token.
     */
    fun quoteIfNeeded(raw: String): String {
        val singleLine = stripControlChars(raw).trim()
        if (singleLine.isEmpty()) return "''"
        val needsQuote = singleLine.any { ch ->
            ch.isWhitespace() ||
                ch == '\'' ||
                ch == '"' ||
                ch == '#' ||
                ch == ':' ||
                ch == '+' ||
                ch == ',' ||
                ch == '(' ||
                ch == ')' ||
                ch == '{' ||
                ch == '}' ||
                ch == '\\'
        } || singleLine.contains("->") || singleLine.contains("&&")
        return if (needsQuote) quoteSingle(singleLine) else singleLine
    }

    /**
     * Validates an `experimental.native_api.secret` bearer token without ever echoing it in errors.
     *
     * Must be non-empty visible ASCII without whitespace, commas, quotes, backslashes, or braces,
     * because `honk-config` rejects `native_api { enabled: true, allow_anonymous_loopback: false }`
     * with an empty secret.
     */
    fun validateApiSecret(secret: String): String {
        if (secret.isEmpty()) {
            throw IllegalArgumentException("apiSecret must not be empty when allow_anonymous_loopback is false")
        }
        if (secret.length > 256) {
            throw IllegalArgumentException("apiSecret exceeds maximum length of 256 bytes")
        }
        val valid = secret.all { ch ->
            ch.code in 0x21..0x7E &&
                ch != ',' &&
                ch != '\'' &&
                ch != '"' &&
                ch != '\\' &&
                ch != '{' &&
                ch != '}' &&
                ch != '#'
        }
        if (!valid) {
            throw IllegalArgumentException("apiSecret contains disallowed characters")
        }
        return secret
    }

    /**
     * Sanitizes a group name for unquoted use in `group { Name { ... } }`, `-> Name`, and
     * `fallback: Name`.
     */
    fun sanitizeGroupName(raw: String, fallback: String = "proxy"): String {
        val cleaned = stripControlChars(raw)
            .replace("->", " ")
            .replace("&&", " ")
            .replace(unsafeIdentifierChars, " ")
            .replace(whitespaceRegex, " ")
            .trim()
        val candidate = if (cleaned.isEmpty() || cleaned.lowercase() in reservedOutboundNames) {
            fallback
        } else {
            cleaned
        }
        return candidate.take(64).trim().ifEmpty { fallback }
    }

    /**
     * Sanitizes a node tag for `node { 'tag': 'uri' }` and `filter: name('tag')`.
     */
    fun sanitizeNodeTag(raw: String, fallback: String): String {
        val cleaned = stripControlChars(raw)
            .replace("->", " ")
            .replace("&&", " ")
            .replace(unsafeIdentifierChars, " ")
            .replace(whitespaceRegex, " ")
            .trim()
        val candidate = if (cleaned.isEmpty() || cleaned.lowercase() in reservedOutboundNames) {
            fallback
        } else {
            cleaned
        }
        return candidate.take(96).trim().ifEmpty { fallback }
    }

    /**
     * Sanitizes a DNS upstream name to lowercase ASCII (`[a-z0-9_-]`) so `dns.routing` actions
     * match declarations predictably.
     */
    fun sanitizeUpstreamName(raw: String, fallback: String): String {
        val cleaned = stripControlChars(raw)
            .trim()
            .lowercase()
            .replace(lowerSafeIdentifierChars, "_")
            .trim('_')
        val candidate = if (cleaned.isEmpty() || cleaned in reservedDnsUpstreamNames) {
            fallback
        } else {
            cleaned
        }
        return candidate.take(48).trim('_').ifEmpty { fallback }
    }

    /**
     * Sanitizes a `tailscale { <name> { ... } }` instance identifier.
     */
    fun sanitizeTailscaleName(raw: String, fallback: String): String {
        val cleaned = stripControlChars(raw)
            .trim()
            .replace(tailscaleSafeIdentifierChars, "-")
            .trim('-')
        val candidate = if (cleaned.isEmpty() || cleaned.lowercase() in reservedOutboundNames) {
            fallback
        } else {
            cleaned
        }
        return candidate.take(48).trim('-').ifEmpty { fallback }
    }

    /**
     * Sanitizes a matcher argument (e.g. domain suffix, CIDR, port, geo category) to a single line
     * free of control characters and closing syntax tokens.
     */
    fun stripControlChars(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            if (ch.code >= 0x20 && ch.code != 0x7F) {
                append(ch)
            }
        }
    }

    /**
     * Parses a sing-box duration string such as `"30s"`, `"3m"`, `"30m"`, `"1h"`, `"500ms"`, or
     * bare integer seconds into whole seconds (rounding sub-second `ms` up to 1s).
     */
    fun parseDurationSeconds(raw: String): Int? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val match = durationRegex.matchEntire(trimmed) ?: return null
        val value = match.groupValues[1].toLongOrNull() ?: return null
        val unit = match.groupValues[2].lowercase()
        val seconds = when (unit) {
            "", "s" -> value
            "m" -> value * 60L
            "h" -> value * 3600L
            "ms" -> if (value == 0L) 0L else (value + 999L) / 1000L
            else -> return null
        }
        return seconds.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }
}
