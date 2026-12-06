package com.christayza.pickuptaxi.repository

import com.taxi.core.models.TopUpRecord
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** CALLME_WALLET_PENDING_QUEUE_ROOTFIX_V1
 * Read/display policy only. Never approves a request or changes a balance.
 * Pending rows are independent of the bounded historical window.
 */
internal object WalletRequestReadPolicy {
    fun retain(rows: Iterable<TopUpRecord>, historyLimit: Int = 1000): List<TopUpRecord> {
        require(historyLimit >= 0)
        val byId = linkedMapOf<String, TopUpRecord>()
        rows.forEach { row ->
            require(row.id.isNotBlank()) { "Wallet request document ID မပြည့်စုံပါ" }
            byId[row.id] = row
        }
        val sorted = byId.values.sortedWith(compareByDescending<TopUpRecord> { it.timestamp }.thenBy { it.id })
        var historyCount = 0
        return sorted.filter { row -> row.status == "pending" || historyCount++ < historyLimit }
    }

    /** Commit a complete successful pending query; absence removes stale pending rows. */
    fun reconcile(history: Iterable<TopUpRecord>, pending: List<TopUpRecord>): List<TopUpRecord> {
        require(pending.all { it.status == "pending" }) { "Pending request response မမှန်ပါ။ Refresh ပြန်လုပ်ပါ" }
        return retain(history.filter { it.status != "pending" } + pending)
    }

    /** No silent row/page cap. The caller supplies a timeout and must publish only success. */
    suspend fun <T> readAll(
        pageSize: Int,
        idOf: (T) -> String,
        fetchPage: suspend (cursor: String?) -> List<T>
    ): List<T> {
        require(pageSize > 0)
        val rows = linkedMapOf<String, T>()
        val cursors = mutableSetOf<String>()
        var cursor: String? = null
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = fetchPage(cursor)
            require(page.size <= pageSize) { "Wallet page size မမှန်ပါ" }
            if (page.isEmpty()) return rows.values.toList()
            val sizeBefore = rows.size
            page.forEach { row ->
                val id = idOf(row)
                require(id.isNotBlank()) { "Wallet page document ID မပြည့်စုံပါ" }
                rows[id] = row
            }
            check(rows.size > sizeBefore) { "Wallet pagination မရွေ့ပါ။ Refresh ပြန်လုပ်ပါ" }
            if (page.size < pageSize) return rows.values.toList()
            val lastId = idOf(page.last())
            check(cursors.add(lastId)) { "Wallet cursor ထပ်နေပါသည်။ Refresh ပြန်လုပ်ပါ" }
            cursor = lastId
        }
    }

    /** Main-thread-owned: retain socket events received while a server read is in flight. */
    class ReadJournal {
        private var reading = false
        private val edits = linkedMapOf<String, TopUpRecord?>()
        fun begin() { check(!reading); edits.clear(); reading = true }
        fun record(id: String, value: TopUpRecord?) {
            if (reading && id.isNotBlank()) edits[id] = value
        }
        fun finish(snapshot: List<TopUpRecord>): List<TopUpRecord> {
            val byId = snapshot.associateBy { it.id }.toMutableMap()
            edits.forEach { (id, row) -> if (row == null) byId.remove(id) else byId[id] = row }
            val out = retain(byId.values)
            abort()
            return out
        }
        fun abort() { edits.clear(); reading = false }
    }
}
