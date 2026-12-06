package com.christayza.pickuptaxi.feature.chat

/** A failed requested upload cannot silently become a successfully sent empty attachment. */
internal object ChatAttachmentPreparation {
    data class Prepared(val image: String,val audio: String)
    suspend fun prepare(image: String,audio: String,checkSession: () -> Unit,
                        upload: suspend (String,String) -> String): Prepared {
        suspend fun one(kind: String,payload: String): String {
            checkSession()
            if(payload.isEmpty())return ""
            val url=upload(kind,payload)
            checkSession()
            check(url.isNotBlank()) { "CHAT_ATTACHMENT_UPLOAD_EMPTY" }
            return url
        }
        val imageUrl=one("image",image);val audioUrl=one("audio",audio)
        checkSession()
        return Prepared(imageUrl,audioUrl)
    }
}
