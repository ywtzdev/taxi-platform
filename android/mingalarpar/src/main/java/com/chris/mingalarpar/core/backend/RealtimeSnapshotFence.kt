package com.chris.mingalarpar.core.backend

/** A slow HTTP snapshot must not erase/revert a newer realtime mutation or deletion. */
class RealtimeSnapshotFence {
    private var revision=0L
    private val changed=mutableMapOf<String,Long>()
    @Synchronized fun capture():Long=revision
    @Synchronized fun live(id:String,apply:()->Unit) {changed[id]=++revision;apply()}
    @Synchronized fun merge(readStartedAt:Long,apply:((String)->Boolean)->Unit) {
        apply { id -> (changed[id]?:0L)<=readStartedAt }
    }
}
