package com.chris.mingalarpar.utils

import android.util.Log

object FCMUtils {
    /**
     * Push delivery is owned by callmetaxi-push-events-v2, which is triggered
     * by Appwrite database events. Keeping this compatibility method avoids
     * changing confirmed business flows while preventing client-side fanout.
     */
    fun sendNotification(targetToken: String, title: String, body: String) {
        Log.d(
            "FCMUtils",
            "Server event push owns delivery " +
                "(${targetToken.length} token chars, ${title.length} title chars, " +
                "${body.length} body chars)"
        )
    }
}
