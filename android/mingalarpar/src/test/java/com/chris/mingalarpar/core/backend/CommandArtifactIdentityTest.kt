package com.chris.mingalarpar.core.backend

import org.junit.Assert.*
import org.junit.Test

class CommandArtifactIdentityTest {
    private val key = "financial:1794182400000:test-intent"

    @Test fun uncertainOrderRetryReusesDocumentAudioAndTimestamp() {
        assertEquals(CommandArtifactIdentity.orderId(key), CommandArtifactIdentity.orderId(key))
        assertEquals(CommandArtifactIdentity.orderAudioId(key), CommandArtifactIdentity.orderAudioId(key))
        assertEquals(1794182400000L, CommandArtifactIdentity.createdAt(key))
        assertEquals(36, CommandArtifactIdentity.orderId(key).length)
        assertEquals(36, CommandArtifactIdentity.orderAudioId(key).length)
        assertNotEquals(CommandArtifactIdentity.orderId(key), CommandArtifactIdentity.orderId("$key-new"))
    }

    @Test(expected = IllegalStateException::class) fun invalidRetainedTimestampFailsClosed() {
        CommandArtifactIdentity.createdAt("financial:invalid:intent")
    }

    @Test fun payoutReceiptIdIsScopedToEndpointOwnerRequestAndContent() {
        val sha = "a".repeat(64)
        fun id(endpoint: String = "https://example.test/staging/v1", user: String = "1001",
               request: String = "withdrawal-1", hash: String = sha) =
            CommandArtifactIdentity.payoutId(endpoint, user, request, hash)
        assertEquals(id(), id())
        assertEquals(36, id().length)
        assertNotEquals(id(), id(user = "1002"))
        assertNotEquals(id(), id(request = "withdrawal-2"))
        assertNotEquals(id(), id(endpoint = "https://example.test/v1"))
        assertNotEquals(id(), id(hash = "b".repeat(64)))
    }
}
