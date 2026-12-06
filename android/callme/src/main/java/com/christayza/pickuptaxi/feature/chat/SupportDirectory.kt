package com.christayza.pickuptaxi.feature.chat

import com.christayza.pickuptaxi.utils.AppwriteClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import com.taxi.core.feature.chat.SupportIdentity
import com.taxi.core.feature.chat.SupportListPolicy

data class SupportDirectoryState(val identities: Map<String, SupportIdentity> = emptyMap(),
    val loading: Boolean = false, val error: String? = null, val complete: Boolean = false, val sessionEpoch: String = "")

object SupportDirectory {
    fun watch(): Flow<SupportDirectoryState> = combine(
        SupportCachedFeed.watch(SupportFeedSpec(AppwriteClient.COL_USERS, listOf("phone", "name", "userId", "role"))),
        SupportCachedFeed.watch(SupportFeedSpec(AppwriteClient.COL_DRIVERS, listOf("phone", "name")))
    ) { accounts, profiles ->
        if (accounts.sessionEpoch.isBlank() || accounts.sessionEpoch != profiles.sessionEpoch ||
            !com.christayza.pickuptaxi.utils.SessionEventGate.isCurrent(accounts.sessionEpoch)) return@combine SupportDirectoryState()
        val complete = accounts.complete && profiles.complete
        val error = accounts.error ?: profiles.error
        // Do not expose profile-only/shadow identities from an incomplete FIRST directory capture.
        // A completed disk cache stays complete and visible during subsequent delta reconciliation.
        SupportDirectoryState(if (complete) resolve(accounts.rows, profiles.rows) else emptyMap(),
            !complete && error == null, error, complete, accounts.sessionEpoch)
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    suspend fun load(): Map<String, SupportIdentity> = watch().first { it.complete || it.error != null }.let {
        check(it.error == null) { "Support directory unavailable" }; it.identities
    }
    internal fun resolve(accounts: List<ChatWireRow>, profiles: List<ChatWireRow>): Map<String, SupportIdentity> {
        val accountGroups = accounts.groupBy { (it.data["phone"] as? String).orEmpty().trim() }
        val profileGroups = profiles.groupBy { (it.data["phone"] as? String).orEmpty().trim() }
        return (accountGroups.keys + profileGroups.keys).filter { it.isNotBlank() }.associateWith { phone ->
            SupportListPolicy.identity(phone, accountGroups[phone].orEmpty().map {
                Triple((it.data["userId"] as? String).orEmpty(), (it.data["name"] as? String).orEmpty(), (it.data["role"] as? String).orEmpty())
            }, profileGroups[phone].orEmpty().map { (it.data["name"] as? String).orEmpty() })
        }
    }
}
