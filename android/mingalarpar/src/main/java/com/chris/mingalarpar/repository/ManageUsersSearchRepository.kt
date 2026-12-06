package com.chris.mingalarpar.repository

import android.util.Log
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.SessionEventGate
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
    val hasCng: Boolean,
    val vehicleClass: String
)

object ManageUsersSearchRepository {
    private const val PAGE_SIZE = 100
    private const val MAX_PAGES = 100
    private const val CACHE_TTL_MS = 60_000L
    private const val TAG = "ManageUsersSearch"

    private val cacheMutex = Mutex()
    @Volatile private var cachedAt = 0L
    @Volatile private var cachedEpoch = ""
    @Volatile private var cachedDirectory: List<ManageUserSearchEntry> = emptyList()

    /** SuperAdmin accounts remain usable but never enter a Manage Users surface. */
    fun isShadowSuperAdminRole(value: String?): Boolean = value.orEmpty()
        .trim()
        .replace(" ", "")
        .replace("_", "")
        .replace("-", "")
        .lowercase(Locale.ROOT) in setOf("superadmin", "superadministrator", "superadminrole")

    private val userSelect = listOf(
        "phone", "role", "userId", "firstLogin",
        "balance", "bannedUntil", "vehicleClass"
    )

    private val profileSelect = listOf(
        "phone", "name", "licenseNo", "carType",
        "carNo", "township", "hasCng", "vehicleClass"
    )

    suspend fun search(rawQuery: String): List<ManageUserSearchEntry> {
        val owner = SessionEventGate.snapshot() ?: error("SESSION_NOT_READY")
        val needle = rawQuery.trim()
        if (needle.isBlank()) return emptyList()

        val exact = exactAccountSearch(needle)
        if (exact.isNotEmpty()) {
            val result = exact
                .filterNot { isShadowSuperAdminRole(it.role) }
                .map { user -> user.toEntry(loadSingleProfile(user.phone)) }
                .filter { it.matches(needle) }
            SessionEventGate.requireCurrent(owner.epoch)
            return result
        }

        val directory = cacheMutex.withLock {
            val now = System.currentTimeMillis()
            if (cachedEpoch == owner.epoch && cachedDirectory.isNotEmpty() && now - cachedAt < CACHE_TTL_MS) {
                cachedDirectory
            } else {
                loadDirectory().also {
                    SessionEventGate.requireCurrent(owner.epoch)
                    cachedDirectory = it
                    cachedAt = now
                    cachedEpoch = owner.epoch
                }
            }
        }

        SessionEventGate.requireCurrent(owner.epoch)
        return directory.filterNot { isShadowSuperAdminRole(it.role) }.filter { it.matches(needle) }
    }

    suspend fun listDirectory(force: Boolean = false): List<ManageUserSearchEntry> = cacheMutex.withLock {
        val owner = SessionEventGate.snapshot() ?: error("SESSION_NOT_READY")
        val now = System.currentTimeMillis()
        val result = if (!force && cachedEpoch == owner.epoch && cachedDirectory.isNotEmpty() && now - cachedAt < CACHE_TTL_MS) {
            cachedDirectory
        } else {
            loadDirectory().also {
                SessionEventGate.requireCurrent(owner.epoch)
                cachedDirectory = it
                cachedAt = now
                cachedEpoch = owner.epoch
            }
        }
        SessionEventGate.requireCurrent(owner.epoch)
        result
    }

    fun invalidateMemoryCache() {
        cachedDirectory = emptyList()
        cachedAt = 0L
        cachedEpoch = ""
    }

    private suspend fun exactAccountSearch(needle: String): List<UserRow> {
        val result = LinkedHashMap<String, UserRow>()

        // User ID is the primary fast path. Numeric shorthand is normalized to
        // the current four-digit format (e.g. 1 -> 0001), while the exact input
        // remains supported for legacy five-digit accounts.
        val compact = needle.filterNot(Char::isWhitespace)
        val userIdCandidates = linkedSetOf(compact).apply {
            if (compact.all(Char::isDigit) && compact.length in 1..4) {
                add(compact.padStart(4, '0'))
            }
        }.filter(String::isNotBlank)

        for (userId in userIdCandidates) {
            val documents = runCatching {
                AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_USERS,
                    queries = listOf(
                        Query.equal("userId", userId),
                        Query.limit(5),
                        Query.select(userSelect)
                    )
                ).documents
            }.onFailure { error ->
                Log.w(TAG, "User ID equality lookup failed", error)
            }.getOrDefault(emptyList())

            documents.forEach { document ->
                val row = document.data.toUserRow()
                val key = row.phone.ifBlank { row.userId }
                if (key.isNotBlank()) result[key] = row
            }
        }

        // A successful exact User ID result needs no phone query or full
        // directory scan, which also removes the largest search latency spike.
        if (result.isNotEmpty()) return result.values.toList()

        val phoneCandidates = linkedSetOf(needle, normalizePhone(needle))
            .filter(String::isNotBlank)
        for (phone in phoneCandidates) {
            val documents = runCatching {
                AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_USERS,
                    queries = listOf(
                        Query.equal("phone", phone),
                        Query.limit(5),
                        Query.select(userSelect)
                    )
                ).documents
            }.onFailure { error ->
                Log.w(TAG, "Phone equality lookup failed", error)
            }.getOrDefault(emptyList())

            documents.forEach { document ->
                val row = document.data.toUserRow()
                val key = row.phone.ifBlank { row.userId }
                if (key.isNotBlank()) result[key] = row
            }
        }

        return result.values.toList()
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
        val profiles = loadAllProfiles().associateBy { normalizePhone(it.phone) }
        return users
            .filterNot { isShadowSuperAdminRole(it.role) }
            .map { user -> user.toEntry(profiles[normalizePhone(user.phone)]) }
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

            page.documents.forEach { document ->
                val row = document.data.toUserRow()
                if (!isShadowSuperAdminRole(row.role)) output += row
            }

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
            hasCng = profile?.hasCng ?: false,
            vehicleClass = vehicleClass.ifBlank { profile?.vehicleClass.orEmpty() }.uppercase()
        )

    private fun Map<String, Any>.toUserRow(): UserRow =
        UserRow(
            phone = text("phone"),
            role = text("role").ifBlank { "Driver" },
            userId = text("userId"),
            firstLogin = boolean("firstLogin"),
            balance = int("balance"),
            cashWallet = int("balance"),
            bannedUntil = long("bannedUntil"),
            vehicleClass = text("vehicleClass").uppercase()
        )

    private fun Map<String, Any>.toProfileRow(): ProfileRow =
        ProfileRow(
            phone = text("phone"),
            name = text("name"),
            licenseNo = text("licenseNo"),
            carType = text("carType"),
            carNo = text("carNo"),
            township = text("township"),
            hasCng = boolean("hasCng"),
            vehicleClass = text("vehicleClass").uppercase()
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
        val bannedUntil: Long,
        val vehicleClass: String
    )

    private data class ProfileRow(
        val phone: String,
        val name: String,
        val licenseNo: String,
        val carType: String,
        val carNo: String,
        val township: String,
        val hasCng: Boolean,
        val vehicleClass: String
    )
}
