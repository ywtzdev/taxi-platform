package com.taxi.core.core.error

import com.taxi.core.backend.V39BackendException
import io.appwrite.exceptions.AppwriteException
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.TimeoutCancellationException

/** Typed Android-side error boundary. Backend response formats are unchanged. */
/** Server rule codes whose message is written for the user and must be shown unchanged. */
private val USER_MESSAGE_CODES = setOf(
    "PHONE_PERMANENTLY_BANNED",
    "PHONE_ALREADY_REGISTERED",
    "DRIVER_HAS_ACTIVE_ORDER"
)

sealed interface AppFailure {
    val userMessage: String
    val retryable: Boolean

    data class Network(
        override val userMessage: String = "Network ချိတ်ဆက်မှုမရှိပါ။ Internet ကိုစစ်ပြီး ထပ်လုပ်ပါ။"
    ) : AppFailure { override val retryable: Boolean = true }

    data class Timeout(
        override val userMessage: String = "Server တုံ့ပြန်ချိန်ကြာနေပါသည်။ ခဏနောက် ထပ်လုပ်ပါ။"
    ) : AppFailure { override val retryable: Boolean = true }

    data class Unauthorized(
        override val userMessage: String = "Session သက်တမ်းကုန်သွားပါသည်။ ပြန်လည် Login ဝင်ပါ။"
    ) : AppFailure { override val retryable: Boolean = false }

    data class Forbidden(
        override val userMessage: String = "ဤလုပ်ဆောင်ချက်အတွက် ခွင့်ပြုချက်မရှိပါ။"
    ) : AppFailure { override val retryable: Boolean = false }

    data class NotFound(
        override val userMessage: String = "လိုအပ်သောအချက်အလက် ရှာမတွေ့ပါ။ Refresh လုပ်ပြီး ထပ်စမ်းပါ။"
    ) : AppFailure { override val retryable: Boolean = false }

    data class Conflict(
        override val userMessage: String = "အချက်အလက်ပြောင်းလဲသွားပါသည်။ Refresh လုပ်ပြီး ထပ်စမ်းပါ။"
    ) : AppFailure { override val retryable: Boolean = false }

    data class Validation(
        override val userMessage: String
    ) : AppFailure { override val retryable: Boolean = false }

    data class Server(
        override val userMessage: String = "Server အမှားဖြစ်နေပါသည်။ ခဏနောက် ထပ်လုပ်ပါ။"
    ) : AppFailure { override val retryable: Boolean = true }

    data class Unknown(
        override val userMessage: String = "လုပ်ဆောင်မှု မအောင်မြင်ပါ။ ထပ်စမ်းပါ။"
    ) : AppFailure { override val retryable: Boolean = false }
}

fun Throwable.toAppFailure(fallbackMessage: String = "လုပ်ဆောင်မှု မအောင်မြင်ပါ။ ထပ်စမ်းပါ။"): AppFailure {
    if (this is TimeoutCancellationException || this is SocketTimeoutException) {
        return AppFailure.Timeout()
    }
    if (this is IOException) return AppFailure.Network()

    val raw = message.orEmpty().trim()
    val normalized = raw.lowercase()
    val serverCode = (this as? AppwriteException)?.type ?: (this as? V39BackendException)?.code
    if (serverCode in USER_MESSAGE_CODES && raw.isNotBlank()) return AppFailure.Validation(raw)

    return when {
        this is IllegalArgumentException -> AppFailure.Validation(raw.ifBlank { fallbackMessage })
        normalized.contains("timeout") || normalized.contains("timed out") -> AppFailure.Timeout()
        normalized.contains("network") || normalized.contains("unable to resolve host") ||
            normalized.contains("connection") || normalized.contains("socket") -> AppFailure.Network()
        normalized.contains("401") || normalized.contains("unauthorized") ||
            normalized.contains("session") && normalized.contains("expired") -> AppFailure.Unauthorized()
        normalized.contains("403") || normalized.contains("forbidden") ||
            normalized.contains("permission") -> AppFailure.Forbidden()
        normalized.contains("404") || normalized.contains("not found") -> AppFailure.NotFound()
        normalized.contains("409") || normalized.contains("already exists") ||
            normalized.contains("duplicate") || normalized.contains("conflict") -> AppFailure.Conflict()
        normalized.contains("500") || normalized.contains("502") ||
            normalized.contains("503") || normalized.contains("server") -> AppFailure.Server()
        this is IllegalStateException && raw.isNotBlank() -> AppFailure.Validation(raw)
        else -> AppFailure.Unknown(fallbackMessage)
    }
}

fun Throwable.toUserMessage(fallbackMessage: String): String =
    toAppFailure(fallbackMessage).userMessage
