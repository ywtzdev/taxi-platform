package com.christayza.pickuptaxi.ui.screens.auth

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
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

@Composable
fun WelcomeScreen(
    onLogin: () -> Unit,
    onRegister: () -> Unit
) {
    val contentAlpha = remember { Animatable(0f) }
    val contentOffset = remember { Animatable(22f) }

    LaunchedEffect(Unit) {
        coroutineScope {
            launch { contentAlpha.animateTo(1f, tween(420)) }
            launch {
                contentOffset.animateTo(
                    0f,
                    tween(durationMillis = 520, easing = FastOutSlowInEasing)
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
    ) {
        TextButton(
            onClick = onLogin,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 8.dp, end = 12.dp)
        ) {
            Text(
                text = "Login ဝင်ရန်",
                color = AuthBrandMilk,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(
                        painter = painterResource(R.drawable.callmetaxi_welcome_full_mark),
                        contentDescription = "Call Me Taxi",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth(0.72f)
                            .widthIn(max = 420.dp)
                            .alpha(contentAlpha.value)
                            .graphicsLayer { translationY = contentOffset.value }
                    )

                    Spacer(Modifier.height(8.dp))

                    Text(
                        text = "CALL ME TAXI",
                        color = AuthBrandMilk,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 2.sp
                    )
                }
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 620.dp)
                    .graphicsLayer { translationY = contentOffset.value }
                    .alpha(contentAlpha.value),
                color = AuthBrandBlack,
                shape = RoundedCornerShape(topStart = 34.dp, topEnd = 34.dp),
                shadowElevation = 0.dp // CALLMETAXI_CUSTOMER_CONTRACT_ROOTFIX_V2_LOCAL_V1 — WELCOME_DARK_BRAND
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(start = 26.dp, end = 26.dp, top = 20.dp, bottom = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = "မြန်ဆန် • လုံခြုံ • ယုံကြည်စိတ်ချ",
                        color = AuthBrandNavy,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold,
                        textAlign = TextAlign.Center
                    )

                    Spacer(Modifier.height(8.dp))

                    Text(
                        text = "Call Me Taxi နှင့် သင့်ခရီးတိုင်းကို\nအဆင်ပြေစွာ စတင်လိုက်ပါ။",
                        color = AuthBrandMuted,
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                        textAlign = TextAlign.Center
                    )

                    Spacer(Modifier.height(18.dp))

                    Button(
                        onClick = onRegister,
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AuthBrandNavy,
                            contentColor = AuthBrandMilk
                        )
                    ) {
                        Text(
                            text = "Get Started",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Spacer(Modifier.height(12.dp))

                    OutlinedButton(
                        onClick = onLogin,
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.5.dp, AuthBrandNavy),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = AuthBrandNavy
                        )
                    ) {
                        Text(
                            text = "Login",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Spacer(Modifier.height(12.dp))

                    WelcomeContactUsSection()

                    Spacer(Modifier.height(10.dp))

                    Text(
                        text = "24/7 Taxi Service",
                        color = AuthBrandNavy.copy(alpha = 0.52f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.8.sp
                    )
                }
            }
        }
    }
}
