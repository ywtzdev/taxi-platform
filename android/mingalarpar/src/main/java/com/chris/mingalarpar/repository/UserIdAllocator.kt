package com.chris.mingalarpar.repository


/**
 * Formatting/allocation policy retained for regression tests. Production allocation is
 * server-only; a client must never reserve IDs by writing SystemCounters.
 */
object UserIdAllocator {
    @Deprecated("User IDs are assigned atomically by ACCOUNT_ADMIN_CREATE or registration approval")
    suspend fun nextUserId(): String =
        error("User ID ကို Server က အကောင့်ဖန်တီးချိန်တွင် သတ်မှတ်ပေးမည်။")

    internal fun formatUserId(candidate: Int): String {
        require(candidate in 1..9_999)
        return candidate.toString().padStart(4, '0')
    }
}

internal interface UserIdAllocationStore {
    suspend fun reservedIds(): Set<String>
    suspend fun usedIds(): Set<String>
    /** False means an actual 409 reservation collision. All other errors throw. */
    suspend fun reserve(userId: String): Boolean
    suspend fun userExists(userId: String): Boolean
}

internal suspend fun allocateUserId(store: UserIdAllocationStore): String {
    val reserved = store.reservedIds()
    val used = store.usedIds()
    for (candidate in 1..9_999) {
        val formatted = UserIdAllocator.formatUserId(candidate)
        if (formatted in reserved || formatted in used) continue
        if (!store.reserve(formatted)) continue
        // Covers a legacy writer that created a user after our initial scan.
        // Keep this reservation even if the user already exists.
        if (store.userExists(formatted)) continue
        return formatted
    }
    error("0001 မှ 9999 အတွင်း အသုံးပြုနိုင်သော User ID မရှိတော့ပါ။")
}
