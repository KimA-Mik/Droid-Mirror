package ru.kima.droidmirror.common.util

sealed interface DMResult<out S, out E> {
    data class Success<out S, E>(val data: S) : DMResult<S, E>
    data class Error<S, out E>(val data: E) : DMResult<S, E>

    companion object {
        val UnitSuccess = Success<Unit, Unit>(Unit)
        val UnitError = Error<Unit, Unit>(Unit)
    }
}

inline fun <S, E> DMResult<S, E>.valueOr(alternative: (E) -> S): S {
    return when (this) {
        is DMResult.Error -> alternative(data)
        is DMResult.Success -> data
    }
}
