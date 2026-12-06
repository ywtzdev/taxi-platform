package com.chris.mingalarpar.utils

/**
 * ဤ Sealed Class သည် Network (Firebase) မှ Data များကို
 * လုံခြုံစိတ်ချစွာ ဆွဲယူရန်နှင့် Error များကို စနစ်တကျ Handle လုပ်ရန်ဖြစ်သည်။
 */
sealed class ResultState<out T> {
    // Data ဆွဲယူနေဆဲ အခြေအနေ
    object Loading : ResultState<Nothing>()

    // Data အောင်မြင်စွာ ရရှိသွားသော အခြေအနေ
    data class Success<T>(val data: T) : ResultState<T>()

    // Error တက်သွားသော အခြေအနေ (Network မကောင်းခြင်း၊ Permission မရှိခြင်း စသည်)
    data class Error(val message: String, val exception: Exception? = null) : ResultState<Nothing>()
}