package com.chris.mingalarpar.ui.screens.driver.dispatch

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.chris.mingalarpar.ui.theme.PrimaryColor

// Exact isolated Mic action: this composable has no Contact/phone-book action.
@Composable
fun DispatchAudioRecorder(
    isRecording: Boolean,
    hasRecordedAudio: Boolean,
    recordingTimeLeft: Int,
    onRecordClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(if (isRecording) Color.Red else Color(0xFFEEEEEE))
                .clickable { onRecordClick() }
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Mic,
                    contentDescription = "Mic",
                    tint = if (isRecording) Color.White else PrimaryColor
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (isRecording) {
                        "အသံဖမ်းနေပါသည်... ရပ်ရန် ထပ်နှိပ်ပါ (${recordingTimeLeft}s)"
                    } else {
                        "အသံဖမ်းရန် နှိပ်ပါ *"
                    },
                    fontWeight = FontWeight.Bold,
                    color = if (isRecording) Color.White else PrimaryColor
                )
            }
        }

        if (hasRecordedAudio) {
            Spacer(Modifier.width(12.dp))
            Icon(
                Icons.Default.CheckCircle,
                contentDescription = "Recorded",
                tint = Color(0xFF4CAF50)
            )
        }
    }
}
