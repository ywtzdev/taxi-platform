package com.chris.mingalarpar.feature.chat

/** Pure classification only. Never treats a server error as proof of an empty database. */
object ChatOutcome {
    fun errorText(code: Int?, kind: String): String = when (code) {
        401, 403 -> "ဒီ account ဖြင့် Chat ဖတ်ခွင့်မရပါ။ [HTTP $code]"
        400 -> "Chat query ကို server က လက်မခံပါ။ [HTTP 400]"
        404 -> "Chat collection/document မတွေ့ပါ။ [HTTP 404]"
        429 -> "Chat request များနေပါသည်။ ခဏအကြာ ပြန်စစ်ပါ။ [HTTP 429]"
        in 500..599 -> "Chat server မှ အမှားပြန်လာပါသည်။ [HTTP $code]"
        else -> if (kind == "TIMEOUT") "Chat ဖတ်ချိန်ကျော်သွားပါသည်။ ပြန်စစ်ပါ။ [TIMEOUT]"
            else "Chat ဖတ်မရသေးပါ။ Network / session ကို စစ်ဆေးရန်လိုပါသည်။ [READ_FAILED]"
    }
}
