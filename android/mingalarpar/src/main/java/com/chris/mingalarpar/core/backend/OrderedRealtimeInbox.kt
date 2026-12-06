package com.chris.mingalarpar.core.backend

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** Preserve wire order. Overload closes/reconnects the socket rather than dropping an order. */
internal class OrderedRealtimeInbox(scope: CoroutineScope, capacity: Int=128, consume: suspend (String)->Unit) {
    private val queuedChars=AtomicInteger()
    private val channel=Channel<String>(capacity)
    private val worker=scope.launch {
        for(text in channel) {queuedChars.addAndGet(-text.length);consume(text)}
    }
    fun offer(text:String):Boolean {
        if(queuedChars.addAndGet(text.length)>2*1024*1024) {queuedChars.addAndGet(-text.length);return false}
        if(channel.trySend(text).isSuccess)return true
        queuedChars.addAndGet(-text.length);return false
    }
    fun close() {channel.cancel();worker.cancel()}
}
