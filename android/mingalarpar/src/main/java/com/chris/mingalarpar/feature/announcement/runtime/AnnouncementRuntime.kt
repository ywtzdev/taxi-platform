package com.chris.mingalarpar.feature.announcement.runtime

import android.content.Context
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.taxi.core.feature.announcement.model.Announcement
import com.chris.mingalarpar.feature.announcement.service.AnnouncementPlaybackService
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.SessionEventGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

object AnnouncementRuntime {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)
    private var subscription: com.chris.mingalarpar.utils.AppRealtimeHub.Subscription? = null
    private var ownerEpoch = ""

    @Synchronized fun start(context: Context) {
        if (!SessionEventGate.canHearAnnouncements()) return
        val epoch = SessionEventGate.snapshot()?.epoch ?: return
        if (ownerEpoch == epoch && subscription != null) return
        stop(context)
        ownerEpoch = epoch
        val app = context.applicationContext
        val channel = "databases.${AppwriteClient.DATABASE_ID}.collections.AnnouncementV1.documents"
        subscription = com.chris.mingalarpar.utils.AppRealtimeHub.subscribe(channel) { event ->
            if (!SessionEventGate.isCurrent(epoch) || !SessionEventGate.canHearAnnouncements()) return@subscribe
            @Suppress("UNCHECKED_CAST")
            val payload = event.payload as? Map<String, Any?> ?: return@subscribe
            val map = payload.entries.associate { it.key to it.value?.toString().orEmpty() }.toMutableMap()
            if (map["announcementId"].isNullOrBlank()) map["announcementId"] = map["\$id"].orEmpty()
            handle(app, Announcement.fromStringMap(map))
        }
        catchUp(app)
    }

    @Synchronized fun stop(context: Context) {
        subscription?.close(); subscription = null; ownerEpoch = ""
        com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.reset()
        AnnouncementPlaybackService.stopSafely(context)
    }

    fun catchUp(context: Context) {
        if (!SessionEventGate.canHearAnnouncements()) return
        val app = context.applicationContext
        val epoch = SessionEventGate.snapshot()?.epoch ?: return
        scope.launch {
            runCatching { V39BusinessApi.call("ANNOUNCEMENT_LIST", JSONObject().put("limit", 50), expectedSessionEpoch = epoch) }
                .onSuccess { result ->
                    if (!SessionEventGate.isCurrent(epoch) || !SessionEventGate.canHearAnnouncements()) return@onSuccess
                    val array = result.optJSONArray("announcements") ?: JSONArray()
                    val items = (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(Announcement::fromJson) }
                    AnnouncementPlaybackService.reconcile(app, items.map { it.id }.toSet())
                    items.sortedBy { it.broadcastSequence }.forEach { handle(app, it) }
                }
        }
    }

    fun handlePush(context: Context, data: Map<String, String>) {
        if (!SessionEventGate.canHearAnnouncements()) return
        val item = Announcement.fromStringMap(data)
        if (item.status.equals("DELETED", ignoreCase = true)) handle(context.applicationContext, item)
        // FCM carries a small recipient-scoped event; fetch full text/audio from the authenticated list.
        catchUp(context.applicationContext)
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
