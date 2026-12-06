package org.froonn.all_in_one.core.common

import kotlinx.coroutines.CancellationException

sealed interface AppError {
    val message: String

    data class Network(
        override val message: String,
        val cause: Throwable? = null,
    ) : AppError

    data class PermissionDenied(
        override val message: String,
    ) : AppError

    data class NotFound(
        override val message: String,
    ) : AppError

    data class Validation(
        override val message: String,
    ) : AppError

    data class Unexpected(
        override val message: String,
        val cause: Throwable? = null,
    ) : AppError
}

sealed interface AppResult<out T> {
    data class Success<T>(val value: T) : AppResult<T>
    data class Failure(val error: AppError) : AppResult<Nothing>
}

inline fun <T, R> AppResult<T>.map(transform: (T) -> R): AppResult<R> = when (this) {
    is AppResult.Success -> AppResult.Success(transform(value))
    is AppResult.Failure -> this
}

inline fun <T> runCatchingResult(
    errorMapper: (Throwable) -> AppError = { AppError.Unexpected(it.message ?: "Unexpected error", it) },
    block: () -> T,
): AppResult<T> = try {
    AppResult.Success(block())
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (throwable: Throwable) {
    AppResult.Failure(errorMapper(throwable))
}
