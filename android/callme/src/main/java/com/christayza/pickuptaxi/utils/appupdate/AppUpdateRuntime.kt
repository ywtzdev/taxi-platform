package com.christayza.pickuptaxi.utils.appupdate

import android.content.Context

object AppUpdateRuntime {
    @Volatile
    private var manager: AppUpdateManager? = null

    fun get(context: Context): AppUpdateManager {
        manager?.let { return it }
        return synchronized(this) {
            manager ?: AppUpdateManager(context.applicationContext).also {
                manager = it
            }
        }
    }
}
