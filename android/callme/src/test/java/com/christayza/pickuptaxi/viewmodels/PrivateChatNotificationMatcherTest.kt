package com.christayza.pickuptaxi.viewmodels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateChatNotificationMatcherTest {

    @Test
    fun adminConnectRequestNotifiesOnlyStaff() {
        val orderData = mapOf(
            "createdBy" to "0911111111",
            "acceptedBy" to "0922222222",
            "customerPhone" to "0933333333"
        )
        assertTrue(
            PrivateChatNotificationMatcher.shouldNotify(
                messageType = "admin_connect_request",
                currentPhone = "0999999999",
                currentUserId = "9001",
                isStaff = true,
                orderData = orderData
            )
        )
        assertFalse(
            PrivateChatNotificationMatcher.shouldNotify(
                messageType = "admin_connect_request",
                currentPhone = "0911111111",
                currentUserId = "1001",
                isStaff = false,
                orderData = orderData
            )
        )
    }

    @Test
    fun tenantPrefixedIdentitiesMatchTransferParticipants() {
        assertEquals("0911111111", PrivateChatNotificationMatcher.stripTenant("callme:0911111111"))
        assertEquals("1008", PrivateChatNotificationMatcher.stripTenant("mingalarpar:1008"))
        assertEquals("0922222222", PrivateChatNotificationMatcher.stripTenant("0922222222"))

        val transferOrder = mapOf(
            "createdBy" to "mingalarpar:0911111111",
            "creatorId" to "mingalarpar:1008",
            "acceptedBy" to "0922222222",
            "acceptedById" to "2004",
            "transferCreatorPhone" to "0911111111"
        )
        assertTrue(
            PrivateChatNotificationMatcher.shouldNotify(
                messageType = "text",
                currentPhone = "0911111111",
                currentUserId = "1008",
                isStaff = false,
                orderData = transferOrder
            )
        )
        assertTrue(
            PrivateChatNotificationMatcher.shouldNotify(
                messageType = "customer_contacting",
                currentPhone = "0911111111",
                currentUserId = "",
                isStaff = false,
                orderData = transferOrder
            )
        )
        assertFalse(
            PrivateChatNotificationMatcher.shouldNotify(
                messageType = "customer_contacting",
                currentPhone = "0922222222",
                currentUserId = "2004",
                isStaff = false,
                orderData = transferOrder
            )
        )
    }
}
