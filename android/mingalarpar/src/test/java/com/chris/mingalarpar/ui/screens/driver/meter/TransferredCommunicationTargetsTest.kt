package com.chris.mingalarpar.ui.screens.driver.meter
import com.taxi.core.models.RideOrder
import com.taxi.core.models.UserAccount
import org.junit.Assert.*
import org.junit.Test
import com.taxi.core.brand.Brand
import com.chris.mingalarpar.brand.MingalarparBrandConfig
import org.junit.Before
class TransferredCommunicationTargetsTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(MingalarparBrandConfig)
    }

 @Test fun creatorGetsTransferChatAndCleanDriverPhone(){
  val account=UserAccount(userId="0000",phone="099000001")
  val order=RideOrder(id="qa",status="transferred",createdBy=account.phone,creatorId=account.userId,
    acceptedBy="callme:099000002",acceptedById="callme:0000",transferId="fed",transferDirection="out",transferOrigin="mingalarpar",transferDestination="callme",transferStatus="accepted")
  val targets=buildMapOrderCommunicationTargets(listOf(order),null,account,emptyMap())
  assertEquals(1,targets.size);assertEquals("099000002",targets.single().phone)
  assertEquals(MapCommunicationCounterpart.DRIVER,targets.single().counterpart)
  assertTrue(buildMapOrderCommunicationTargets(listOf(order.copy(creatorId="other",createdBy="099999999")),null,account,emptyMap()).isEmpty())
  assertTrue(buildMapOrderCommunicationTargets(listOf(order.copy(transferStatus="pending",acceptedBy="",acceptedById="")),null,account,emptyMap()).isEmpty())
 }
}
