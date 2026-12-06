package com.chris.mingalarpar.utils

import org.junit.Assert.*
import org.junit.Test
import com.taxi.core.utils.CustomerNotificationScope

class MingalarCustomerPortNotificationScopeV1302Test {
    @Test fun acceptedPushRequiresExactCustomerPhoneSlot() {
        assertTrue(CustomerNotificationScope.remoteRelevant("ACCEPT_NOTI_V4|o|d|n|t|091", "other", "091", "uid"))
        assertFalse(CustomerNotificationScope.remoteRelevant("ACCEPT_NOTI_V4|o|d|n|t|092", "091", "091", "uid"))
        assertFalse(CustomerNotificationScope.remoteRelevant("CANCEL_NOTI|o", "091", "091", "uid"))
    }
    @Test fun lifecycleEventRequiresCurrentOwnerAndOwnOrder() {
        assertTrue(CustomerNotificationScope.localRelevant("ORDER_ACCEPTED", "", "091", "091", "091", "o"))
        assertFalse(CustomerNotificationScope.localRelevant("ORDER_ACCEPTED", "", "091", "092", "091", "o"))
        assertFalse(CustomerNotificationScope.localRelevant("ORDER_ACCEPTED", "", "092", "091", "091", "o"))
        assertTrue(CustomerNotificationScope.localRelevant("ORDER_ACCEPTED", "", "091", "", "091", "o", true))
        assertFalse(CustomerNotificationScope.localRelevant("ORDER_ACCEPTED", "", "091", "", "091", "o"))
    }
    @Test fun customerChatScopeExcludesGlobalStaffAndEmptyChannels() {
        assertTrue(CustomerNotificationScope.localRelevant("CHAT_MESSAGE", "support_chats", "091", "", "091", "091"))
        assertFalse(CustomerNotificationScope.localRelevant("CHAT_MESSAGE", "admin_group_chat", "091", "", "091", "global"))
        assertFalse(CustomerNotificationScope.localRelevant("CHAT_MESSAGE", "private_messages", "091", "", "091", ""))
    }
}
