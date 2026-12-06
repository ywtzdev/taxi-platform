package com.chris.mingalarpar.ui.screens.customer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
class CustomerTripPresentationTest {
 @Test fun `unknown state does not invent completion`() { assertEquals(-1, CustomerTripPresentation.step("UNKNOWN")); assertTrue(CustomerTripPresentation.active("UNKNOWN")) }
 @Test fun `cancelled is terminal without completed step`() { assertEquals(-1, CustomerTripPresentation.step("CANCELLED")); assertTrue(!CustomerTripPresentation.active("CANCELLED")) }
 @Test fun `arrival and contact remain before trip start`() { assertEquals(2, CustomerTripPresentation.step("ARRIVED")); assertEquals(2, CustomerTripPresentation.step("CONTACTING")); assertEquals(3, CustomerTripPresentation.step("IN_PROGRESS")) }
 @Test fun `only completed reaches final step`() { assertEquals(4, CustomerTripPresentation.step("COMPLETED")); assertTrue(!CustomerTripPresentation.active("COMPLETED")) }
 @Test fun `cash receipt not wallet paid`() { assertTrue(CustomerTripPresentation.payment("CASH_DUE_OR_COLLECTED") != CustomerTripPresentation.payment("PAID_BY_WALLET")) }
 @Test fun `missing ledger is review not paid`() { assertTrue(CustomerTripPresentation.payment("PAYMENT_REVIEW_REQUIRED") != CustomerTripPresentation.payment("PAID_BY_WALLET")) }
}
