package com.stavemusic.player.network

sealed interface NetworkResult<out T> {

    data class Success<out T>(
        val data: T
    ) : NetworkResult<T>

    data class Error(
        val message: String,
        val code: Int? = null,
        val throwable: Throwable? = null
    ) : NetworkResult<Nothing>

    data object Loading : NetworkResult<Nothing>

    fun getOrNull(): T? = when (this) {
        is Success -> this.data
        else -> null
    }

    fun onSuccess(action: (T) -> Unit): NetworkResult<T> {
        if (this is Success) action(this.data)
        return this
    }

    fun onError(action: (Error) -> Unit): NetworkResult<T> {
        if (this is Error) action(this)
        return this
    }

    fun <R> map(transform: (T) -> R): NetworkResult<R> = when (this) {
        is Success -> Success(transform(this.data))
        is Error -> Error(this.message, this.code, this.throwable)
        is Loading -> Loading
    }

    fun <R> flatMap(transform: (T) -> NetworkResult<R>): NetworkResult<R> = when (this) {
        is Success -> transform(this.data)
        is Error -> Error(this.message, this.code, this.throwable)
        is Loading -> Loading
    }
}

fun <T> NetworkResult<T>.getOrThrow(): T = when (this) {
    is NetworkResult.Success -> this.data
    is NetworkResult.Error -> throw IllegalArgumentException("NetworkResult.Error: ${this.message}")
    is NetworkResult.Loading -> throw IllegalStateException("NetworkResult.Loading non è un risultato terminale")
}