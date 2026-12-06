package com.christayza.pickuptaxi.feature.announcement.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.christayza.pickuptaxi.feature.announcement.audio.GlobalAudioCoordinator

@Composable
fun AnnouncementBannerHost(modifier: Modifier = Modifier) {
    val state by GlobalAudioCoordinator.playback.collectAsState()
    val current = state ?: return
    val item = current.announcement
    val fraction = if (item.audioDurationMs > 0L) (current.progressMs.toFloat() / item.audioDurationMs.toFloat()).coerceIn(0f, 1f) else 0f
    Surface(modifier = modifier.fillMaxWidth(), tonalElevation = 6.dp, color = Color(0xFFFFF3E0)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("အသိပေးချက် ကြေညာခြင်း", fontWeight = FontWeight.ExtraBold, color = Color(0xFFC62828))
            if (item.text.isNotBlank()) Text(item.text, maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        }
    }
}
