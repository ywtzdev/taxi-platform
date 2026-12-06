package com.chris.mingalarpar.utils

/** Narrow, readback-verified profile editing. Existing two writes are NOT claimed to be atomic. */
object ProfileSaveWorkflow {
    data class Row(val id: String, val data: Map<String, Any?>)
    data class Draft(val phone: String, val name: String, val licenseNo: String, val carType: String,
        val carNo: String, val township: String, val hasCng: Boolean, val picture: String, val vehicle: String)
    interface Store {
        suspend fun accounts(phone: String): List<Row>
        suspend fun profiles(phone: String): List<Row>
        fun newProfileId(): String
        suspend fun writeProfile(id: String, new: Boolean, data: Map<String, Any>)
        suspend fun writeAccount(id: String, data: Map<String, Any>)
        suspend fun readProfile(id: String): Row
        suspend fun readAccount(id: String): Row
    }
    suspend fun save(store: Store, draft: Draft, vehicleRequired: Boolean, serverOwnsVehicleClass: Boolean = false) {
        val vehicle = if (vehicleRequired) VehicleChoicePolicy.normalize(draft.vehicle)
            ?: error("EV, Fielder သို့မဟုတ် Other ကို မဖြစ်မနေရွေးပါ။") else draft.vehicle
        require(draft.phone.isNotBlank()) { "ACCOUNT_IDENTITY_MISSING" }
        val accounts = store.accounts(draft.phone)
        require(accounts.size == 1) { "ACCOUNT_IDENTITY_AMBIGUOUS" }
        val account = accounts.single()
        require(account.id.isNotBlank() && account.data["phone"] == draft.phone) { "ACCOUNT_IDENTITY_MISMATCH" }
        if (vehicleRequired) require(account.data["role"]?.toString()?.equals("Driver", ignoreCase = true) == true) { "DRIVER_CLASS_FLOW_REQUIRED" }
        val profiles = store.profiles(draft.phone)
        require(profiles.size <= 1) { "PROFILE_IDENTITY_AMBIGUOUS" }
        profiles.singleOrNull()?.let { require(it.id.isNotBlank() && it.data["phone"] == draft.phone) { "PROFILE_IDENTITY_MISMATCH" } }
        val profileId = profiles.firstOrNull()?.id ?: store.newProfileId()
        require(profileId.isNotBlank())
        val fields = mutableMapOf<String, Any>("phone" to draft.phone, "name" to draft.name, "licenseNo" to draft.licenseNo,
            "carType" to draft.carType, "carNo" to draft.carNo, "township" to draft.township, "hasCng" to draft.hasCng,
            "profilePicBase64" to draft.picture, "vehicleClass" to vehicle)
        if (serverOwnsVehicleClass) {
            // Never overwrite a newer canonical class with the draft of an ordinary profile save.
            fields.remove("vehicleClass")
            if (profiles.isEmpty()) fields["vehicleClass"] = VehicleChoicePolicy.normalize(account.data["vehicleClass"]?.toString()).orEmpty()
        }
        store.writeProfile(profileId, profiles.isEmpty(), fields)
        val accountFields = mutableMapOf<String, Any>("name" to draft.name)
        if (vehicleRequired && !serverOwnsVehicleClass) accountFields["vehicleClass"] = vehicle
        store.writeAccount(account.id, accountFields)
        // Never report success based only on client state.
        val profileAfter = store.readProfile(profileId)
        val accountAfter = store.readAccount(account.id)
        require(profileAfter.id == profileId && accountAfter.id == account.id &&
            profileAfter.data["phone"] == draft.phone && accountAfter.data["phone"] == draft.phone) { "PROFILE_ACCOUNT_READBACK_IDENTITY_FAILED" }
        require(profileAfter.data["name"] == draft.name && accountAfter.data["name"] == draft.name) { "PROFILE_ACCOUNT_READBACK_NAME_FAILED" }
        if (vehicleRequired && !serverOwnsVehicleClass) require(profileAfter.data["vehicleClass"] == vehicle && accountAfter.data["vehicleClass"] == vehicle) { "PROFILE_ACCOUNT_VEHICLE_READBACK_FAILED" }
    }
}
