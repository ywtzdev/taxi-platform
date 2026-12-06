package com.chris.mingalarpar.core.backend

import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.SessionEventGate
import java.security.MessageDigest

/** Persist uncertain financial outcomes so another tap/process restart retries the same command. */
object PendingCommandKeys {
    data class Lease(val name: String, val value: String)
    private val prefs get() = AppwriteClient.appContext.getSharedPreferences("vps_pending_commands_v1", 0)
    fun digest(value: ByteArray) = MessageDigest.getInstance("SHA-256").digest(value).joinToString("") { "%02x".format(it) }
    @Synchronized fun acquire(intent: String): Lease {
        val owner = SessionEventGate.snapshot() ?: error("Login ပြန်ဝင်ပါ။")
        val name = digest("${AppwriteClient.ENDPOINT}|${owner.phone}|${owner.userId}|$intent".toByteArray())
        val value = prefs.getString(name, null) ?: V39BusinessApi.operationKey("financial").also {
            check(prefs.edit().putString(name, it).commit()) { "Unable to retain operation key" }
        }
        return Lease(name, value)
    }
    @Synchronized fun complete(lease: Lease) {
        if (prefs.getString(lease.name, null) == lease.value) prefs.edit().remove(lease.name).commit()
    }
}
