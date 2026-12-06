package com.christayza.pickuptaxi.utils
import org.junit.Assert.*
import org.junit.Test
import com.taxi.core.utils.CustomerTrackingPresentation
import com.taxi.core.brand.Brand
import com.christayza.pickuptaxi.brand.CallMeBrandConfig
import org.junit.Before
class CustomerRecoverySafetyTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(CallMeBrandConfig)
    }

 @Test fun customerOwnershipNeverUsesAnEmptyIdentity() {
  assertFalse(CustomerOrderSafetyPolicy.ownsPortal("", true, "", false))
  assertFalse(CustomerOrderSafetyPolicy.ownsPortal("CID1", true, "CID2", false))
  assertFalse(CustomerOrderSafetyPolicy.ownsPortal("CID1", true, "CID1", true))
  assertTrue(CustomerOrderSafetyPolicy.ownsPortal("CID1", true, "CID1", false))
 }
 @Test fun immutableCreatorOverridesReusedPhone() {
  assertFalse(CustomerOrderSafetyPolicy.ownsCreator("CID1", "09", "CID2", "09", false))
  assertFalse(CustomerOrderSafetyPolicy.ownsCreator("", "", "", "", false))
  assertTrue(CustomerOrderSafetyPolicy.ownsCreator("CID1", "09", "CID1", "old", false))
 }
 @Test fun cancellationOnlyBeforeAcceptance() {
  for (arrived in listOf(false,true)) for (departed in listOf(false,true))
   assertFalse(CustomerTrackingPresentation.canCancel(true, arrived, departed))
  assertTrue(CustomerTrackingPresentation.canCancel(false,false,false))
  assertFalse(CustomerOrderSafetyPolicy.searching("pending", "", "D1", false, false))
  assertFalse(CustomerOrderSafetyPolicy.searching("in_progress", "", "", false, false))
 }
}
