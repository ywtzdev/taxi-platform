package com.chris.mingalarpar.ui.screens.finance

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.chris.mingalarpar.ui.components.media.Base64ImageLoadState
import com.chris.mingalarpar.ui.components.media.rememberBase64ImageState

@Composable
fun FullScreenImageDialog(imageUrl: String, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.9f))
                .clickable { onDismiss() },
            contentAlignment = Alignment.Center
        ) {
            if (imageUrl.isNotEmpty()) {
                if (imageUrl.startsWith("http")) {
                    AsyncImage(
                        model = imageUrl,
                        contentDescription = com.chris.mingalarpar.utils.AppText.t("Full Slip", "ပြေစာအပြည့်"),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        contentScale = ContentScale.Fit
                    )
                } else {
                    when (val imageState = rememberBase64ImageState(imageUrl)) {
                        Base64ImageLoadState.Loading -> {
                            CircularProgressIndicator(color = Color.White)
                        }
                        is Base64ImageLoadState.Ready -> {
                            Image(
                                bitmap = imageState.bitmap,
                                contentDescription = com.chris.mingalarpar.utils.AppText.t("Full Slip", "ပြေစာအပြည့်"),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(16.dp),
                                contentScale = ContentScale.Fit
                            )
                        }
                        Base64ImageLoadState.Empty, Base64ImageLoadState.Error -> {
                            Text(com.chris.mingalarpar.utils.AppText.t("Unable to display image", "ပုံဖော်ပြ၍မရပါ"), color = Color.White)
                        }
                    }
                }
            } else {
                Text("ပုံဖော်ပြ၍မရပါ", color = Color.White)
            }

            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(16.dp)
            ) {
                Icon(Icons.Default.Cancel, contentDescription = com.chris.mingalarpar.utils.AppText.t("Close", "ပိတ်မည်"), tint = Color.White, modifier = Modifier.size(36.dp))
            }
        }
    }
}