package com.christayza.pickuptaxi.repository

import com.christayza.pickuptaxi.utils.AppwriteClient
import io.appwrite.Query
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

/**
 *
 * Exact Phone/User ID -> tiny equality reads.
 * Partial Phone/User ID/Name -> bounded paged directory snapshot.
 * 60-second memory cache -> no rescan on every keystroke.
 * No Query.search/full-text-index dependency.
 */
data class ManageUserSearchEntry(
    val phone: String,
    val role: String,
    val userId: String,
    val firstLogin: Boolean,
    val balance: Int,
    val cashWallet: Int,
    val bannedUntil: Long,
    val name: String,
    val licenseNo: String,
    val carType: String,
    val carNo: String,
    val township: String,
    val hasCng: Boolean
)

object ManageUsersSearchRepository {
    private const val PAGE_SIZE = 500
    private const val MAX_PAGES = 20
    private const val CACHE_TTL_MS = 300_000L

    private val cacheMutex = Mutex()
    private var cachedAt = 0L
    private var cachedDirectory: List<ManageUserSearchEntry> = emptyList()

    private val userSelect = listOf(
        "phone", "role", "userId", "firstLogin",
        "balance", "cashWallet", "bannedUntil"
    )

    private val profileSelect = listOf(
        "phone", "name", "licenseNo", "carType",
        "carNo", "township", "hasCng"
    )

    suspend fun search(rawQuery: String): List<ManageUserSearchEntry> {
        val needle = rawQuery.trim()
        if (needle.isBlank()) return emptyList()

        val exact = exactAccountSearch(needle)
        if (exact.isNotEmpty()) {
            return exact
                .map { user -> user.toEntry(loadSingleProfile(user.phone)) }
                .filter { it.matches(needle) && !com.taxi.core.utils.AppVisibilityPolicy.isSuperAdminRole(it.role) }
        }

        val directory = cacheMutex.withLock {
            val now = System.currentTimeMillis()
            if (cachedDirectory.isNotEmpty() && now - cachedAt < CACHE_TTL_MS) {
                cachedDirectory
            } else {
                loadDirectory().also {
                    cachedDirectory = it
                    cachedAt = now
                }
            }
        }

        return directory.filter { it.matches(needle) && !com.taxi.core.utils.AppVisibilityPolicy.isSuperAdminRole(it.role) }
    }

    suspend fun listDirectory(force: Boolean = false): List<ManageUserSearchEntry> = cacheMutex.withLock {
        val now = System.currentTimeMillis()
        if (!force && cachedDirectory.isNotEmpty() && now - cachedAt < CACHE_TTL_MS) {
            cachedDirectory
        } else {
            loadDirectory().also {
                cachedDirectory = it
                cachedAt = now
            }
        }
    }

    fun invalidateMemoryCache() {
        cachedDirectory = emptyList()
        cachedAt = 0L
    }

    private suspend fun exactAccountSearch(needle: String): List<UserRow> {
        val result = LinkedHashMap<String, UserRow>()

        for (field in listOf("phone", "userId")) {
            val documents = runCatching {
                AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_USERS,
                    queries = listOf(
                        Query.equal(field, needle),
                        Query.limit(5),
                        Query.select(userSelect)
                    )
                ).documents
            }.getOrDefault(emptyList())

            documents.forEach { document ->
                val row = document.data.toUserRow()
                val key = row.phone.ifBlank { row.userId }
                if (key.isNotBlank()) result[key] = row
            }
        }

        return result.values
            .filterNot { it.role.equals("Customer", ignoreCase = true) }
            .toList()
    }

    private suspend fun loadSingleProfile(phone: String): ProfileRow? {
        if (phone.isBlank()) return null

        return runCatching {
            AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_DRIVERS,
                queries = listOf(
                    Query.equal("phone", phone),
                    Query.limit(1),
                    Query.select(profileSelect)
                )
            ).documents.firstOrNull()?.data?.toProfileRow()
        }.getOrNull()
    }

    private suspend fun loadDirectory(): List<ManageUserSearchEntry> {
        val users = loadAllUsers()
            .filterNot { it.role.equals("Customer", ignoreCase = true) }
        val profiles = loadAllProfiles().associateBy { normalizePhone(it.phone) }
        return users.map { user -> user.toEntry(profiles[normalizePhone(user.phone)]) }
    }

    private suspend fun loadAllUsers(): List<UserRow> {
        val output = ArrayList<UserRow>()
        var offset = 0

        repeat(MAX_PAGES) {
            val page = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_USERS,
                queries = listOf(
                    Query.limit(PAGE_SIZE),
                    Query.offset(offset),
                    Query.select(userSelect)
                )
            )

            page.documents.forEach { output += it.data.toUserRow() }

            if (page.documents.size < PAGE_SIZE) return output
            offset += page.documents.size
        }

        error("Manage Users search exceeded ${PAGE_SIZE * MAX_PAGES} user rows.")
    }

    private suspend fun loadAllProfiles(): List<ProfileRow> {
        val output = ArrayList<ProfileRow>()
        var offset = 0

        repeat(MAX_PAGES) {
            val page = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_DRIVERS,
                queries = listOf(
                    Query.limit(PAGE_SIZE),
                    Query.offset(offset),
                    Query.select(profileSelect)
                )
            )

            page.documents.forEach { output += it.data.toProfileRow() }

            if (page.documents.size < PAGE_SIZE) return output
            offset += page.documents.size
        }

        error("Manage Users search exceeded ${PAGE_SIZE * MAX_PAGES} profile rows.")
    }

    private fun ManageUserSearchEntry.matches(rawNeedle: String): Boolean {
        val needle = rawNeedle.trim()
        val needleDigits = needle.filter(Char::isDigit)

        return phone.contains(needle, ignoreCase = true) ||
            userId.contains(needle, ignoreCase = true) ||
            name.contains(needle, ignoreCase = true) ||
            (
                needleDigits.isNotBlank() &&
                    normalizePhone(phone).contains(needleDigits)
            )
    }

    private fun UserRow.toEntry(profile: ProfileRow?): ManageUserSearchEntry =
        ManageUserSearchEntry(
            phone = phone,
            role = role,
            userId = userId,
            firstLogin = firstLogin,
            balance = balance,
            cashWallet = cashWallet,
            bannedUntil = bannedUntil,
            name = profile?.name.orEmpty(),
            licenseNo = profile?.licenseNo.orEmpty(),
            carType = profile?.carType.orEmpty(),
            carNo = profile?.carNo.orEmpty(),
            township = profile?.township.orEmpty(),
            hasCng = profile?.hasCng ?: false
        )

    private fun Map<String, Any>.toUserRow(): UserRow =
        UserRow(
            phone = text("phone"),
            role = text("role").ifBlank { "Driver" },
            userId = text("userId"),
            firstLogin = boolean("firstLogin"),
            balance = int("balance"),
            cashWallet = int("cashWallet"),
            bannedUntil = long("bannedUntil")
        )

    private fun Map<String, Any>.toProfileRow(): ProfileRow =
        ProfileRow(
            phone = text("phone"),
            name = text("name"),
            licenseNo = text("licenseNo"),
            carType = text("carType"),
            carNo = text("carNo"),
            township = text("township"),
            hasCng = boolean("hasCng")
        )

    private fun Map<String, Any>.text(key: String): String =
        this[key]?.toString()?.trim().orEmpty()

    private fun Map<String, Any>.boolean(key: String): Boolean =
        when (val value = this[key]) {
            is Boolean -> value
            is Number -> value.toInt() != 0
            else -> value?.toString()?.toBooleanStrictOrNull() ?: false
        }

    private fun Map<String, Any>.int(key: String): Int =
        (this[key] as? Number)?.toInt()
            ?: this[key]?.toString()?.toIntOrNull()
            ?: 0

    private fun Map<String, Any>.long(key: String): Long =
        (this[key] as? Number)?.toLong()
            ?: this[key]?.toString()?.toLongOrNull()
            ?: 0L

    private fun normalizePhone(value: String): String =
        value.filter(Char::isDigit).lowercase(Locale.ROOT)

    private data class UserRow(
        val phone: String,
        val role: String,
        val userId: String,
        val firstLogin: Boolean,
        val balance: Int,
        val cashWallet: Int,
        val bannedUntil: Long
    )

    private data class ProfileRow(
        val phone: String,
        val name: String,
        val licenseNo: String,
        val carType: String,
        val carNo: String,
        val township: String,
        val hasCng: Boolean
    )
}
