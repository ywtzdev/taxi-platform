package com.christayza.pickuptaxi.feature.announcement.audio

import com.taxi.core.feature.announcement.model.Announcement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.feature.announcement.audio.AnnouncementQueuePolicy

class AnnouncementQueuePolicyTest {
    private fun a(id:String, rev:Int, seq:Long, status:String="ACTIVE") = Announcement(id,"f","https://x",60_000L,"audio/mp4","a".repeat(64),"","1","Admin","Admin",1L,rev,seq,seq,rev-1,status,0L)

    @Test fun fifoAndRevisionDedupe() {
        val got = AnnouncementQueuePolicy.ordered(listOf(a("b",1,20), a("a",2,15), a("a",2,15), a("x",1,1,"DELETED")))
        assertEquals(listOf("a:2","b:1"), got.map { it.playbackKey })
    }

    @Test fun playedRevisionIsSkippedButRepeatIsAccepted() {
        assertFalse(AnnouncementQueuePolicy.shouldAccept(setOf("a:1"), a("a",1,1)))
        assertTrue(AnnouncementQueuePolicy.shouldAccept(setOf("a:1"), a("a",2,2)))
    }
}
