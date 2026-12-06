package com.chris.mingalarpar.ui.screens.superadmin

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.models.RegistrationRequest
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SecondaryColor
import com.chris.mingalarpar.ui.theme.SurfaceColor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun PendingRequestCard(
    request: RegistrationRequest,
    onReview: () -> Unit
) {
    val formatter = remember {
        SimpleDateFormat(
            "dd MMM yyyy • hh:mm a",
            Locale.getDefault()
        )
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        colors = CardDefaults.cardColors(
            containerColor = SurfaceColor
        ),
        elevation = CardDefaults.cardElevation(
            defaultElevation = 3.dp
        ),
        border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment =
                    Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = request.name,
                        color = PrimaryColor,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.ExtraBold
                    )

                    Text(
                        text = request.phone,
                        color = Color.Gray,
                        fontSize = 13.sp
                    )
                }

                Text(
                    text = "PENDING",
                    modifier = Modifier
                        .background(
                            color =
                                Color(0xFFFFE082),
                            shape =
                                RoundedCornerShape(50)
                        )
                        .padding(
                            horizontal = 10.dp,
                            vertical = 5.dp
                        ),
                    color = PrimaryColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Black
                )
            }

            Spacer(Modifier.height(10.dp))
            HorizontalDivider()
            Spacer(Modifier.height(10.dp))

            if (request.selectedRole.equals("Customer", ignoreCase = true)) {
                Text("Customer Account", color = PrimaryColor, fontWeight = FontWeight.SemiBold)
            } else {
                Text(
                    text = "${request.vehicleClass.ifBlank { "Fielder" }} • ${request.carType} • ${request.carNo}",
                    color = PrimaryColor,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "${request.township} • CNG: ${if (request.hasCng) "Yes" else "No"}",
                    color = Color.Gray,
                    fontSize = 12.sp
                )
            }

            Text(
                text =
                    formatter.format(
                        Date(request.requestedAt)
                    ),
                color = Color.Gray,
                fontSize = 11.sp
            )

            Spacer(Modifier.height(14.dp))

            Button(
                onClick = onReview,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = PrimaryColor,
                    contentColor = SecondaryColor
                ),
                shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
            ) {
                Text(
                    text = "Details & Approve",
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
