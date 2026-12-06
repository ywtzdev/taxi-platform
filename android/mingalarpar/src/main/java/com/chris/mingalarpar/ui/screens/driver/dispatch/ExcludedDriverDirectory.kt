package com.chris.mingalarpar.ui.screens.driver.dispatch

import com.taxi.core.models.DriverProfile
import com.chris.mingalarpar.utils.AppwriteClient
import io.appwrite.Query
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

internal data class ExcludedDriverDirectory(val profiles: List<DriverProfile>, val idsByPhone: Map<String, String>)

/** Only used when opening the picker. Cursor pagination avoids dropping drivers after a fixed cap. */
internal suspend fun loadExcludedDriverDirectory(): ExcludedDriverDirectory {
    val profiles = mutableListOf<DriverProfile>()
    val seen = mutableSetOf<String>()
    var cursor: String? = null
    while (true) {
        coroutineContext.ensureActive()
        val queries = mutableListOf(Query.limit(100), Query.orderAsc("\$id"),
            Query.select(listOf("\$id", "phone", "name", "licenseNo", "carType", "carNo", "township", "hasCng")))
        cursor?.let { queries.add(Query.cursorAfter(it)) }
        val page = AppwriteClient.databases.listDocuments(
            databaseId = AppwriteClient.DATABASE_ID, collectionId = AppwriteClient.COL_DRIVERS, queries = queries).documents
        for (row in page) {
            check(seen.add(row.id)) { "Repeated driver cursor" }
            val d = row.data
            profiles.add(DriverProfile(phone = d["phone"] as? String ?: "", name = d["name"] as? String ?: "",
                licenseNo = d["licenseNo"] as? String ?: "", carType = d["carType"] as? String ?: "",
                carNo = d["carNo"] as? String ?: "", township = d["township"] as? String ?: "", hasCng = d["hasCng"] as? Boolean ?: false))
        }
        if (page.size < 100) break
        cursor = page.last().id
    }
    val ids = mutableMapOf<String, String>()
    for (phones in profiles.map { it.phone }.filter { it.isNotBlank() }.distinct().chunked(40)) {
        val accountSeen = mutableSetOf<String>()
        cursor = null
        while (true) {
            coroutineContext.ensureActive()
            val queries = mutableListOf(Query.equal("phone", phones), Query.limit(100), Query.orderAsc("\$id"), Query.select(listOf("\$id", "phone", "userId")))
            cursor?.let { queries.add(Query.cursorAfter(it)) }
            val page = AppwriteClient.databases.listDocuments(databaseId = AppwriteClient.DATABASE_ID,
                collectionId = "UserAccount", queries = queries).documents
            for (row in page) {
                check(accountSeen.add(row.id)) { "Repeated account cursor" }
                val phone = row.data["phone"] as? String ?: continue
                val id = row.data["userId"] as? String ?: continue
                check(ids[phone] == null || ids[phone] == id) { "Conflicting driver ID" }
                ids[phone] = id
            }
            if (page.size < 100) break
            cursor = page.last().id
        }
    }
    return ExcludedDriverDirectory(profiles.distinctBy { it.phone }.sortedBy { it.name.lowercase() }, ids)
}
