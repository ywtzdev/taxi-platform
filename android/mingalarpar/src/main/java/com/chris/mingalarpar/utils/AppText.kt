package com.chris.mingalarpar.utils

object AppText {
    fun t(english: String, myanmar: String): String =
        if (AppLanguageState.isEnglish.value) english else myanmar
}
