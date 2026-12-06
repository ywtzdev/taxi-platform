package com.christayza.pickuptaxi.ui.screens.auth

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.christayza.pickuptaxi.R

private val AccountBlack = Color(0xFF080808)
private val AccountMilk = Color(0xFFF4F0E7)
private val AccountLine = Color(0xFF3A3A3A)

@Composable
fun AccountTypeScreen(
    onCustomer: () -> Unit,
    onDriver: () -> Unit,
    onBack: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AccountBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.align(Alignment.TopStart).padding(start = 12.dp, top = 8.dp)
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = AccountMilk)
        }

        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painter = painterResource(R.drawable.callmetaxi_mark),
                contentDescription = "Call Me Taxi",
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(154.dp).clip(RoundedCornerShape(28.dp))
            )
            Spacer(Modifier.height(12.dp))
            Text(
                "CALL ME TAXI",
                color = AccountMilk,
                fontSize = 27.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.7.sp
            )
            Spacer(Modifier.height(30.dp))
            Text("Get Started", color = AccountMilk, fontSize = 30.sp, fontWeight = FontWeight.Black)
            Spacer(Modifier.height(24.dp))

            Button(
                onClick = onCustomer,
                modifier = Modifier.fillMaxWidth().height(68.dp),
                shape = RoundedCornerShape(20.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AccountMilk,
                    contentColor = AccountBlack
                )
            ) {
                Icon(Icons.Default.Person, null, modifier = Modifier.size(25.dp))
                Spacer(Modifier.width(12.dp))
                Text("Customer", fontSize = 20.sp, fontWeight = FontWeight.Black)
            }

            Spacer(Modifier.height(14.dp))

            OutlinedButton(
                onClick = onDriver,
                modifier = Modifier.fillMaxWidth().height(68.dp),
                shape = RoundedCornerShape(20.dp),
                border = androidx.compose.foundation.BorderStroke(
                    1.4.dp,
                    AccountMilk.copy(alpha = 0.72f)
                ),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = AccountMilk)
            ) {
                Icon(Icons.Default.DirectionsCar, null, modifier = Modifier.size(25.dp))
                Spacer(Modifier.width(12.dp))
                Text("Driver", fontSize = 20.sp, fontWeight = FontWeight.Black)
            }

            Spacer(Modifier.height(14.dp))
            WelcomeContactUsSection()

            Spacer(Modifier.height(20.dp))
            Box(
                Modifier.width(44.dp).height(3.dp)
                    .clip(RoundedCornerShape(100))
                    .background(AccountLine)
            )
        }
    }
}
