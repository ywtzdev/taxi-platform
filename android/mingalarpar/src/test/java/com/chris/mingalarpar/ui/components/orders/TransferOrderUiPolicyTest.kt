package com.chris.mingalarpar.ui.components.orders
import com.taxi.core.models.RideOrder
import org.junit.Assert.*
import org.junit.Test
import com.taxi.core.ui.components.orders.TransferOrderUiPolicy
import com.taxi.core.brand.Brand
import com.chris.mingalarpar.brand.MingalarparBrandConfig
import org.junit.Before

class TransferOrderUiPolicyTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(MingalarparBrandConfig)
    }

    private fun outgoing() = RideOrder(id="qa", status="transferred", createdBy="099100001", creatorId="0000", creatorName="Creator",
        acceptedBy="callme:099100002", acceptedById="callme:0000", acceptedByName="Driver", transferId="transfer", transferDirection="out",
        transferOrigin="mingalarpar", transferDestination="callme", transferStatus="accepted")
    @Test fun bothParticipantsKeepTheirCompanyEvenWhenIdsCollide() {
        val order=outgoing()
        assertEquals("Creator (0000) (Mingalarpar)", TransferOrderUiPolicy.participantLabel(order,true))
        assertEquals("Driver (0000) (CallMe)", TransferOrderUiPolicy.participantLabel(order,false))
        val incoming=order.copy(creatorId="mingalarpar:0000", acceptedById="0000", transferDirection="in")
        assertEquals("Driver (0000) (CallMe)", TransferOrderUiPolicy.participantLabel(incoming,false))
    }
    @Test fun nativeOrderNeverGetsACompanySuffix() {
        val order=RideOrder(creatorId="0000",creatorName="Creator",acceptedById="0001",acceptedByName="Driver")
        assertEquals("Creator (0000)",TransferOrderUiPolicy.participantLabel(order,true))
        assertEquals("",TransferOrderUiPolicy.originLabel(order))
    }
    @Test fun existingIdAndCompanyAreNotRepeated() {
        val order=outgoing().copy(creatorName="Creator (0000) (Mingalarpar)")
        assertEquals("Creator (0000) (Mingalarpar)",TransferOrderUiPolicy.participantLabel(order,true))
    }
    @Test fun dialerGetsOnlyThePhoneAndRejectsNonPhoneValues() {
        assertEquals("099100002",TransferOrderUiPolicy.driverPhone(outgoing()))
        assertEquals("+9599100002",TransferOrderUiPolicy.driverPhone(outgoing().copy(transferDriverPhone="+95 991-00002")))
        assertEquals("",TransferOrderUiPolicy.dialPhone("javascript:alert(1)"))
        assertEquals("",TransferOrderUiPolicy.dialPhone("unknown:099100002"))
    }
    @Test fun outgoingAcceptedTransferKeepsCommunicationDespiteTransferredWireStatus() {
        assertTrue(TransferOrderUiPolicy.communicationActive(outgoing()))
        assertTrue(TransferOrderUiPolicy.canOpenChat(outgoing()))
        assertFalse(TransferOrderUiPolicy.chatClosed(outgoing()))
    }
    @Test fun unacceptedAndAcceptingTransfersHaveNoWritableChat() {
        for(state in listOf("pending","transferring","accepting")){
            val order=outgoing().copy(transferStatus=state,acceptedBy="",acceptedById="")
            assertFalse(TransferOrderUiPolicy.communicationActive(order));assertTrue(TransferOrderUiPolicy.chatClosed(order))
        }
    }
    @Test fun completedTransferRetainsReadOnlyChatHistory() {
        val order=outgoing().copy(status="completed",transferStatus="completed")
        assertFalse(TransferOrderUiPolicy.communicationActive(order));assertTrue(TransferOrderUiPolicy.canOpenChat(order));assertTrue(TransferOrderUiPolicy.chatClosed(order))
    }
    @Test fun transferProgressUsesAuthoritativeRemoteStage() {
        val order=outgoing()
        assertEquals("arrived",TransferOrderUiPolicy.phase(order.copy(transferRideStage="arrived")))
        assertEquals("started",TransferOrderUiPolicy.phase(order.copy(transferStatus="in_progress",transferRideStage="started")))
        assertEquals("departed",TransferOrderUiPolicy.phase(order.copy(transferStatus="in_progress",transferRideStage="departed")))
        assertEquals("completed",TransferOrderUiPolicy.phase(order.copy(transferStatus="completed",transferRideStage="departed")))
    }
    @Test fun startShowsDestinationBeforeDistanceThreshold() {
        assertTrue(TransferOrderUiPolicy.hasStarted(RideOrder(status="in_progress",distanceOver100m=false)))
        assertFalse(TransferOrderUiPolicy.hasStarted(RideOrder(status="accepted")))
    }
    @Test fun manualTripDoesNotBecomeAnAppOrderCommunicationTarget() {
        assertFalse(TransferOrderUiPolicy.communicationActive(outgoing().copy(isManualTrip=true)))
    }
}
