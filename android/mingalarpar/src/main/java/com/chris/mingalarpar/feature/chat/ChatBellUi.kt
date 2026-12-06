package com.chris.mingalarpar.feature.chat

import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.chris.mingalarpar.ui.theme.CustomerAwarePrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

object ChatBellCoordinator {
    suspend fun ring(category: String, channelId: String): String {
        val response = V39BusinessApi.call(
            action = "CHAT_BELL_V1",
            payload = JSONObject()
                .put("chatCategory", category)
                .put("channelId", channelId)
        )
        check(response.optBoolean("chatBellV1")) { "Bell backend is not ready" }
        return "သတိပေးချက် ပို့ပြီးပါပြီ။"
    }
}

@Composable
fun ChatBellButton(category: String, channelId: String) {
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var busy by remember(category, channelId) { mutableStateOf(false) }
    IconButton(
        enabled = !busy && channelId.isNotBlank(),
        onClick = {
            if (busy || channelId.isBlank()) return@IconButton
            busy = true
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { ChatBellCoordinator.ring(category, channelId) }
                }
                Toast.makeText(
                    context,
                    result.getOrElse { it.message ?: "Bell သတိပေးချက် ပို့မရပါ။" },
                    Toast.LENGTH_SHORT
                ).show()
                busy = false
            }
        }
    ) {
        Icon(Icons.Default.NotificationsActive, contentDescription = "Message reminder", tint = CustomerAwarePrimary)
    }
}
