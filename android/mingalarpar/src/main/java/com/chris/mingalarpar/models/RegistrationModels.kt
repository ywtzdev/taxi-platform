package com.chris.mingalarpar.models

import androidx.annotation.Keep

@Keep
data class RegistrationInput(
    val name: String,
    val phone: String,
    val passcode: String,
    val licenseNo: String,
    val carType: String,
    val carNo: String,
    val township: String,
    val hasCng: Boolean,
    val requestedRole: String = "Driver",
    val vehicleClass: String = ""
)

@Keep
data class RegistrationRequest(
    val id: String,
    val phone: String,
    val passcode: String,
    val name: String,
    val licenseNo: String,
    val carType: String,
    val carNo: String,
    val township: String,
    val hasCng: Boolean,
    val status: String,
    val selectedRole: String,
    val initialWallet: Int,
    val userId: String,
    val requestedAt: Long,
    val reviewedAt: Long,
    val reviewedBy: String,
    val declineReason: String,
    val fcmToken: String = "",
    val vehicleClass: String = ""
)

@Keep
data class RegistrationApprovalResult(
    val phone: String,
    val userId: String,
    val role: String,
    val initialWallet: Int
)
