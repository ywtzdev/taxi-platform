package com.taxi.core.backend

import com.taxi.core.brand.Brand
import com.taxi.core.session.Session
import org.json.JSONObject

/**
 * Narrow port to the host app's V39BusinessApi.
 *
 * Both apps default `expectedSessionEpoch` to `Session.snapshot()?.epoch` (H6) and skip
 * session-epoch fencing when `attachSession = false`.
 */
interface BackendPort {
    suspend fun call(
        action: String,
        payload: JSONObject = JSONObject(),
        attachSession: Boolean = true,
        expectedSessionEpoch: String? = Session.snapshot()?.epoch,
    ): JSONObject

    fun isConfigured(): Boolean

    suspend fun logout()
}

/** Process-wide delegate to the host app's installed [BackendPort]. */
object Backend {
    suspend fun call(
        action: String,
        payload: JSONObject = JSONObject(),
        attachSession: Boolean = true,
        expectedSessionEpoch: String? = Session.snapshot()?.epoch,
    ): JSONObject = Brand.ports.backend.call(
        action = action,
        payload = payload,
        attachSession = attachSession,
        expectedSessionEpoch = expectedSessionEpoch,
    )

    fun isConfigured(): Boolean = Brand.ports.backend.isConfigured()

    suspend fun logout() = Brand.ports.backend.logout()
}
