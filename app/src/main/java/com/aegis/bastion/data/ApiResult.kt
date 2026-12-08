package com.aegis.bastion.data

/** Transport outcome, kept separate from UI state so screens can react precisely. */
sealed interface ApiResult<out T> {

    data class Success<T>(val value: T, val code: Int = 200) : ApiResult<T>

    /** Reached mgmt01, got a non-2xx back. */
    data class HttpError(val code: Int, val reason: String, val body: String? = null) :
        ApiResult<Nothing> {
        val isAuthFailure: Boolean get() = code == 401 || code == 403
    }

    /** Never reached mgmt01: timeout, DNS, Tailscale down, cleartext blocked. */
    data class NetworkError(val reason: String) : ApiResult<Nothing>

    /** The base URL is not a usable HTTP(S) URL. */
    data class ConfigError(val reason: String) : ApiResult<Nothing>

    val errorText: String?
        get() = when (this) {
            is Success -> null
            is HttpError -> if (isAuthFailure) "HTTP $code - check the Bearer token" else "HTTP $code $reason"
            is NetworkError -> reason
            is ConfigError -> reason
        }
}
