package com.taxi.core.ui.screens.staff

import com.taxi.core.models.ActiveDriverLocation

data class DriverAuditStats(
    val validDrivers: List<ActiveDriverLocation>,
    val activeCount: Int,
    val trackingOn: Int,
    val waiting: Int,
    val offline: Int
)

