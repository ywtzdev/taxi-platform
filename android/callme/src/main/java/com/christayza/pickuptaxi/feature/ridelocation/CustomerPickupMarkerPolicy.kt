package com.christayza.pickuptaxi.feature.ridelocation

internal object CustomerPickupMarkerPolicy {
    fun eligible(customer: Boolean,manual: Boolean,frozen: Boolean,departed: Boolean,status: String,assignedPhone: String,viewerPhone: String): Boolean =
        customer&&!manual&&!frozen&&!departed&&viewerPhone.trim().isNotBlank()&&assignedPhone.trim()==viewerPhone.trim()&&
            status.trim().lowercase() in setOf("accepted","assigned","active","claimed","arrived","waiting")

    // The authenticated server checks fix age/session/assignment. A Driver phone's
    // unrelated wall clock must not hide a server-confirmed fresh Customer point.
    fun confirmedPoint(state: String,lat: Double,lng: Double,fixAt: Long): Boolean =
        state=="SHARING"&&lat.isFinite()&&lng.isFinite()&&lat in -90.0..90.0&&lng in -180.0..180.0&&
            !(lat==0.0&&lng==0.0)&&fixAt>0L
}
