package com.chris.mingalarpar.repository

import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.SessionEventGate
import com.chris.mingalarpar.utils.hashPasscode
import io.appwrite.Query
import org.json.JSONObject

/** Staff mutations are audited server commands, never generic document writes. */
object AccountManagementRepository {
    const val DEFAULT_RESET_PASSCODE = "1234"

    fun temporaryPasscode(): String = DEFAULT_RESET_PASSCODE
    fun clearSensitiveState() = Unit

    private suspend fun target(phone: String, expectedEpoch: String): String {
        SessionEventGate.requireCurrent(expectedEpoch)
        val accounts = AppwriteClient.databases.listDocuments(AppwriteClient.DATABASE_ID, AppwriteClient.COL_USERS,
            listOf(Query.equal("phone", phone.trim()), Query.limit(2))).documents
        SessionEventGate.requireCurrent(expectedEpoch)
        require(accounts.size == 1) { "Account identity needs review" }
        return accounts.single().id
    }

    private suspend fun command(action: String, accountId: String, payload: JSONObject, expectedEpoch: String): JSONObject {
        SessionEventGate.requireCurrent(expectedEpoch)
        val body = JSONObject(payload.toString()).put("accountId", accountId)
        val digest = com.chris.mingalarpar.core.backend.PendingCommandKeys.digest(body.toString().toByteArray())
        val result = V39BusinessApi.financial(action, body, "$action:$accountId:$digest",
            expectedSessionEpoch = expectedEpoch)
        SessionEventGate.requireCurrent(expectedEpoch)
        ManageUsersSearchRepository.invalidateMemoryCache()
        return result
    }

    suspend fun setBan(phone: String, until: Long) {
        val owner = SessionEventGate.snapshot() ?: error("Login ပြန်ဝင်ပါ။")
        command("ACCOUNT_ADMIN_SET_BAN", target(phone, owner.epoch), JSONObject().put("bannedUntil", until)
            .put("reason", if (until == 0L) "Ban removed by account manager" else "Suspended by account manager"), owner.epoch)
    }

    /** Resets the account passcode to the default 1234 and forces a new 6-digit passcode on next login. */
    suspend fun resetPasscode(phone: String): String {
        val owner = SessionEventGate.snapshot() ?: error("Login ပြန်ဝင်ပါ။")
        val accountId = target(phone, owner.epoch)
        val pin = DEFAULT_RESET_PASSCODE
        command("ACCOUNT_ADMIN_RESET_PASSWORD", accountId, JSONObject().put("newPasscodeProof", hashPasscode(pin))
            .put("reason", "Passcode reset to default 1234 by staff; change required at login"), owner.epoch)
        return pin
    }

    suspend fun resetVehicleClass(phone: String) {
        val owner = SessionEventGate.snapshot() ?: error("Login ပြန်ဝင်ပါ။")
        command("ACCOUNT_ADMIN_RESET_VEHICLE", target(phone, owner.epoch), JSONObject()
            .put("reason", "Driver must select vehicle class again at next login"), owner.epoch)
    }

    suspend fun archive(phone: String) {
        val owner = SessionEventGate.snapshot() ?: error("Login ပြန်ဝင်ပါ။")
        command("ACCOUNT_ADMIN_ARCHIVE", target(phone, owner.epoch), JSONObject()
            .put("reason", "Deleted from staff account management"), owner.epoch)
    }
}
