package com.chris.mingalarpar.core.orders
import org.junit.Assert.assertEquals
import org.junit.Test
class CustomerOfferWindowTest {
    @Test fun clockSkewCannotShortenTheAcceptanceWindow() {
        val serverNow=1000L;val localNow=50000L
        val accept=CustomerOfferWindow.localDeadline(4000L,serverNow,localNow)
        val expiry=CustomerOfferWindow.localDeadline(14000L,serverNow,localNow)
        assertEquals(53000L,accept);assertEquals(10000L,expiry-accept)
    }
    @Test fun elapsedServerDeadlineStaysExpired() {
        assertEquals(50000L,CustomerOfferWindow.localDeadline(900L,1000L,50000L))
    }
}
