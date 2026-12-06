package com.chris.mingalarpar.ui.screens.customer

/** Pure presentation policy. Never advances a trip based on elapsed time or distance. */
internal object CustomerTripPresentation {
    val steps = listOf("STAFF_REVIEW", "FINDING_DRIVER", "ACCEPTED", "IN_PROGRESS", "COMPLETED")
    fun label(stage: String): String = when (stage) {
        "STAFF_REVIEW" -> "Staff စစ်ဆေးနေသည်"
        "FINDING_DRIVER" -> "ယာဉ်မောင်း ရှာဖွေနေသည်"
        "ASSIGNING" -> "ယာဉ်မောင်း အတည်ပြုနေသည်"
        "ACCEPTED" -> "ယာဉ်မောင်း လက်ခံပြီး"
        "CONTACTING" -> "ယာဉ်မောင်း ဆက်သွယ်နေသည်"
        "ARRIVED" -> "ယာဉ်မောင်း ရောက်ရှိပြီး"
        "IN_PROGRESS" -> "ခရီးစဉ် သွားနေသည်"
        "COMPLETED" -> "ခရီးစဉ် ပြီးဆုံးပြီ"
        "CANCELLED" -> "ခရီးစဉ် ပယ်ဖျက်ထားသည်"
        else -> "အခြေအနေ ပြန်စစ်နေသည်"
    }
    fun step(stage: String): Int = when (stage) {
        "STAFF_REVIEW" -> 0; "FINDING_DRIVER", "ASSIGNING" -> 1
        "ACCEPTED", "CONTACTING", "ARRIVED" -> 2; "IN_PROGRESS" -> 3; "COMPLETED" -> 4
        else -> -1
    }
    fun active(stage: String) = stage !in setOf("COMPLETED", "CANCELLED")
    fun payment(status: String): String = when (status) {
        "PAID_BY_WALLET" -> "Trip Wallet ဖြင့် ပေးချေပြီး"
        "CASH_DUE_OR_COLLECTED" -> "Cash — ယာဉ်မောင်းနှင့် ငွေရှင်းရန် / ငွေရှင်းပြီးမှုကို အတည်ပြုရန်"
        "PAYMENT_REVIEW_REQUIRED" -> "ငွေပေးချေမှု မှတ်တမ်းကို Staff နှင့် ပြန်စစ်ရန်"
        else -> "ခရီးစဉ်အပြီး ငွေရှင်းမည်"
    }
}
