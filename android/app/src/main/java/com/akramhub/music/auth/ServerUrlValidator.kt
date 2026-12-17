package com.akramhub.music.auth

import java.net.URI
import java.net.URISyntaxException

sealed interface UrlValidationResult {
    data class Valid(val normalizedUrl: String) : UrlValidationResult

    data class Invalid(val message: String) : UrlValidationResult
}

object ServerUrlValidator {
    private const val TAILNET_SUFFIX = ".ts.net"

    fun validate(rawUrl: String): UrlValidationResult {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return UrlValidationResult.Invalid("Server URL is required")
        }

        val uri = try {
            URI(trimmed)
        } catch (_: URISyntaxException) {
            return UrlValidationResult.Invalid("Enter a valid https://*.ts.net URL")
        }

        val scheme = uri.scheme?.lowercase()
        if (scheme != "https") {
            return UrlValidationResult.Invalid("Server URL must use https://")
        }

        if (!uri.userInfo.isNullOrEmpty() || uri.query != null || uri.fragment != null) {
            return UrlValidationResult.Invalid("Server URL must not contain credentials or query")
        }

        val host = uri.host?.lowercase()
        if (host.isNullOrEmpty() ||
            !host.endsWith(TAILNET_SUFFIX) ||
            host.length <= TAILNET_SUFFIX.length ||
            host.startsWith(".")
        ) {
            return UrlValidationResult.Invalid("Server host must end with .ts.net")
        }

        val rawPath = uri.path.orEmpty()
        if (rawPath.isNotEmpty() && rawPath != "/") {
            return UrlValidationResult.Invalid("Use the base tailnet URL without a path")
        }

        val portPart = if (uri.port != -1 && uri.port != 443) {
            if (uri.port !in 1..65535) {
                return UrlValidationResult.Invalid("Server port is out of range")
            }
            ":${uri.port}"
        } else {
            ""
        }

        return UrlValidationResult.Valid("https://$host$portPart")
    }
}
