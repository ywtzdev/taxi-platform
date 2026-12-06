package com.christayza.pickuptaxi.ui.screens.customer

import com.christayza.pickuptaxi.core.backend.BackendMedia
import org.junit.Assert.*
import org.junit.Test

class FederatedMediaPolicyTest {
    @Test fun credentialsStayOnOwnPrimaryBackendPrefix() {
        val endpoint = "https://callme.kaitykoko.net/v1"
        assertTrue(BackendMedia.isFederated("$endpoint/federation/media/transfer/bucket/file", endpoint))
        // Retired /testing and /staging prefixes, the other company, look-alike hosts, plain http and
        // other ports must never receive this app's session.
        for (url in listOf("https://callme.kaitykoko.net/testing/v1/federation/media/x/b/f", "https://api.kaitykoko.net/v1/federation/media/x/b/f",
            "https://api.kaitykoko.net/staging/v1/federation/media/x/b/f", "https://callme.kaitykoko.net.evil.invalid/v1/federation/media/x/b/f",
            "http://callme.kaitykoko.net/v1/federation/media/x/b/f", "https://callme.kaitykoko.net:444/v1/federation/media/x/b/f"))
            assertFalse(url, BackendMedia.isFederated(url, endpoint))
    }
}
