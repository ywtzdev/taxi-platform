package com.chris.mingalarpar.utils
import org.junit.Test
import org.junit.Assert.*
class CustomerBookingRequirementsTest {
 @Test fun startOnlyRequiresTextOrVoice() { assertFalse(CustomerBookingRequirements.hasDetails(false,"  ",false));assertTrue(CustomerBookingRequirements.hasDetails(false,"Gate 2",false));assertTrue(CustomerBookingRequirements.hasDetails(false,"",true)) }
 @Test fun destinationIsSufficientBookingDetail() { assertTrue(CustomerBookingRequirements.hasDetails(true,"",false)) }
}
