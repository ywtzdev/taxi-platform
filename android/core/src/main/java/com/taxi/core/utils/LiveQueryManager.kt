package com.taxi.core.utils

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object LiveQueryManager {
    private val _onReconnectSuccess = MutableStateFlow(0L)
    val onReconnectSuccess: StateFlow<Long> = _onReconnectSuccess.asStateFlow()

    fun init(context: Context) {
        // Appwrite Realtime handles its own WebSocket reconnection.
    }

    fun onConnectionStateChanged(isConnected: Boolean) {
        if (isConnected) {
            _onReconnectSuccess.value = System.currentTimeMillis()
        }
    }
}