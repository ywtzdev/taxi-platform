package com.taxi.core.feature.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.taxi.core.models.ChatMessage
import com.taxi.core.session.Session
import com.taxi.core.sync.Sync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** messages contains only intersecting timeline rows, after initial bottom positioning. */
@Composable
fun ObserveChatRead(category: String, channel: String, messages: List<ChatMessage>, staff: Boolean,
                    expectedEpoch: String) {
    val owner = LocalLifecycleOwner.current
    var resumed by remember(owner) { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    val foreground by Sync.isForeground.collectAsState()
    val epoch by Session.sessionEpoch.collectAsState()
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, _ -> resumed = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(category, channel, messages, staff, resumed, foreground, epoch, expectedEpoch) {
        if (!resumed || !foreground || epoch.isBlank() || epoch != expectedEpoch || messages.isEmpty()) return@LaunchedEffect
        // Each failure is caught inside the loop: unchanged viewport data must still retry.
        while (isActive && Session.isCurrent(epoch) && Sync.isForeground.value) {
            try {
                withContext(Dispatchers.IO) {
                    ChatReadCoordinator.viewed(category, channel, messages, staff, expectedEpoch = epoch)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                android.util.Log.w("ChatReadObserver", "Read acknowledgement pending", failure)
            }
            if (category !in setOf("support_chats", "private_messages")) break
            val stamp = Session.snapshot() ?: break
            if (stamp.epoch != epoch) break
            val needsRetry = messages.any {
                !it.isRead && it.documentId.isNotBlank() && !it.type.equals("chat_bell", ignoreCase = true) &&
                    ChatReadPolicy.incoming(it, category, channel, stamp.userId, stamp.phone, staff) &&
                    !ChatReadState.isRead(stamp.phone, category, channel, it, staff)
            }
            if (!needsRetry && (category != "support_chats" || ChatReadState.pending(stamp.phone)[channel].isNullOrEmpty())) break
            delay(15_000L)
        }
    }
}
