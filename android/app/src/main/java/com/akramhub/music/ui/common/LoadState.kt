package com.akramhub.music.ui.common

sealed interface LoadState<out T> {
    data object Loading : LoadState<Nothing>

    data object Empty : LoadState<Nothing>

    data class Error(val message: String) : LoadState<Nothing>

    data class Success<T>(val data: T) : LoadState<T>
}

private const val DEFAULT_ERROR_MESSAGE = "Something went wrong. Please try again."

fun Throwable.userMessage(): String = message?.takeIf { it.isNotBlank() } ?: DEFAULT_ERROR_MESSAGE

fun <T> Result<T>.toLoadState(isEmpty: (T) -> Boolean = { false }): LoadState<T> = fold(
    onSuccess = { value ->
        if (isEmpty(value)) LoadState.Empty else LoadState.Success(value)
    },
    onFailure = { error -> LoadState.Error(error.userMessage()) }
)
