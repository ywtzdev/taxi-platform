package com.chris.mingalarpar.ui.screens.auth

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.R
import com.chris.mingalarpar.ui.theme.MPBrand

private val LoadingPosterTopEdge = Color(0xFF000D42)
private val LoadingPosterBottomEdge = Color(0xFF001443)

@Composable
fun SplashScreen(
    isTimeout: Boolean = false,
    errorMsg: String = ""
) {
    // FillWidth preserves the supplied 720x1280 artwork's aspect ratio and keeps
    // every phone number visible. Matching edge colors extend the poster across
    // taller devices without stretching, cropping, or re-encoding the source.
    AuthScreenSystemBars(
        statusBarColor = LoadingPosterTopEdge,
        navigationBarColor = LoadingPosterBottomEdge
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        LoadingPosterTopEdge,
                        LoadingPosterBottomEdge
                    )
                )
            )
    ) {
        Image(
            painter = painterResource(R.drawable.mingalarpar_loading_page),
            contentDescription = "Mingalar Par Taxi Group",
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.FillWidth
        )

        if (isTimeout || errorMsg.isNotBlank()) {
            Text(
                text = errorMsg.ifBlank { "Connection unavailable. Please try again." },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .background(Color.Black.copy(alpha = .72f))
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                color = Color.White,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 12.dp)
                    .width(136.dp)
                    .height(4.dp),
                color = MPBrand.Gold,
                trackColor = Color.White.copy(alpha = .24f)
            )
        }
    }
}
