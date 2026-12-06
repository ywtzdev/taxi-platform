package com.christayza.pickuptaxi.ui.screens.superadmin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.christayza.pickuptaxi.models.RegistrationRequest
import com.christayza.pickuptaxi.ui.theme.BackgroundColor
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PendingRegistrationManager(
    requests: List<RegistrationRequest>,
    isLoading: Boolean,
    errorMessage: String,
    onClose: () -> Unit,
    onRefresh: () -> Unit,
    onReview: (RegistrationRequest) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = BackgroundColor
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text =
                                    "Pending Registrations",
                                color = PrimaryColor,
                                fontWeight =
                                    FontWeight.ExtraBold
                            )
                            Text(
                                text =
                                    "${requests.size} requests",
                                color =
                                    PrimaryColor.copy(
                                        alpha = 0.62f
                                    ),
                                fontSize = 11.sp
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onClose) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Close",
                                tint = PrimaryColor
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = onRefresh,
                            enabled = !isLoading
                        ) {
                            Icon(
                                Icons.Default.Refresh,
                                contentDescription =
                                    "Refresh",
                                tint = PrimaryColor
                            )
                        }
                    },
                    colors =
                        TopAppBarDefaults
                            .topAppBarColors(
                                containerColor =
                                    SecondaryColor
                            )
                )
            },
            containerColor = BackgroundColor
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                when {
                    isLoading &&
                        requests.isEmpty() -> {
                        CircularProgressIndicator(
                            modifier = Modifier.align(
                                Alignment.Center
                            ),
                            color = PrimaryColor
                        )
                    }

                    errorMessage.isNotBlank() &&
                        requests.isEmpty() -> {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(24.dp),
                            horizontalAlignment =
                                Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = errorMessage,
                                color = Color.Red
                            )
                            Spacer(Modifier.height(12.dp))
                            OutlinedButton(
                                onClick = onRefresh
                            ) {
                                Text("ပြန်ကြိုးစားမည်")
                            }
                        }
                    }

                    requests.isEmpty() -> {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(24.dp),
                            horizontalAlignment =
                                Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector =
                                    Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint =
                                    Color(0xFF2E7D32),
                                modifier =
                                    Modifier.size(64.dp)
                            )
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text =
                                    "Pending request မရှိပါ",
                                color = PrimaryColor,
                                fontSize = 18.sp,
                                fontWeight =
                                    FontWeight.Bold
                            )
                        }
                    }

                    else -> {
                        LazyColumn(
                            modifier =
                                Modifier.fillMaxSize(),
                            contentPadding =
                                PaddingValues(14.dp),
                            verticalArrangement =
                                Arrangement.spacedBy(
                                    12.dp
                                )
                        ) {
                            items(
                                items = requests,
                                key = { it.id }
                            ) { request ->
                                PendingRequestCard(
                                    request = request,
                                    onReview = {
                                        onReview(request)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

