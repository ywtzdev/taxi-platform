package com.chris.mingalarpar.core.backend

import java.security.MessageDigest

/** Stable non-secret artifact identities for a retained mutation intent. */
object CommandArtifactIdentity {
    fun orderId(operationKey: String): String = "ord_" + digest(operationKey).take(32)
    fun orderAudioId(operationKey: String): String = "aud_" + digest(operationKey).take(32)

    fun createdAt(operationKey: String): Long = operationKey.split(':').getOrNull(1)?.toLongOrNull()
        ?.takeIf { it > 0L } ?: error("Order retry timestamp is unavailable")

    fun payoutId(endpoint: String, userId: String, requestId: String, contentSha256: String): String {
        require(endpoint.isNotBlank() && userId.isNotBlank() && requestId.isNotBlank())
        require(contentSha256.matches(Regex("[a-f0-9]{64}")))
        // Endpoint, owner and withdrawal isolate IDs even for identical receipt bytes.
        return "pay_" + digest("$endpoint|$userId|$requestId|$contentSha256").take(32)
    }

    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
