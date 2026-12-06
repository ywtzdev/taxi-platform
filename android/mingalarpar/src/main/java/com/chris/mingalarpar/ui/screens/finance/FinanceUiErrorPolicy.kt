package com.chris.mingalarpar.ui.screens.finance

internal object FinanceUiErrorPolicy {
    fun userMessage(raw: String?): String {
        val value = raw.orEmpty().trim()
        val technical = value.lowercase()
        val isServerTechnical =
            technical.contains("internal server error") ||
            technical.contains("backend http 5") ||
            technical.contains("http 500") ||
            technical.contains("status 500") ||
            technical.contains("code 500") ||
            technical.contains("appwriteexception") ||
            technical.contains("v39 backend execution failed") ||
            technical.contains("invalid response from v39 backend") ||
            (
                technical.contains("function") &&
                technical.contains("execution") &&
                technical.contains("failed")
            )

        return when {
            isServerTechnical -> com.chris.mingalarpar.utils.AppText.t(
                "Service is temporarily unavailable. Please try again.",
                "ဝန်ဆောင်မှုကို ယာယီအသုံးမပြုနိုင်သေးပါ။ ခဏနေရင် ထပ်ကြိုးစားပါ။"
            )
            value.isBlank() -> com.chris.mingalarpar.utils.AppText.t(
                "This action could not be completed. Please try again.",
                "ဤလုပ်ဆောင်ချက် မအောင်မြင်ပါ။ ထပ်ကြိုးစားပါ။"
            )
            else -> value
        }
    }
}
