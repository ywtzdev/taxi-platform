package com.chris.mingalarpar.core.backend

import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class BackendRequestPolicyTest {
    private val base = "https://api.kaitykoko.net/v1"
    @Test fun credentialsOnlyReachTheExactHttpsBackendPath() {
        val valid = BackendRequestPolicy.authorize(Request.Builder().url("$base/storage/buckets/b/files/f/view").build(), base, "account", "test-access")
        assertEquals("account", valid.header("x-callme-session"))
        assertNull(valid.header("x-mingalar-staging"))
        for (url in listOf("https://example.org/file", "http://api.kaitykoko.net/staging/v1/file",
            "https://api.kaitykoko.net/console/file", "https://api.kaitykoko.net/staging/v10/file",
            "https://api.kaitykoko.net.evil.test/staging/v1/file", "https://api.kaitykoko.net:444/staging/v1/file")) {
            val request = Request.Builder().url(url).header("x-callme-session", "old").header("x-mingalar-staging", "old")
                .header("Cookie", "old").header("Authorization", "old").header("X-Appwrite-Key", "old").build()
            val safe = BackendRequestPolicy.authorize(request, base, "account", "test-access")
            for (name in listOf("x-callme-session", "x-mingalar-staging", "Cookie", "Authorization", "X-Appwrite-Key"))
                assertNull("$url $name", safe.header(name))
        }
    }
    @Test fun explicitLogoutCannotFallBackToAnOldCookieOrHeader() {
        val request = Request.Builder().url("$base/databases/d/collections/c/documents")
            .header("Cookie", "previous-account").header("x-callme-session", "previous-account").build()
        val safe = BackendRequestPolicy.authorize(request, base, "", "test-access")
        assertNull(safe.header("Cookie")); assertNull(safe.header("x-callme-session"))
        assertEquals("explicit", safe.header("x-mingalar-transport"))
    }
    @Test fun normalizedParentPathsCannotCarryCredentialsOutsideApi() {
        assertFalse(BackendRequestPolicy.isBackend("$base/../../../../console/private", base))
        assertFalse(BackendRequestPolicy.isBackend("not a URL", base))
    }
}
