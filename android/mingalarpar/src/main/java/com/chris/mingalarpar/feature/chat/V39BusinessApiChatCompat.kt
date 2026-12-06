package com.chris.mingalarpar.feature.chat

import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.chris.mingalarpar.utils.SessionEventGate
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/**
 *
 * Call Me's newer chat reader passes expectedSessionEpoch into V39BusinessApi.call.
 * Mingalar's stable/auth-locked V39BusinessApi intentionally remains unchanged.
 * This chat-package extension supplies only that newer overload and delegates to the
 * existing protected 3-argument member after rejecting stale chat-session work.
 */
private fun requireCurrentChatEpoch(expectedSessionEpoch: String?) {
    if (!expectedSessionEpoch.isNullOrBlank() && !SessionEventGate.isCurrent(expectedSessionEpoch)) {
        throw CancellationException("Chat session changed")
    }
}

suspend fun V39BusinessApi.call(
    action: String,
    payload: JSONObject = JSONObject(),
    attachSession: Boolean = true,
    expectedSessionEpoch: String? = null
): JSONObject {
    requireCurrentChatEpoch(expectedSessionEpoch)
    val result = this.call(action = action, payload = payload, attachSession = attachSession)
    requireCurrentChatEpoch(expectedSessionEpoch)
    return result
}
