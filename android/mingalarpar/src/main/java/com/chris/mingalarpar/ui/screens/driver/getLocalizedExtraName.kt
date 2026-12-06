package com.chris.mingalarpar.ui.screens.driver

fun getLocalizedExtraName(key: String, isEnglish: Boolean): String {
    return if (isEnglish) {
        when (key) {
            "တစ်နေရာဆင်း/ကြို (Drop Off)" -> "Drop Off"
            "ကုန်ပို (Extra Cargo)" -> "Extra Cargo"
            "လူပို (Extra Passenger)" -> "Extra Passenger"
            "ခွေး/ကြောင် (Pet)" -> "Pet"
            "ဂိတ်ကြေး (Toll Gate)" -> "Toll Gate"
            "သန်လျင်/ဒလ", "ကမ်းကူး (River Crossing)" -> "Thanlyin/Dala"
            "ကားကွင်း (Bus Station)" -> "Bus Station"
            "လေဆိပ်ကွင်း (Airport)" -> "Airport"
            "High Demand" -> "High Demand"
            "သုံးပင်ထောက်", "တစ်ပင်ထောက်" -> "Single stop"
            "အသွားအပြန်" -> "Round Trip"
            else -> key
        }
    } else {
        when (key) {
            "တစ်နေရာဆင်း/ကြို (Drop Off)" -> "တစ်နေရာဆင်း/ကြို"
            "ကုန်ပို (Extra Cargo)" -> "ကုန်ပို"
            "လူပို (Extra Passenger)" -> "လူပို"
            "ခွေး/ကြောင် (Pet)" -> "ခွေး/ကြောင်"
            "ဂိတ်ကြေး (Toll Gate)" -> "ဂိတ်ကြေး"
            "သန်လျင်/ဒလ", "ကမ်းကူး (River Crossing)" -> "သန်လျင်/ဒလ"
            "ကားကွင်း (Bus Station)" -> "ကားကွင်း"
            "လေဆိပ်ကွင်း (Airport)" -> "လေဆိပ်ကွင်း"
            "High Demand" -> "High Demand"
            "သုံးပင်ထောက်", "တစ်ပင်ထောက်" -> "တစ်ပင်ထောက်"
            "အသွားအပြန်" -> "အသွားအပြန်"
            else -> key
        }
    }
}
