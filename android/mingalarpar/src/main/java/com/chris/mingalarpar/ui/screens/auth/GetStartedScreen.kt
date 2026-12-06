package com.chris.mingalarpar.ui.screens.auth

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.R
import com.chris.mingalarpar.ui.theme.MPBrand

@Composable
fun GetStartedScreen(
    onBack: () -> Unit,
    onCreateAccount: () -> Unit,
    onLogin: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MPBrand.Background)
            .navigationBarsPadding()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(.47f)
                .background(MPBrand.Navy)
        ) {
            Image(
                painter = painterResource(R.drawable.mingalarpar_city_taxi_hero),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                MPBrand.Navy.copy(alpha = .58f),
                                Color.Transparent,
                                MPBrand.Navy.copy(alpha = .76f)
                            )
                        )
                    )
            )
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(start = 14.dp, top = 10.dp)
                    .size(44.dp)
                    .background(MPBrand.Navy.copy(alpha = .72f), CircleShape)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = com.chris.mingalarpar.utils.AppText.t("Back", "နောက်သို့"),
                    tint = MPBrand.White
                )
            }
            Image(
                painter = painterResource(R.drawable.mingalarpar_logo_master),
                contentDescription = "Mingalar Par Taxi Group",
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 8.dp, end = 14.dp)
                    .size(76.dp),
                contentScale = ContentScale.Fit
            )
            Text(
                text = "Your Ride, Your Way",
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(horizontal = 22.dp, vertical = 20.dp),
                color = MPBrand.White,
                fontSize = 25.sp,
                fontWeight = FontWeight.Black
            )
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(.53f),
            color = MPBrand.Background,
            shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
            shadowElevation = 12.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "Find Your Ride\nAnywhere, Anytime",
                        color = MPBrand.Navy,
                        fontSize = 24.sp,
                        lineHeight = 30.sp,
                        fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Quick  •  Easy  •  Secure",
                        color = MPBrand.Muted,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = .35.sp
                    )
                }

                Spacer(Modifier.height(14.dp))

                Column(modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = onCreateAccount,
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        shape = RoundedCornerShape(27.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MPBrand.Gold,
                            contentColor = MPBrand.Navy
                        )
                    ) {
                        Text(com.chris.mingalarpar.utils.AppText.t("Create Account", "အကောင့်ဖန်တီးရန်"), fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = onLogin,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        shape = RoundedCornerShape(26.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MPBrand.Navy,
                            contentColor = MPBrand.White
                        )
                    ) {
                        Text(com.chris.mingalarpar.utils.AppText.t("Login", "အကောင့်ဝင်မည်"), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(10.dp))
                    WelcomeContactUsSection()
                }
            }
        }
    }
}
