package com.christayza.pickuptaxi.repository

import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object UserIdAllocator {
    private val mutex = Mutex()

    suspend fun nextUserId(): String = mutex.withLock {
        val id = V39BusinessApi.call(action = "RESERVE_LOWEST_USER_ID").optString("userId").trim()
        require(Regex("^\\d{4}$").matches(id)) { "Server User ID format မမှန်ပါ။" }
        id
    }

    suspend fun previewNextUserId(): String = mutex.withLock {
        val id = V39BusinessApi.call(action = "PREVIEW_LOWEST_USER_ID").optString("userId").trim()
        require(Regex("^\\d{4}$").matches(id)) { "Server User ID preview format မမှန်ပါ။" }
        id
    }
}
