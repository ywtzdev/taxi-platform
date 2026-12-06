package com.christayza.pickuptaxi.repository

import com.taxi.core.models.TopUpRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WalletRequestReadPolicyTest {
    private fun row(id: String, time: Long = 0, status: String = "pending") =
        TopUpRecord(id = id, timestamp = time, status = status, type = "deposit", userId = "0357", amount = 10000)

    @Test fun oldPendingSurvivesOneThousandNewerHistoryRows() {
        val history = (1..1500).map { row("h$it", it.toLong(), "completed") }
        val out = WalletRequestReadPolicy.retain(history + row("old-pending", -1))
        assertTrue(out.any { it.id == "old-pending" })
        assertEquals(1000, out.count { it.status != "pending" })
    }
    @Test fun moreThanOneThousandPendingRowsAreNotCapped() {
        val out = WalletRequestReadPolicy.retain((1..2501).map { row("p$it") })
        assertEquals(2501, out.size)
    }
    @Test fun duplicateIdUsesLatestIncomingValue() {
        val out = WalletRequestReadPolicy.retain(listOf(row("a"), row("a", status = "completed")))
        assertEquals(1, out.size); assertEquals("completed", out.single().status)
    }
    @Test fun authoritativePendingRemovesPreviouslyPendingButNowAbsent() {
        val out = WalletRequestReadPolicy.reconcile(listOf(row("gone"), row("h", status = "completed")), listOf(row("new")))
        assertEquals(setOf("new", "h"), out.map { it.id }.toSet())
    }
    @Test fun authoritativePendingWinsOverEarlierHistorySnapshot() {
        val out = WalletRequestReadPolicy.reconcile(listOf(row("x", status = "completed")), listOf(row("x")))
        assertEquals("pending", out.single().status)
    }
    @Test fun emptyPendingQueueRemovesStalePendingOnly() {
        val out = WalletRequestReadPolicy.reconcile(listOf(row("p"), row("h", status = "rejected")), emptyList())
        assertEquals("h", out.single().id)
    }
    @Test fun historyRemainsNewestFirstAndBounded() {
        val out = WalletRequestReadPolicy.retain((1..1002).map { row("h$it", it.toLong(), "completed") })
        assertEquals(1000, out.size); assertEquals(1002L, out.first().timestamp); assertEquals(3L, out.last().timestamp)
    }
    @Test fun emptyListIsSupported() { assertTrue(WalletRequestReadPolicy.retain(emptyList()).isEmpty()) }
    @Test fun pendingQueueDoesNotRewriteMoneyOrIdentity() {
        val r = row("x").copy(driverPhone = "local-fixture", slipUrl = "fixture-slip", processedById = "staff-fixture")
        assertEquals(r, WalletRequestReadPolicy.reconcile(emptyList(), listOf(r)).single())
    }
    @Test fun blankDocumentIdFailsInsteadOfMergingUnrelatedRows() {
        expectFailure { WalletRequestReadPolicy.retain(listOf(row(""))) }
    }
    @Test fun nonPendingQueueResponseFailsClosed() {
        expectFailure { WalletRequestReadPolicy.reconcile(emptyList(), listOf(row("x", status = "completed"))) }
    }
    @Test fun journalPreservesCreateArrivingDuringSnapshot() {
        val j = WalletRequestReadPolicy.ReadJournal(); j.begin(); j.record("new", row("new"))
        assertEquals("new", j.finish(emptyList()).single().id)
    }
    @Test fun journalPreservesDeleteArrivingDuringSnapshot() {
        val j = WalletRequestReadPolicy.ReadJournal(); j.begin(); j.record("gone", null)
        assertTrue(j.finish(listOf(row("gone"))).isEmpty())
    }
    @Test fun journalDoesNotResurrectApprovedPending() {
        val j = WalletRequestReadPolicy.ReadJournal(); j.begin(); j.record("x", row("x", status = "completed"))
        assertEquals("completed", j.finish(listOf(row("x"))).single().status)
    }
    @Test fun journalLastEventWins() {
        val j = WalletRequestReadPolicy.ReadJournal(); j.begin(); j.record("x", row("x")); j.record("x", null)
        assertTrue(j.finish(emptyList()).isEmpty())
    }
    @Test fun journalDoesNotRetainOldTombstonesAcrossReads() {
        val j = WalletRequestReadPolicy.ReadJournal(); j.begin(); j.record("x", null); j.finish(emptyList()); j.begin()
        assertEquals("x", j.finish(listOf(row("x"))).single().id)
    }
    @Test fun abortDoesNotLeakEventsIntoNextRead() {
        val j = WalletRequestReadPolicy.ReadJournal(); j.begin(); j.record("x", row("x")); j.abort(); j.begin()
        assertTrue(j.finish(emptyList()).isEmpty())
    }
    @Test fun journalOutsideReadDoesNotOverrideNextServerSnapshot() {
        val j = WalletRequestReadPolicy.ReadJournal(); j.record("x", row("x")); j.begin()
        assertTrue(j.finish(emptyList()).isEmpty())
    }
    @Test fun pagingReadsAllTwoThousandFiveHundredAndOneRows() = runBlocking {
        val source = (1..2501).map { row("p$it") }; var calls = 0
        val out = WalletRequestReadPolicy.readAll<TopUpRecord>(100, { it.id }) { cursor ->
            calls++; source.drop(if (cursor == null) 0 else source.indexOfFirst { it.id == cursor } + 1).take(100)
        }
        assertEquals(source, out); assertEquals(26, calls)
    }
    @Test fun exactMultipleRequiresFinalEmptyPage() = runBlocking {
        val source = (1..200).map { row("p$it") }; var calls = 0
        val out = WalletRequestReadPolicy.readAll<TopUpRecord>(100, { it.id }) { cursor ->
            calls++; source.drop(if (cursor == null) 0 else source.indexOfFirst { it.id == cursor } + 1).take(100)
        }
        assertEquals(200, out.size); assertEquals(3, calls)
    }
    @Test fun failedSecondPageIsNotReturnedAsPartialSuccess() {
        expectFailure { runBlocking {
            WalletRequestReadPolicy.readAll<TopUpRecord>(2, { it.id }) { cursor ->
                if (cursor == null) listOf(row("1"), row("2")) else error("simulated network failure")
            }
        } }
    }
    @Test fun repeatedCursorStopsInsteadOfInfiniteLoop() {
        expectFailure { runBlocking {
            WalletRequestReadPolicy.readAll<TopUpRecord>(2, { it.id }) { listOf(row("1"), row("2")) }
        } }
    }
    @Test fun blankPagingIdFails() {
        expectFailure { runBlocking { WalletRequestReadPolicy.readAll<TopUpRecord>(2, { it.id }) { listOf(row("")) } } }
    }
    @Test fun cancelPropagates() {
        try { runBlocking { WalletRequestReadPolicy.readAll<TopUpRecord>(2, { it.id }) { throw CancellationException("cancel") } }; fail("Cancellation lost") }
        catch (_: CancellationException) { }
    }
    @Test fun emptyFirstPageSucceeds() = runBlocking {
        assertTrue(WalletRequestReadPolicy.readAll<TopUpRecord>(100, { it.id }) { emptyList() }.isEmpty())
    }
    @Test fun overlappingPagesDeduplicateByDocumentId() = runBlocking {
        var page = 0
        val out = WalletRequestReadPolicy.readAll<TopUpRecord>(2, { it.id }) {
            when (page++) { 0 -> listOf(row("a"), row("b")); 1 -> listOf(row("b"), row("c")); else -> emptyList() }
        }
        assertEquals(listOf("a", "b", "c"), out.map { it.id })
    }
    private fun expectFailure(block: () -> Unit) {
        var failed = false
        try { block() } catch (_: Exception) { failed = true }
        assertTrue("Expected failure was silently treated as success", failed)
    }
}
