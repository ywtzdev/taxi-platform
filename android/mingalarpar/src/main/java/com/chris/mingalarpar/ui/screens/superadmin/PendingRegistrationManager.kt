package com.chris.mingalarpar.ui.screens.superadmin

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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.models.RegistrationRequest
import com.chris.mingalarpar.ui.theme.BackgroundColor
import com.chris.mingalarpar.ui.theme.PrimaryColor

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
                                color = com.chris.mingalarpar.ui.theme.MPBrand.White,
                                fontWeight =
                                    FontWeight.ExtraBold
                            )
                            Text(
                                text =
                                    "${requests.size} requests",
                                color =
                                    com.chris.mingalarpar.ui.theme.MPBrand.White.copy(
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
                                contentDescription = com.chris.mingalarpar.utils.AppText.t("Close", "ပိတ်မည်"),
                                tint = com.chris.mingalarpar.ui.theme.MPBrand.White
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
                                tint = com.chris.mingalarpar.ui.theme.MPBrand.White
                            )
                        }
                    },
                    colors = com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors()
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
                                color = com.chris.mingalarpar.ui.theme.MPBrand.Danger
                            )
                            Spacer(Modifier.height(12.dp))
                            OutlinedButton(
                                onClick = onRefresh,
                                shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                            ) {
                                Text(com.chris.mingalarpar.utils.AppText.t("Try again", "ပြန်ကြိုးစားမည်"))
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
                                    com.chris.mingalarpar.ui.theme.MPBrand.Success,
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
