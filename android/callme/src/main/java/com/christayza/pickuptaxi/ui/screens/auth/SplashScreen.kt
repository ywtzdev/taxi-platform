package com.christayza.pickuptaxi.ui.screens.auth

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.christayza.pickuptaxi.R
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private const val LOGO_ASPECT_RATIO = 800f / 540f

@Composable
fun SplashScreen(
    isTimeout: Boolean = false,
    errorMsg: String = ""
) {
    val logoAlpha = remember { Animatable(0f) }
    val logoScale = remember { Animatable(0.94f) }

    LaunchedEffect(Unit) {
        coroutineScope {
            launch {
                logoAlpha.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = 360,
                        easing = FastOutSlowInEasing
                    )
                )
            }
            launch {
                logoScale.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = 480,
                        easing = FastOutSlowInEasing
                    )
                )
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AuthBrandBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painter = painterResource(
                    R.drawable.callmetaxi_mark
                ),
                contentDescription = "Call Me Taxi",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth(0.84f)
                    .widthIn(max = 380.dp)
                    .aspectRatio(LOGO_ASPECT_RATIO)
                    .alpha(logoAlpha.value)
                    .graphicsLayer {
                        scaleX = logoScale.value
                        scaleY = logoScale.value
                    }
            )

            Spacer(Modifier.height(10.dp))

            Text(
                text = "CALL ME TAXI",
                color = AuthBrandMilk,
                fontSize = 30.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 2.sp
            )

            Spacer(Modifier.height(22.dp))

            if (isTimeout || errorMsg.isNotBlank()) {
                Text(
                    text = errorMsg.ifBlank {
                        "အင်တာနက်ချိတ်ဆက်မှုကို စစ်ဆေးပါ။"
                    },
                    color = AuthBrandMilk,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .width(126.dp)
                        .height(4.dp),
                    color = AuthBrandMilk,
                    trackColor = AuthBrandMilk.copy(
                        alpha = 0.14f
                    )
                )

                Spacer(Modifier.height(12.dp))

                Text(
                    text = "ဆာဗာချိတ်ဆက်နေပါသည်…",
                    color = AuthBrandMilk.copy(alpha = 0.68f),
                    fontSize = 13.sp
                )
            }
        }

        Text(
            text = "Fast • Safe • Secure",
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 22.dp),
            color = AuthBrandMilk.copy(alpha = 0.58f),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.2.sp
        )
    }
}
