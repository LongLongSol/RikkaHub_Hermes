package me.rerere.rikkahub.ui.pages.onboarding.v3

import me.rerere.ai.provider.providers.hermes.HermesAuthClient

internal sealed interface UrlValidationResult {
    data object Empty : UrlValidationResult
    data class Valid(val normalizedUrl: String) : UrlValidationResult
    data class Invalid(val message: String) : UrlValidationResult
}

internal object OnboardingValidator {
    private val forbiddenBracketChars = setOf(
        '(', ')', '{', '}', '<', '>',
        '（', '）', '【', '】', '「', '」', '『', '』', '〈', '〉',
    )

    fun validateServerUrl(raw: String): UrlValidationResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return UrlValidationResult.Empty
        }

        if (trimmed.any { it.isWhitespace() || it == '\u3000' }) {
            return UrlValidationResult.Invalid(OnboardingStrings.VALIDATION_URL_WHITESPACE)
        }

        if (trimmed.any { it in forbiddenBracketChars } || hasInvalidSquareBrackets(trimmed)) {
            return UrlValidationResult.Invalid(OnboardingStrings.VALIDATION_URL_BRACKETS)
        }

        val schemeIdx = trimmed.indexOf("://")
        if (schemeIdx < 0) {
            return UrlValidationResult.Invalid(OnboardingStrings.VALIDATION_URL_MISSING_SCHEME)
        }

        val scheme = trimmed.substring(0, schemeIdx).lowercase()
        if (scheme != "http" && scheme != "https") {
            return UrlValidationResult.Invalid(OnboardingStrings.VALIDATION_URL_UNSUPPORTED_SCHEME)
        }

        val normalized = trimmed.trimEnd('/')
        if (!HermesAuthClient.isValidServerUrl(normalized)) {
            return UrlValidationResult.Invalid(OnboardingStrings.VALIDATION_URL_INVALID)
        }

        return UrlValidationResult.Valid(normalized)
    }

    /**
     * 仅允许形如 `http://[::1]:8080` 的合法 IPv6 字面量方括号，其余方括号一律判定为非法括号字符。
     */
    private fun hasInvalidSquareBrackets(url: String): Boolean {
        val openCount = url.count { it == '[' }
        val closeCount = url.count { it == ']' }
        if (openCount == 0 && closeCount == 0) return false
        if (openCount != 1 || closeCount != 1) return true

        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return true
        val hostStart = schemeEnd + 3
        val openIdx = url.indexOf('[')
        val closeIdx = url.indexOf(']')
        if (openIdx != hostStart || closeIdx <= openIdx + 1) return true

        val ipv6Body = url.substring(openIdx + 1, closeIdx)
        if (!ipv6Body.contains(':')) return true

        val nextChar = url.getOrNull(closeIdx + 1)
        return nextChar != null && nextChar != ':' && nextChar != '/'
    }

    fun formatCompactHost(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        return trimmed
            .removePrefix("https://")
            .removePrefix("http://")
            .ifBlank { trimmed }
    }
}
