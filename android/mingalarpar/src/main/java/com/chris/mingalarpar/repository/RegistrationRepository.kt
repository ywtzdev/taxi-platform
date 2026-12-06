package com.chris.mingalarpar.repository

import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.taxi.core.core.concurrency.KeyedSingleFlight
import com.taxi.core.core.error.toUserMessage
import com.taxi.core.core.network.OperationExecutor
import com.taxi.core.core.network.OperationPolicies
import com.chris.mingalarpar.models.RegistrationApprovalResult
import com.chris.mingalarpar.models.RegistrationInput
import com.chris.mingalarpar.models.RegistrationRequest
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.core.backend.V39BusinessApi
import org.json.JSONObject
import com.chris.mingalarpar.utils.hashPasscode
import com.google.firebase.messaging.FirebaseMessaging
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

class RegistrationRepository(
    private val singleFlight: KeyedSingleFlight = KeyedSingleFlight(AppCoroutineScopes.io),
    private val operations: OperationExecutor = OperationExecutor()
) {

    suspend fun submitRegistration(input: RegistrationInput): Result<Unit> =
        singleFlight.run("registration:submit:${input.phone.filter(Char::isDigit)}") {
            operations.execute(OperationPolicies.RegistrationMutation) {
                val requestedRole = input.requestedRole.trim().ifBlank { "Driver" }
                if (requestedRole.equals("Customer", ignoreCase = true)) {
                    val customerName = input.name.trim()
                    val customerPhone = input.phone.trim()
                    val customerPasscode = input.passcode.trim()
                    require(customerName.isNotBlank()) { "Name ဖြည့်ပါ။" }
                    require(Regex("^09\\d{7,9}$").matches(customerPhone)) {
                        "Phone Number သည် 09 ဖြင့်စပြီး ဂဏန်း 9 မှ 11 လုံး ဖြစ်ရပါမည်။"
                    }
                    require(customerPasscode.length in 6..64 && customerPasscode.all(Char::isDigit)) {
                        "Passcode သည် ဂဏန်းများသာဖြစ်ပြီး အနည်းဆုံး 6 လုံး ဖြစ်ရပါမည်။"
                    }
                    V39BusinessApi.call(
                        action = "PUBLIC_CUSTOMER_REGISTER",
                        payload = JSONObject()
                            .put("name", customerName)
                            .put("phone", customerPhone)
                            .put("passcodeProof", hashPasscode(customerPasscode)),
                        attachSession = false
                    )
                    Unit
                } else {
                    submitRegistrationInternal(input).getOrThrow()
                }

            }.userFacing("Registration တင်မှု မအောင်မြင်ပါ။ ထပ်စမ်းပါ။")
        }

    suspend fun approveRegistration(
        request: RegistrationRequest,
        selectedRole: String,
        initialWallet: Int,
        reviewedBy: String
    ): Result<RegistrationApprovalResult> =
        singleFlight.run("registration:approve:${request.id}") {
            operations.execute(OperationPolicies.RegistrationMutation) {
                approveRegistrationInternal(request, selectedRole, initialWallet, reviewedBy).getOrThrow()
            }.userFacing("Registration အတည်ပြုမှု မအောင်မြင်ပါ။ ထပ်စမ်းပါ။")
        }

    suspend fun declineRegistration(
        requestId: String,
        reviewedBy: String,
        reason: String
    ): Result<Unit> = singleFlight.run("registration:decline:$requestId") {
        operations.execute(OperationPolicies.IdempotentMutation) {
            declineRegistrationInternal(requestId, reviewedBy, reason).getOrThrow()
        }.userFacing("Registration ငြင်းပယ်မှု မအောင်မြင်ပါ။ ထပ်စမ်းပါ။")
    }

    private fun <T> Result<T>.userFacing(fallback: String): Result<T> = fold(
        onSuccess = { Result.success(it) },
        onFailure = { error ->
            Result.failure(IllegalStateException(error.toUserMessage(fallback), error))
        }
    )

    private suspend fun submitRegistrationInternal(input: RegistrationInput): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val normalized = validateAndNormalize(input)
                V39BusinessApi.call("PUBLIC_REGISTRATION_SUBMIT", JSONObject()
                    .put("phone", normalized.phone).put("passcodeProof", hashPasscode(normalized.passcode))
                    .put("name", normalized.name).put("requestedRole", normalized.requestedRole)
                    .put("vehicleClass", normalized.vehicleClass).put("licenseNo", normalized.licenseNo)
                    .put("carType", normalized.carType).put("carNo", normalized.carNo)
                    .put("township", normalized.township).put("hasCng", normalized.hasCng)
                    .put("fcmToken", currentFcmToken()), attachSession = false)
                Result.success(Unit)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { Result.failure(error) }
        }

    private suspend fun currentFcmToken(): String {
        repeat(3) { attempt ->
            val token = awaitFcmToken()
            if (token.isNotBlank()) return token
            delay(500L * (attempt + 1))
        }
        return ""
    }

    private suspend fun awaitFcmToken(): String =
        suspendCancellableCoroutine { continuation ->
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                if (!continuation.isActive) return@addOnCompleteListener
                continuation.resume(
                    if (task.isSuccessful) task.result.orEmpty().trim() else ""
                )
            }
        }

    suspend fun getRegistrationStatus(phone: String, passcode: String): String? = withContext(Dispatchers.IO) {
        try {
            val response = V39BusinessApi.call("PUBLIC_REGISTRATION_STATUS", JSONObject()
                .put("phone", phone.trim()).put("passcodeProof", hashPasscode(passcode.trim())), attachSession = false)
            response.optString("status").takeIf { it in setOf("pending", "declined", "approved") }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }

    suspend fun getPendingRegistrations():
        Result<List<RegistrationRequest>> =
        withContext(Dispatchers.IO) {
            try {
                val documents =
                    AppwriteClient.databases.listDocuments(
                        databaseId =
                            AppwriteClient.DATABASE_ID,
                        collectionId =
                            AppwriteClient.COL_REGISTRATIONS,
                        queries = listOf(
                            Query.equal(
                                "status",
                                "pending"
                            ),
                            Query.limit(500)
                        )
                    ).documents

                Result.success(
                    documents
                        .map { document ->
                            mapRequest(
                                id = document.id,
                                data = document.data
                            )
                        }
                        .sortedByDescending {
                            it.requestedAt
                        }
                )
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private suspend fun approveRegistrationInternal(
        request: RegistrationRequest, selectedRole: String, initialWallet: Int, reviewedBy: String
    ): Result<RegistrationApprovalResult> = withContext(Dispatchers.IO) {
        try {
            require(selectedRole in setOf("Driver", "Customer", "Admin", "Monitor")) { "Role မှန်ကန်စွာ ရွေးပါ။" }
            require(initialWallet >= 0) { "Wallet amount မှန်ကန်စွာ ထည့်ပါ။" }
            val result = V39BusinessApi.call("REGISTRATION_REVIEW", JSONObject()
                .put("requestId", request.id).put("decision", "approve").put("selectedRole", selectedRole)
                .put("initialWallet", if (selectedRole == "Driver") initialWallet else 0)
                .put("operationKey", "registration-review:${request.id}:approve"))
            Result.success(RegistrationApprovalResult(request.phone, result.getString("userId"),
                result.optString("role", selectedRole), result.optInt("initialWallet")))
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (error: Exception) { Result.failure(error) }
    }

    private suspend fun declineRegistrationInternal(requestId: String, reviewedBy: String, reason: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                V39BusinessApi.call("REGISTRATION_REVIEW", JSONObject()
                    .put("requestId", requestId).put("decision", "decline").put("reason", reason.trim())
                    .put("operationKey", "registration-review:$requestId:decline"))
                Result.success(Unit)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { Result.failure(error) }
        }

    private fun validateAndNormalize(
        input: RegistrationInput
    ): RegistrationInput {
        val name = input.name.trim()
        val phone = input.phone
            .filter(Char::isDigit)
            .trim()
        val passcode = input.passcode
            .filter(Char::isDigit)
        val licenseNo = input.licenseNo.trim()
        val carType = input.carType.trim()
        val carNo = input.carNo.trim()
        val township = input.township.trim()
        val requestedRole = input.requestedRole.trim().ifBlank { "Driver" }
        val vehicleClass = com.chris.mingalarpar.utils.VehicleChoicePolicy.forRole(requestedRole, input.vehicleClass)
            ?: throw IllegalArgumentException("EV, Fielder သို့မဟုတ် Other ကို မဖြစ်မနေ ရွေးပါ။")

        require(requestedRole in setOf("Driver", "Customer")) {
            "Account Type သည် Driver သို့မဟုတ် Customer ဖြစ်ရပါမည်။"
        }
        require(vehicleClass in setOf("EV", "FIELDER", "OTHERS")) {
            "EV, Fielder သို့မဟုတ် Others ကို ရွေးပါ။"
        }

        require(name.length >= 2) {
            "အမည်ကို မှန်ကန်စွာ ဖြည့်ပါ။"
        }

        require(
            phone.startsWith("09") &&
                phone.length in 9..11
        ) {
            "ဖုန်းနံပါတ်သည် 09 ဖြင့်စပြီး ဂဏန်းမှန်ကန်စွာ ဖြည့်ရပါမည်။"
        }

        require(passcode.length >= 6) {
            "Passcode သည် အနည်းဆုံး ဂဏန်း ၆ လုံး ဖြစ်ရပါမည်။"
        }

        if (requestedRole == "Driver") {
            require(carType.isNotBlank()) { "Car Type ဖြည့်ပါ။" }
            require(carNo.isNotBlank()) { "Car Number ဖြည့်ပါ။" }
            require(township.isNotBlank()) { "Township ဖြည့်ပါ။" }
        }

        return RegistrationInput(
            name = name,
            phone = phone,
            passcode = passcode,
            licenseNo = if (requestedRole == "Driver") licenseNo else "",
            // RegistrationRequest currently keeps these three legacy fields required.
            // Customer UI hides them, but safe placeholders preserve the live schema contract.
            carType = if (requestedRole == "Driver") carType else "Customer",
            carNo = if (requestedRole == "Driver") carNo else "N/A",
            township = if (requestedRole == "Driver") township else "N/A",
            hasCng = requestedRole == "Driver" && input.hasCng,
            requestedRole = requestedRole,
            vehicleClass = vehicleClass
        )
    }

    private fun mapRequest(
        id: String,
        data: Map<String, Any>
    ): RegistrationRequest =
        RegistrationRequest(
            id = id,
            phone =
                data["phone"] as? String ?: "",
            passcode =
                "",
            name =
                data["name"] as? String ?: "",
            licenseNo =
                data["licenseNo"] as? String ?: "",
            carType =
                data["carType"] as? String ?: "",
            carNo =
                data["carNo"] as? String ?: "",
            township =
                data["township"] as? String ?: "",
            hasCng =
                data["hasCng"] as? Boolean ?: false,
            status =
                data["status"] as? String ?: "pending",
            selectedRole =
                data["selectedRole"] as? String ?: "",
            initialWallet =
                (data["initialWallet"] as? Number)
                    ?.toInt() ?: 0,
            userId =
                data["userId"] as? String ?: "",
            requestedAt =
                (data["requestedAt"] as? Number)
                    ?.toLong() ?: 0L,
            reviewedAt =
                (data["reviewedAt"] as? Number)
                    ?.toLong() ?: 0L,
            reviewedBy =
                data["reviewedBy"] as? String ?: "",
            declineReason =
                data["declineReason"] as? String ?: "",
            fcmToken =
                data["fcmToken"] as? String ?: "",
            vehicleClass = data["vehicleClass"] as? String ?: ""
        )
}
