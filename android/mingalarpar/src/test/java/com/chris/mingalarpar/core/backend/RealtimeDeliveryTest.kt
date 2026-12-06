package com.chris.mingalarpar.core.backend

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class RealtimeDeliveryTest {
    @Test fun slowConsumerPreservesCreateUpdateDeleteOrder() = runBlocking {
        val gate=CompletableDeferred<Unit>(); val first=CompletableDeferred<Unit>(); val done=CompletableDeferred<Unit>()
        val seen=mutableListOf<String>()
        val inbox=OrderedRealtimeInbox(this) { frame ->
            if(frame=="create") {first.complete(Unit);gate.await()}
            seen.add(frame);if(frame=="delete")done.complete(Unit)
        }
        assertTrue(inbox.offer("create"));first.await()
        assertTrue(inbox.offer("update"));assertTrue(inbox.offer("delete"))
        yield();assertTrue(seen.isEmpty());gate.complete(Unit)
        withTimeout(2000){done.await()};assertEquals(listOf("create","update","delete"),seen);inbox.close()
    }
    @Test fun overflowIsExplicitAndClosedInboxRejectsOldSocketFrames() = runBlocking {
        val inbox=OrderedRealtimeInbox(this,1) { error("closed before processing") }
        assertTrue(inbox.offer("one"));assertFalse(inbox.offer("two"))
        inbox.close();assertFalse(inbox.offer("old-account"))
    }
    @Test fun queuedTextHasAMemoryBound() = runBlocking {
        val inbox=OrderedRealtimeInbox(this) {}
        assertFalse(inbox.offer("x".repeat(2*1024*1024+1)));assertTrue(inbox.offer("small"));inbox.close()
    }
    @Test fun lateSnapshotCannotEraseNewOrderOrResurrectDeletedOne() {
        val fence=RealtimeSnapshotFence();val rows=mutableMapOf("old" to "pending")
        val read=fence.capture()
        fence.live("new") {rows["new"]="pending"}
        fence.live("old") {rows.remove("old")}
        fence.merge(read) { unchanged ->
            if(unchanged("old"))rows["old"]="pending"
            rows.keys.removeAll{it!="old"&&unchanged(it)}
        }
        assertEquals(mapOf("new" to "pending"),rows)
    }
    @Test fun lateSnapshotCannotRevertStatusAndNewReadCanRecover() {
        val fence=RealtimeSnapshotFence();var status="pending";val read=fence.capture()
        fence.live("ride") {status="accepted"}
        fence.merge(read) { if(it("ride"))status="pending" }
        assertEquals("accepted",status)
        fence.merge(fence.capture()) { if(it("ride"))status="completed" }
        assertEquals("completed",status)
    }
}
