package com.chris.mingalarpar.ui.screens.superadmin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.chris.mingalarpar.models.RegistrationRequest
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SecondaryColor
import com.chris.mingalarpar.ui.theme.SurfaceColor

@Composable
internal fun RegistrationReviewDialog(
    request: RegistrationRequest,
    onDismiss: () -> Unit,
    onApprove: (String, Int) -> Unit,
    onDecline: () -> Unit,
    customerOnly: Boolean = false,
    reviewerRole: String? = null
) {
    val roleOptions = remember(request.id, reviewerRole, customerOnly) {
        allowedApprovalRoles(reviewerRole, request.selectedRole, customerOnly)
    }
    val allowInitialWallet = remember(reviewerRole) {
        canSetInitialWalletOnApproval(reviewerRole)
    }
    var selectedRole by remember(request.id, roleOptions) {
        mutableStateOf(
            request.selectedRole.takeIf { it in roleOptions } ?: roleOptions.first()
        )
    }
    var walletInput by remember(request.id) {
        mutableStateOf("")
    }
    var localError by remember(request.id) {
        mutableStateOf("")
    }
    var submitting by remember(request.id) {
        mutableStateOf(false)
    }

    Dialog(
        onDismissRequest = {
            if (!submitting) {
                onDismiss()
            }
        }
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 650.dp),
            color = SurfaceColor,
            shape = RoundedCornerShape(28.dp),
            shadowElevation = 14.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(
                        rememberScrollState()
                    )
                    .padding(22.dp)
            ) {
                Text(
                    text = "Register Details",
                    color = PrimaryColor,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Black
                )

                Spacer(Modifier.height(14.dp))

                DetailLine("Name", request.name)
                DetailLine("Phone", request.phone)
                DetailLine(
                    "License",
                    request.licenseNo.ifBlank {
                        "Not provided"
                    }
                )
                DetailLine("Car Type", request.carType)
                DetailLine("Car Number", request.carNo)
                DetailLine("Township", request.township)
                if (request.selectedRole.equals("Customer", true)) {
                    DetailLine("Account Type", "Customer")
                } else {
                    DetailLine("Vehicle Class", request.vehicleClass.ifBlank { "Fielder" })
                    DetailLine(
                        "CNG",
                        if (request.hasCng) "Yes" else "No"
                    )
                }

                Spacer(Modifier.height(18.dp))
                HorizontalDivider()
                Spacer(Modifier.height(16.dp))

                Text(
                    text = "Approve Role",
                    color = PrimaryColor,
                    fontWeight = FontWeight.ExtraBold
                )

                roleOptions.forEach { role ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selectedRole = role
                                if (role != "Driver") {
                                    walletInput = ""
                                }
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment =
                            Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected =
                                selectedRole == role,
                            onClick = {
                                selectedRole = role
                                if (role != "Driver") {
                                    walletInput = ""
                                }
                            },
                            colors =
                                RadioButtonDefaults.colors(
                                    selectedColor =
                                        PrimaryColor
                                )
                        )

                        Text(
                            text = role,
                            color = PrimaryColor,
                            fontWeight =
                                FontWeight.SemiBold
                        )
                    }
                }

                if (selectedRole == "Driver" && allowInitialWallet) {
                    Spacer(Modifier.height(8.dp))

                    OutlinedTextField(
                        value = walletInput,
                        onValueChange = {
                            walletInput = it
                                .filter(Char::isDigit)
                                .take(10)
                            localError = ""
                        },
                        label = {
                            Text(
                                "Initial Wallet (Ks)"
                            )
                        },
                        supportingText = {
                            Text(
                                "မထည့်လိုပါက 0 သို့မဟုတ် အလွတ်ထားနိုင်သည်"
                            )
                        },
                        modifier =
                            Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions =
                            KeyboardOptions(
                                keyboardType =
                                    KeyboardType.Number
                            ),
                        shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape
                    )
                } else if (!allowInitialWallet) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Monitor သည် Approve သို့မဟုတ် Decline သာ ပြုလုပ်နိုင်ပြီး ငွေဖြည့်ခွင့် မရှိပါ။",
                        color = Color.Gray,
                        fontSize = 12.sp
                    )
                }

                if (localError.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = localError,
                        color = com.chris.mingalarpar.ui.theme.MPBrand.Danger,
                        fontSize = 12.sp
                    )
                }

                Spacer(Modifier.height(22.dp))

                Button(
                    onClick = {
                        val wallet =
                            if (
                                allowInitialWallet &&
                                selectedRole ==
                                "Driver"
                            ) {
                                walletInput
                                    .ifBlank { "0" }
                                    .toIntOrNull()
                            } else {
                                0
                            }

                        if (wallet == null) {
                            localError =
                                "Wallet amount မှန်ကန်စွာ ထည့်ပါ။"
                            return@Button
                        }

                        submitting = true
                        onApprove(
                            selectedRole,
                            wallet
                        )
                        submitting = false
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    enabled = !submitting,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor =
                                PrimaryColor,
                            contentColor =
                                SecondaryColor
                        ),
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                ) {
                    if (submitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = SecondaryColor,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text(
                            text = "Approve User",
                            fontWeight =
                                FontWeight.ExtraBold
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))

                OutlinedButton(
                    onClick = onDecline,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !submitting,
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                ) {
                    Text(
                        text = "Decline Request",
                        color = com.chris.mingalarpar.ui.theme.MPBrand.Red
                    )
                }

                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !submitting
                ) {
                    Text(com.chris.mingalarpar.utils.AppText.t("Close", "ပိတ်မည်"))
                }
            }
        }
    }
}

@Composable
internal fun DetailLine(
    label: String,
    value: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement =
            Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            color = Color.Gray,
            fontSize = 12.sp,
            modifier = Modifier.weight(0.36f)
        )

        Text(
            text = value,
            color = PrimaryColor,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            modifier = Modifier.weight(0.64f)
        )
    }
}
