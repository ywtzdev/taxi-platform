package com.chris.mingalarpar.repository

import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.taxi.core.models.DriverProfile
import com.chris.mingalarpar.utils.VehicleChoicePolicy
import org.json.JSONObject

object ProfileVehicleRepository {
    data class VehicleState(val locked: Boolean, val vehicleClass: String, val conflict: Boolean,
        val promptRequired: Boolean = false, val editable: Boolean = true)
    private fun parseState(json: JSONObject) = VehicleState(
        locked = json.optBoolean("locked", false),
        vehicleClass = VehicleChoicePolicy.normalize(json.optString("vehicleClass")) ?: "",
        conflict = json.optBoolean("conflict", false),
        promptRequired = json.optBoolean("promptRequired", false),
        editable = json.optBoolean("editable", true)
    )
    suspend fun vehicleState(): VehicleState = parseState(V39BusinessApi.call("PROFILE_VEHICLE_CLASS_STATE"))

    // Used by the dedicated all-account completion screen. This never creates/edits DriverProfile.
    suspend fun setVehicleClassOnce(value: String): VehicleState {
        val chosen = VehicleChoicePolicy.normalize(value)
            ?: error("EV, Fielder သို့မဟုတ် Others ကို မဖြစ်မနေရွေးပါ။")
        val state = parseState(
            V39BusinessApi.call(
                "PROFILE_VEHICLE_CLASS_SET_ONCE",
                JSONObject().put("vehicleClass", chosen).put("operationKey", V39BusinessApi.operationKey("vehicle-set-once"))
            )
        )
        require(state.locked && state.vehicleClass == chosen && !state.conflict) {
            "VEHICLE_CLASS_SET_ONCE_READBACK_FAILED"
        }
        return state
    }

    // V140: mutable only through the authenticated canonical class endpoint.
    suspend fun updateVehicleClass(value: String, expectedValue: String): VehicleState {
        val chosen = VehicleChoicePolicy.normalize(value) ?: error("EV / Fielder / Others တစ်ခုရွေးပါ။")
        val owner = com.chris.mingalarpar.utils.SessionEventGate.snapshot() ?: error("SESSION_NOT_READY")
        val response = parseState(V39BusinessApi.call("PROFILE_VEHICLE_CLASS_UPDATE",
            JSONObject().put("vehicleClass", chosen).put("expectedVehicleClass", expectedValue)
                .put("operationKey", V39BusinessApi.operationKey("vehicle-update"))))
        com.chris.mingalarpar.utils.SessionEventGate.requireCurrent(owner.epoch)
        require(response.locked && response.vehicleClass == chosen && !response.conflict && !response.promptRequired) {
            "VEHICLE_CLASS_UPDATE_READBACK_FAILED"
        }
        val after = vehicleState()
        com.chris.mingalarpar.utils.SessionEventGate.requireCurrent(owner.epoch)
        require(after.locked && after.vehicleClass == chosen && !after.conflict && !after.promptRequired) {
            "VEHICLE_CLASS_UPDATE_CHANGED_RELOAD"
        }
        return after
    }

    suspend fun save(profile: DriverProfile, chooseVehicleOnce: Boolean, expectedVehicleClass: String? = null) {
        val owner = com.chris.mingalarpar.utils.SessionEventGate.snapshot() ?: error("SESSION_NOT_READY")
        require(owner.phone == profile.phone.trim()) { "PROFILE_ACCOUNT_IDENTITY_MISMATCH" }
        val current = vehicleState()
        com.chris.mingalarpar.utils.SessionEventGate.requireCurrent(owner.epoch)
        require(!current.conflict && current.editable) { "VEHICLE_CLASS_DATA_NEEDS_REVIEW" }
        val expected = expectedVehicleClass ?: current.vehicleClass
        require(expected == current.vehicleClass) { "VEHICLE_CLASS_STATE_CHANGED_RELOAD" }
        val chosen = VehicleChoicePolicy.normalize(profile.vehicleClass) ?: error("Vehicle class ရွေးပါ။")
        val result = V39BusinessApi.call("PROFILE_SAVE", JSONObject()
            .put("phone", profile.phone).put("name", profile.name).put("licenseNo", profile.licenseNo)
            .put("carType", profile.carType).put("carNo", profile.carNo).put("township", profile.township)
            .put("hasCng", profile.hasCng).put("picture", profile.profilePicBase64)
            .put("vehicleClass", chosen).put("expectedVehicleClass", expected)
            .put("operationKey", V39BusinessApi.operationKey("profile-save")), expectedSessionEpoch = owner.epoch)
        val after = parseState(result.getJSONObject("vehicleState"))
        check(after.vehicleClass == chosen && after.locked && !after.conflict) { "PROFILE_READBACK_FAILED" }
        com.chris.mingalarpar.utils.AppSyncCoordinator.requestFullRefresh("VPS_PROFILE_SAVED", reconnectRealtime = false)
    }
}
