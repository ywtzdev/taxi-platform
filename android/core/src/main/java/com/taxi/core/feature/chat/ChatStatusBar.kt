package com.taxi.core.feature.chat

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.taxi.core.sync.Sync

@Composable
fun ChatStatusBar(loading: Boolean, error: String?, latest: Boolean? = null, onRetry: (() -> Unit)? = null, onToggle: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        when {
            error != null -> TextButton(onClick = { if (onRetry != null) onRetry() else Sync.requestFullRefresh("MANUAL_REFRESH", false) }) {
                Text("စာများတင်မရသေးပါ — Retry")
            }
            loading -> Text("စာများဖတ်ယူနေသည်…", modifier = Modifier.padding(8.dp))
            else -> Spacer(Modifier.width(1.dp))
        }
        if (latest != null && onToggle != null) TextButton(onClick = onToggle) {
            Text(if (latest) "Sort: Latest ↓" else "Sort: Earliest ↑")
        }
    }
}
