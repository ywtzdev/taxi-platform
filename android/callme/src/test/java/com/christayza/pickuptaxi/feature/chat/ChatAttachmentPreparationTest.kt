package com.christayza.pickuptaxi.feature.chat

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ChatAttachmentPreparationTest {
    @Test fun failedAudioUploadCannotReachMessageCreation()=runBlocking {
        var messageCreated=false
        try {ChatAttachmentPreparation.prepare("","audio",{}) { _,_ -> error("upload failed") };messageCreated=true}
        catch(_:IllegalStateException){}
        assertFalse(messageCreated)
    }
    @Test fun emptyUploadUrlIsNotAccepted()=runBlocking {
        try {ChatAttachmentPreparation.prepare("image","",{}) { _,_ -> "" };fail()}
        catch(_:IllegalStateException){}
    }
    @Test fun textOnlyMessageMakesNoUploadRequests()=runBlocking {
        var uploads=0
        val result=ChatAttachmentPreparation.prepare("","",{}) { _,_ -> uploads++;"unexpected" }
        assertEquals(0,uploads);assertEquals("",result.image);assertEquals("",result.audio)
    }
    @Test fun bothAttachmentsPreserveOrderAndReturnedUrls()=runBlocking {
        val uploaded=mutableListOf<String>()
        val result=ChatAttachmentPreparation.prepare("img","clip",{}) { kind,payload -> uploaded.add("$kind:$payload");"https://example.test/$kind" }
        assertEquals(listOf("image:img","audio:clip"),uploaded)
        assertEquals("https://example.test/image",result.image);assertEquals("https://example.test/audio",result.audio)
    }
    @Test fun logoutDuringUploadBlocksContinuation()=runBlocking {
        var current=true;var created=false
        try {ChatAttachmentPreparation.prepare("img","audio",{check(current)}) { _,_ -> current=false;"https://example.test/image" };created=true}
        catch(_:IllegalStateException){}
        assertFalse(created)
    }
}
