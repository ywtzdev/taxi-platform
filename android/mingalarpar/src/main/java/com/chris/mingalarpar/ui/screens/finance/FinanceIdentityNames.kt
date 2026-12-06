package com.chris.mingalarpar.ui.screens.finance

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.taxi.core.models.RedeemCodeModel
import com.taxi.core.models.TopUpRecord
import com.chris.mingalarpar.utils.AppwriteClient
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal data class FinanceIdentityNames(
    val byUserId: Map<String, String> = emptyMap(),
    val byPhone: Map<String, String> = emptyMap(),
) {
    fun resolveName(userId: String = "", phone: String = ""): String {
        val id = userId.trim()
        val ph = phone.trim()
        return byUserId[id].orEmpty().trim().ifBlank {
            byPhone[ph].orEmpty().trim().ifBlank { "အမည်စစ်ဆေးနေသည်…" }
        }
    }

    fun mergedWith(other: FinanceIdentityNames): FinanceIdentityNames =
        FinanceIdentityNames(
            byUserId = byUserId + other.byUserId,
            byPhone = byPhone + other.byPhone,
        )
}

@Composable
internal fun rememberFinanceIdentityNames(
    records: List<TopUpRecord>,
    redeemCodes: List<RedeemCodeModel>,
): FinanceIdentityNames {
    val fingerprint = remember(records, redeemCodes) {
        buildString {
            records.asSequence()
                .flatMap { sequenceOf("u:${it.userId.trim()}", "p:${it.driverPhone.trim()}") }
                .filter { !it.endsWith(":") }
                .distinct().sorted()
                .forEach { append(it).append('\u001F') }
            append('\u001E')
            redeemCodes.asSequence()
                .map { it.usedBy.trim() }
                .filter { it.isNotBlank() }
                .distinct().sorted()
                .forEach { append(it).append('\u001F') }
        }
    }

    var result by remember { mutableStateOf(FinanceIdentityNames()) }

    LaunchedEffect(fingerprint) {
        var loaded: FinanceIdentityNames? = null
        val retryDelaysMs = longArrayOf(0L, 300L, 900L, 2_000L, 5_000L, 10_000L)
        for (waitMs in retryDelaysMs) {
            if (waitMs > 0L) delay(waitMs)
            loaded = runCatching {
            withContext(Dispatchers.IO) {
                val wantedIds = linkedSetOf<String>()
                val wantedPhones = linkedSetOf<String>()

                records.forEach { record ->
                    record.userId.trim().takeIf { it.isNotBlank() }?.let(wantedIds::add)
                    record.driverPhone.trim().takeIf { it.isNotBlank() }?.let(wantedPhones::add)
                }
                redeemCodes.forEach { code ->
                    code.usedBy.trim().takeIf { it.isNotBlank() }?.let { value ->
                        wantedIds.add(value)
                        wantedPhones.add(value)
                    }
                }

                val byId = linkedMapOf<String, String>()
                val byPhone = linkedMapOf<String, String>()
                val phoneById = linkedMapOf<String, String>()

                suspend fun loadUsers(field: String, values: Collection<String>) {
                    values.filter { it.isNotBlank() }.distinct().chunked(100).forEach { chunk ->
                        if (chunk.isEmpty()) return@forEach
                        val rows = AppwriteClient.databases.listDocuments(
                            databaseId = AppwriteClient.DATABASE_ID,
                            collectionId = AppwriteClient.COL_USERS,
                            queries = listOf(
                                Query.equal(field, chunk),
                                Query.limit(chunk.size.coerceAtLeast(1)),
                                Query.select(listOf("userId", "phone", "name"))
                            )
                        ).documents

                        rows.forEach { row ->
                            val id = (row.data["userId"] as? String).orEmpty().trim()
                            val phone = (row.data["phone"] as? String).orEmpty().trim()
                            val name = (row.data["name"] as? String).orEmpty().trim()
                            if (id.isNotBlank() && phone.isNotBlank()) phoneById[id] = phone
                            if (name.isNotBlank()) {
                                if (id.isNotBlank()) byId[id] = name
                                if (phone.isNotBlank()) byPhone[phone] = name
                            }
                        }
                    }
                }

                loadUsers("userId", wantedIds)
                loadUsers("phone", wantedPhones)

                val fallbackPhones = linkedSetOf<String>()
                wantedPhones.forEach { if (byPhone[it].isNullOrBlank()) fallbackPhones.add(it) }
                wantedIds.forEach { id ->
                    phoneById[id]
                        ?.takeIf { it.isNotBlank() && byPhone[it].isNullOrBlank() }
                        ?.let(fallbackPhones::add)
                }

                fallbackPhones.chunked(100).forEach { chunk ->
                    if (chunk.isEmpty()) return@forEach
                    val rows = AppwriteClient.databases.listDocuments(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_DRIVERS,
                        queries = listOf(
                            Query.equal("phone", chunk),
                            Query.limit(chunk.size.coerceAtLeast(1)),
                            Query.select(listOf("phone", "name"))
                        )
                    ).documents
                    rows.forEach { row ->
                        val phone = (row.data["phone"] as? String).orEmpty().trim()
                        val name = (row.data["name"] as? String).orEmpty().trim()
                        if (phone.isNotBlank() && name.isNotBlank()) byPhone.putIfAbsent(phone, name)
                    }
                }

                phoneById.forEach { (id, phone) ->
                    byPhone[phone].orEmpty().trim().takeIf { it.isNotBlank() }
                        ?.let { byId.putIfAbsent(id, it) }
                }

                FinanceIdentityNames(byUserId = byId.toMap(), byPhone = byPhone.toMap())
            }
            }.getOrNull()

            if (loaded != null) {
                result = result.mergedWith(loaded)
                val allRecordUserIdsResolved = records.asSequence()
                    .map { it.userId.trim() }
                    .filter(String::isNotBlank)
                    .distinct()
                    .all { result.byUserId[it].orEmpty().trim().isNotBlank() }
                if (allRecordUserIdsResolved) break
            }
        }
    }

    return result
}
