package com.christayza.pickuptaxi.feature.ridelocation

import org.junit.Assert.*
import org.junit.Test

class CustomerPickupMarkerPolicyTest {
    @Test fun acceptedCustomerIsEligibleRegardlessOfAnotherMeter(){
        assertTrue(CustomerPickupMarkerPolicy.eligible(true,false,false,false,"accepted","091","091"))
        assertTrue(CustomerPickupMarkerPolicy.eligible(true,false,false,false,"arrived","091"," 091 "))
    }
    @Test fun anotherDriverAndNormalOrdersAreExcluded(){
        assertFalse(CustomerPickupMarkerPolicy.eligible(true,false,false,false,"accepted","091","092"))
        assertFalse(CustomerPickupMarkerPolicy.eligible(false,false,false,false,"accepted","091","091"))
        assertFalse(CustomerPickupMarkerPolicy.eligible(true,true,false,false,"accepted","091","091"))
    }
    @Test fun completionCancelAndDepartureHideTheCustomer(){
        for(status in listOf("completed","cancelled","in_progress","pending"))assertFalse(CustomerPickupMarkerPolicy.eligible(true,false,false,false,status,"091","091"))
        assertFalse(CustomerPickupMarkerPolicy.eligible(true,false,false,true,"accepted","091","091"))
    }
    @Test fun onlyServerConfirmedCoordinatesAreAccepted(){
        assertTrue(CustomerPickupMarkerPolicy.confirmedPoint("SHARING",16.8,96.1,123L))
        assertFalse(CustomerPickupMarkerPolicy.confirmedPoint("UNAVAILABLE",16.8,96.1,123L))
        assertFalse(CustomerPickupMarkerPolicy.confirmedPoint("SHARING",Double.NaN,96.1,123L))
        assertFalse(CustomerPickupMarkerPolicy.confirmedPoint("SHARING",0.0,0.0,123L))
    }
}
