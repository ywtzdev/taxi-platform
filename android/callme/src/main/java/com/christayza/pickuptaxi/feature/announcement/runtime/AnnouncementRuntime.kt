package com.christayza.pickuptaxi.feature.announcement.runtime

import android.content.Context
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.taxi.core.feature.announcement.model.Announcement
import com.christayza.pickuptaxi.feature.announcement.service.AnnouncementPlaybackService
import com.christayza.pickuptaxi.utils.AppRealtimeHub
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.SessionEventGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

object AnnouncementRuntime {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)
    private val lock = Any()
    private var subscription: AppRealtimeHub.Subscription? = null
    private var boundEpoch: String? = null

    fun start(context: Context) {
        val epoch = SessionEventGate.snapshot()?.epoch.orEmpty()
        val app = context.applicationContext
        synchronized(lock) {
            if (subscription != null && boundEpoch == epoch) return
            runCatching { subscription?.close() }
            subscription = null
            boundEpoch = null
            runCatching {
                val channel = "databases.${AppwriteClient.DATABASE_ID}.collections.AnnouncementV1.documents"
                subscription = AppRealtimeHub.subscribe(channel) { event ->
                    if (!SessionEventGate.canHearAnnouncements()) return@subscribe
                    @Suppress("UNCHECKED_CAST")
                    val payload = event.payload as? Map<String, Any?> ?: return@subscribe
                    val map = payload.entries.associate { entry ->
                        entry.key to entry.value?.toString().orEmpty()
                    }.toMutableMap()
                    if (map["announcementId"].isNullOrBlank()) map["announcementId"] = map["\$id"].orEmpty()
                    handle(app, Announcement.fromStringMap(map))
                }
                boundEpoch = epoch
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            runCatching { subscription?.close() }
            subscription = null
            boundEpoch = null
        }
    }

    fun catchUp(context: Context) {
        if (!SessionEventGate.canHearAnnouncements()) return
        val expected = SessionEventGate.snapshot()?.epoch ?: return
        val app = context.applicationContext
        scope.launch {
            runCatching { V39BusinessApi.call("ANNOUNCEMENT_LIST", JSONObject().put("limit", 50), expectedSessionEpoch = expected) }
                .onSuccess { result ->
                    if (!SessionEventGate.isCurrent(expected) || !SessionEventGate.canHearAnnouncements()) return@onSuccess
                    val array = result.optJSONArray("announcements") ?: JSONArray()
                    val items = (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(Announcement::fromJson) }
                    AnnouncementPlaybackService.reconcile(app, items.map { it.id }.toSet())
                    items.sortedBy { it.broadcastSequence }.forEach { handle(app, it) }
                }
        }
    }

    fun handlePush(context: Context, data: Map<String, String>) {
        handle(context.applicationContext, Announcement.fromStringMap(data))
    }

    private fun handle(context: Context, announcement: Announcement) {
        if (!SessionEventGate.canHearAnnouncements() || announcement.id.isBlank()) return
        if (announcement.status.equals("DELETED", ignoreCase = true)) {
            AnnouncementPlaybackService.delete(context, announcement.id)
        } else if (announcement.active && announcement.audioUrl.isNotBlank()) {
            AnnouncementPlaybackService.enqueue(context, announcement)
        }
    }
}
