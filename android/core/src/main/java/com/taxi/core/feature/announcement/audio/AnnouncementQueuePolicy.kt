package com.taxi.core.feature.announcement.audio

import com.taxi.core.feature.announcement.model.Announcement

object AnnouncementQueuePolicy {
    fun playbackKey(id: String, revision: Int): String = "$id:$revision"

    fun ordered(items: Collection<Announcement>): List<Announcement> =
        items.filter { it.active }
            .distinctBy { it.playbackKey }
            .sortedWith(compareBy<Announcement> { it.broadcastSequence }.thenBy { it.broadcastRevision })

    fun shouldAccept(playedKeys: Set<String>, item: Announcement): Boolean =
        item.active && item.id.isNotBlank() && item.audioUrl.isNotBlank() && item.playbackKey !in playedKeys
}
