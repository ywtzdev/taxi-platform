package com.chris.mingalarpar.utils
import org.junit.Assert.*
import org.junit.Test
class PrivateOrderNotificationPolicyTest {
 @Test fun cancelledOrdersAreSilent() { for(s in listOf("cancelled","canceled","deleted","expired","rejected","frozen")) {
  assertFalse(PrivateOrderNotificationPolicy.allow(s,false,"text","driver","driver","creator","customer"))
  assertFalse(PrivateOrderNotificationPolicy.allow(s,false,"customer_contact_required_warning","driver","driver","creator","customer"))
 } }
 @Test fun creatorNeverGetsDriverContactWarning() {
  assertTrue(PrivateOrderNotificationPolicy.allow("accepted",false,"customer_contact_required_warning","driver","driver","creator","customer"))
  assertFalse(PrivateOrderNotificationPolicy.allow("accepted",false,"customer_contact_required_warning","creator","driver","creator","customer"))
  assertFalse(PrivateOrderNotificationPolicy.allow("accepted",false,"customer_contact_required_warning","customer","driver","creator","customer"))
 }
 @Test fun completedReceiptAndAudioRemain() { assertTrue(PrivateOrderNotificationPolicy.allow("completed",false,"trip_completed","creator","driver","creator","customer")) }
 @Test fun existingContactingAudienceIsPreserved() {
  assertTrue(PrivateOrderNotificationPolicy.allow("accepted",false,"customer_contacting","creator","driver","creator","customer"))
  assertFalse(PrivateOrderNotificationPolicy.allow("accepted",false,"customer_contacting","driver","driver","creator","customer"))
 }
 @Test fun tenantPrefixedAndTransferPhonesMatchParticipants() {
  assertEquals("09111", PrivateOrderNotificationPolicy.stripTenant("callme:09111"))
  assertEquals("09222", PrivateOrderNotificationPolicy.stripTenant("mingalarpar:09222"))
  assertTrue(
   PrivateOrderNotificationPolicy.allow(
    status = "accepted",
    frozen = false,
    type = "text",
    phone = "09111",
    driverPhone = "mingalarpar:09222",
    creatorPhone = "callme:09111",
    customerPhone = "09333",
    transferCreatorPhone = "09111",
    transferDriverPhone = "09222"
   )
  )
  assertTrue(
   PrivateOrderNotificationPolicy.allow(
    status = "accepted",
    frozen = false,
    type = "chat_bell",
    phone = "09222",
    driverPhone = "mingalarpar:09222",
    creatorPhone = "callme:09111",
    customerPhone = "09333",
    transferCreatorPhone = "09111",
    transferDriverPhone = "09222"
   )
  )
 }
 @Test fun staffAllowedForAdminConnectRequestAndActiveOrdersOnly() {
  assertTrue(
   PrivateOrderNotificationPolicy.allow(
    status = "accepted",
    frozen = false,
    type = "admin_connect_request",
    phone = "09999",
    driverPhone = "09222",
    creatorPhone = "09111",
    customerPhone = "09333",
    role = "Super Admin"
   )
  )
  assertTrue(
   PrivateOrderNotificationPolicy.allow(
    status = "in_progress",
    frozen = false,
    type = "text",
    phone = "09999",
    driverPhone = "09222",
    creatorPhone = "09111",
    customerPhone = "09333",
    role = "Monitor"
   )
  )
  assertFalse(
   PrivateOrderNotificationPolicy.allow(
    status = "completed",
    frozen = false,
    type = "text",
    phone = "09999",
    driverPhone = "09222",
    creatorPhone = "09111",
    customerPhone = "09333",
    role = "Admin"
   )
  )
  assertFalse(
   PrivateOrderNotificationPolicy.allow(
    status = "cancelled",
    frozen = false,
    type = "admin_connect_request",
    phone = "09999",
    driverPhone = "09222",
    creatorPhone = "09111",
    customerPhone = "09333",
    role = "Admin"
   )
  )
  assertFalse(
   PrivateOrderNotificationPolicy.allow(
    status = "accepted",
    frozen = false,
    type = "admin_connect_request",
    phone = "09888",
    driverPhone = "09222",
    creatorPhone = "09111",
    customerPhone = "09333",
    role = "Driver"
   )
  )
 }
}
