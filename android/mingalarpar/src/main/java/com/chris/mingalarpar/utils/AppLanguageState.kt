package com.chris.mingalarpar.utils

import android.content.Context
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf

object AppLanguageState {
    private const val PREFS = "CallMeTaxiPrefs"
    private const val KEY = "IS_ENGLISH_MODE"
    private val _isEnglish = mutableStateOf(false)
    val isEnglish: State<Boolean> get() = _isEnglish

    fun initialize(context: Context) {
        _isEnglish.value = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY, false)
    }

    fun setEnglish(context: Context, enabled: Boolean) {
        _isEnglish.value = enabled
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY, enabled).apply()
    }
}
