package com.christayza.pickuptaxi.repository

import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import org.json.JSONObject

import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.taxi.core.core.concurrency.KeyedSingleFlight
import com.taxi.core.core.error.toUserMessage
import com.taxi.core.core.network.OperationExecutor
import com.taxi.core.core.network.OperationPolicies
import com.christayza.pickuptaxi.models.RegistrationApprovalResult
import com.christayza.pickuptaxi.models.RegistrationInput
import com.christayza.pickuptaxi.models.RegistrationRequest
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.hashPasscode
import com.google.firebase.messaging.FirebaseMessaging
import io.appwrite.ID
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

    private suspend fun submitRegistrationInternal(
        input: RegistrationInput
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val normalized = validateAndNormalize(input)

            // Whether this phone already has an account (or is permanently banned) is decided by the server
            // when the request is created; its message is shown as-is (core/error/AppFailure.kt).
            val existingRequest =
                AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId =
                        AppwriteClient.COL_REGISTRATIONS,
                    queries = listOf(
                        Query.equal("phone", normalized.phone),
                        Query.limit(1)
                    )
                ).documents.firstOrNull()

            if (existingRequest != null) {
                val requestStatus = existingRequest.data["status"]?.toString().orEmpty()
                if (!requestStatus.equals("declined", ignoreCase = true)) {
                    val message = if (requestStatus.equals("pending", ignoreCase = true)) {
                        "ဤဖုန်းနံပါတ်ဖြင့် Register လုပ်ထားပြီး အတည်ပြုရန် စောင့်ဆိုင်းနေပါသည်။"
                    } else {
                        "ဤဖုန်းနံပါတ်ဖြင့် Register လုပ်ပြီးသားပါ။"
                    }
                    return@withContext Result.failure(IllegalStateException(message))
                }
            }

            val now = System.currentTimeMillis()
            // The applicant has no UserAccount yet, so the token must travel
            // with the RegistrationRequest until approval creates the account.
            val registrationToken = currentFcmToken()
            require(registrationToken.isNotBlank()) {
                "Notification device token မရသေးပါ။ Internet ဖွင့်ထားပြီး Register ကို ပြန်နှိပ်ပါ။"
            }
            val requestData = mapOf(
                "phone" to normalized.phone,
                "passcode" to
                    hashPasscode(normalized.passcode),
                "name" to normalized.name,
                "licenseNo" to normalized.licenseNo,
                "carType" to normalized.carType,
                "carNo" to normalized.carNo,
                "township" to normalized.township,
                "hasCng" to normalized.hasCng,
                "status" to "pending",
                "selectedRole" to "",
                "initialWallet" to 0,
                "userId" to "",
                "requestedAt" to now,
                "reviewedAt" to 0L,
                "reviewedBy" to "",
                "declineReason" to "",
                "fcmToken" to registrationToken
            )

            if (existingRequest == null) {
                AppwriteClient.databases.createDocument(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId =
                        AppwriteClient.COL_REGISTRATIONS,
                    documentId = ID.unique(),
                    data = requestData
                )
            } else {
                AppwriteClient.databases.updateDocument(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId =
                        AppwriteClient.COL_REGISTRATIONS,
                    documentId = existingRequest.id,
                    data = requestData
                )
            }

            Result.success(Unit)
        } catch (e: Exception) {
            val duplicate = e.message.orEmpty().contains("duplicate", ignoreCase = true) ||
                e.message.orEmpty().contains("unique", ignoreCase = true) ||
                e.message.orEmpty().contains("409")
            if (duplicate) {
                Result.failure(IllegalStateException("ဤဖုန်းနံပါတ်ဖြင့် Register လုပ်ပြီးသားပါ။"))
            } else {
                Result.failure(e)
            }
        }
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

    suspend fun getRegistrationStatus(
        phone: String
    ): String? = withContext(Dispatchers.IO) {
        try {
            AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId =
                    AppwriteClient.COL_REGISTRATIONS,
                queries = listOf(
                    Query.equal("phone", phone.trim()),
                    Query.limit(1)
                )
            ).documents.firstOrNull()
                ?.data
                ?.get("status") as? String
        } catch (_: Exception) {
            null
        }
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
        request: RegistrationRequest,
        selectedRole: String,
        initialWallet: Int,
        reviewedBy: String
    ): Result<RegistrationApprovalResult> =
        withContext(Dispatchers.IO) {
            val allowedRoles =
                setOf("Driver", "Admin", "Monitor")

            try {
                require(selectedRole in allowedRoles) {
                    "Driver, Admin သို့မဟုတ် Monitor role ကို ရွေးပါ။"
                }

                require(initialWallet >= 0) {
                    "Driver Wallet amount မှန်ကန်စွာ ထည့်ပါ။"
                }

                val wallet = if (selectedRole == "Driver") initialWallet else 0
                val customerTripWallet = if (selectedRole == "Customer") initialWallet else 0

                val existingUser =
                    AppwriteClient.databases.listDocuments(
                        databaseId =
                            AppwriteClient.DATABASE_ID,
                        collectionId =
                            AppwriteClient.COL_USERS,
                        queries = listOf(
                            Query.equal(
                                "phone",
                                request.phone
                            ),
                            Query.limit(1)
                        )
                    )

                require(existingUser.documents.isEmpty()) {
                    "ဤဖုန်းနံပါတ်ဖြင့် UserAccount ရှိပြီးသားပါ။"
                }

                val userId = generateNextUserId()
                var createdUserDocumentId: String? = null
                var createdProfileDocumentId: String? = null

                try {
                    val userDocument =
                        AppwriteClient.databases
                            .createDocument(
                                databaseId =
                                    AppwriteClient.DATABASE_ID,
                                collectionId =
                                    AppwriteClient.COL_USERS,
                                documentId = ID.unique(),
                                data = mapOf(
                                    "phone" to request.phone,
                                    "passcode" to
                                        request.passcode,
                                    "role" to selectedRole,
                                    "userId" to userId,
                                    "name" to request.name,
                                    "firstLogin" to false,
                                    "balance" to wallet,
                                    "cashWallet" to 0,
                                    "customerTripBalance" to customerTripWallet,
                                    "vehicleClass" to "",
                                    "bannedUntil" to 0L,
                                    "fcmToken" to request.fcmToken
                                )
                            )

                    createdUserDocumentId = userDocument.id

                    if (selectedRole == "Driver") {
                                            val existingProfile =
                                                AppwriteClient.databases
                                                    .listDocuments(
                                                        databaseId =
                                                            AppwriteClient.DATABASE_ID,
                                                        collectionId =
                                                            AppwriteClient.COL_DRIVERS,
                                                        queries = listOf(
                                                            Query.equal(
                                                                "phone",
                                                                request.phone
                                                            ),
                                                            Query.limit(1)
                                                        )
                                                    )
                                                    .documents
                                                    .firstOrNull()
                        
                                            val profileData = mapOf(
                                                "phone" to request.phone,
                                                "name" to request.name,
                                                "licenseNo" to
                                                    request.licenseNo,
                                                "carType" to request.carType,
                                                "carNo" to request.carNo,
                                                "township" to
                                                    request.township,
                                                "hasCng" to request.hasCng,
                                                "profilePicBase64" to "",
                                                "profileImageUrl" to ""
                                            )
                        
                                            if (existingProfile == null) {
                                                val profileDocument =
                                                    AppwriteClient.databases
                                                        .createDocument(
                                                            databaseId =
                                                                AppwriteClient.DATABASE_ID,
                                                            collectionId =
                                                                AppwriteClient.COL_DRIVERS,
                                                            documentId = ID.unique(),
                                                            data = profileData
                                                        )
                        
                                                createdProfileDocumentId =
                                                    profileDocument.id
                                            } else {
                                                AppwriteClient.databases
                                                    .updateDocument(
                                                        databaseId =
                                                            AppwriteClient.DATABASE_ID,
                                                        collectionId =
                                                            AppwriteClient.COL_DRIVERS,
                                                        documentId =
                                                            existingProfile.id,
                                                        data = profileData
                                                    )
                                            }
                        
                    }

                    AppwriteClient.databases
                        .updateDocument(
                            databaseId =
                                AppwriteClient.DATABASE_ID,
                            collectionId =
                                AppwriteClient.COL_REGISTRATIONS,
                            documentId = request.id,
                            data = mapOf(
                                "status" to "approved",
                                "selectedRole" to
                                    selectedRole,
                                "initialWallet" to wallet,
                                "userId" to userId,
                                "reviewedAt" to
                                    System.currentTimeMillis(),
                                "reviewedBy" to
                                    reviewedBy,
                                "declineReason" to ""
                            )
                        )

                    Result.success(
                        RegistrationApprovalResult(
                            phone = request.phone,
                            userId = userId,
                            role = selectedRole,
                            initialWallet = wallet
                        )
                    )
                } catch (e: Exception) {
                    createdProfileDocumentId?.let {
                        runCatching {
                            AppwriteClient.databases
                                .deleteDocument(
                                    databaseId =
                                        AppwriteClient.DATABASE_ID,
                                    collectionId =
                                        AppwriteClient.COL_DRIVERS,
                                    documentId = it
                                )
                        }
                    }

                    createdUserDocumentId?.let {
                        runCatching {
                            AppwriteClient.databases
                                .deleteDocument(
                                    databaseId =
                                        AppwriteClient.DATABASE_ID,
                                    collectionId =
                                        AppwriteClient.COL_USERS,
                                    documentId = it
                                )
                        }
                    }

                    throw e
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private suspend fun declineRegistrationInternal(
        requestId: String,
        reviewedBy: String,
        reason: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            AppwriteClient.databases.updateDocument(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId =
                    AppwriteClient.COL_REGISTRATIONS,
                documentId = requestId,
                data = mapOf(
                    "status" to "declined",
                    "selectedRole" to "",
                    "initialWallet" to 0,
                    "userId" to "",
                    "reviewedAt" to
                        System.currentTimeMillis(),
                    "reviewedBy" to reviewedBy,
                    "declineReason" to reason.trim()
                )
            )

            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun generateNextUserId(): String {
        return UserIdAllocator.nextUserId()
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

        require(carType.isNotBlank()) {
            "Car Type ဖြည့်ပါ။"
        }

        require(carNo.isNotBlank()) {
            "Car Number ဖြည့်ပါ။"
        }

        require(township.isNotBlank()) {
            "Township ဖြည့်ပါ။"
        }

        return RegistrationInput(
            name = name,
            phone = phone,
            passcode = passcode,
            licenseNo = licenseNo,
            carType = carType,
            carNo = carNo,
            township = township,
            hasCng = input.hasCng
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
                data["passcode"] as? String ?: "",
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
                data["fcmToken"] as? String ?: ""
        )
}
