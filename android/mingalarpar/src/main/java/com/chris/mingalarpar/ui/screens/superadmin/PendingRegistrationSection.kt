package com.chris.mingalarpar.ui.screens.superadmin

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.chris.mingalarpar.models.RegistrationRequest
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.repository.RegistrationRepository
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SurfaceColor
import com.chris.mingalarpar.utils.RegistrationAlertCoordinator
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun normalizeReviewerRole(role: String?): String =
    role.orEmpty().lowercase().replace(" ", "").replace("_", "").replace("-", "")

internal fun canReviewPendingRegistrations(role: String?, @Suppress("UNUSED_PARAMETER") customerOnly: Boolean): Boolean {
    return normalizeReviewerRole(role) in setOf("admin", "superadmin", "monitor")
}

internal fun canSetInitialWalletOnApproval(role: String?): Boolean {
    return normalizeReviewerRole(role) in setOf("admin", "superadmin")
}

internal fun allowedApprovalRoles(reviewerRole: String?, requestedRole: String, customerOnly: Boolean): List<String> {
    if (customerOnly || requestedRole.trim().equals("Customer", ignoreCase = true)) {
        return listOf("Customer")
    }
    if (normalizeReviewerRole(reviewerRole) == "monitor") {
        return listOf("Driver")
    }
    return listOf("Driver", "Admin", "Monitor")
}

@Composable
fun PendingRegistrationSection(
    currentReviewer: UserAccount?,
    onApproved: () -> Unit,
    customerOnly: Boolean = false
) {
    // Admin/SuperAdmin/Monitor can review all pending user registrations; Monitor is Approve/Decline only (no top-up).
    if (!canReviewPendingRegistrations(currentReviewer?.role, customerOnly)) return
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val repository = remember {
        RegistrationRepository()
    }

    var pending by remember {
        mutableStateOf(emptyList<RegistrationRequest>())
    }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("") }
    var showManager by remember { mutableStateOf(false) }
    var selectedRequest by remember {
        mutableStateOf<RegistrationRequest?>(null)
    }
    var confirmDecline by remember {
        mutableStateOf<RegistrationRequest?>(null)
    }

    suspend fun loadPending() {
        isLoading = true

        repository.getPendingRegistrations()
            .onSuccess {
                pending = if (customerOnly) {
                    it.filter { request -> request.selectedRole.trim().equals("Customer", true) }
                } else {
                    it
                }
                errorMessage = ""
            }
            .onFailure {
                errorMessage =
                    it.message
                        ?: "Pending requests မဖတ်နိုင်ပါ။"
            }

        isLoading = false
    }

    // Initial load + RegistrationAlertCoordinator realtime refreshes are primary.
    // A 30-minute safety load only repairs a rare missed realtime event.
    LaunchedEffect(Unit) {
        while (true) {
            loadPending()
            delay(1_800_000L)
        }
    }

    LaunchedEffect(Unit) {
        RegistrationAlertCoordinator.refreshes.collect {
            loadPending()
        }
    }

    LaunchedEffect(showManager) {
        if (showManager) {
            loadPending()
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = 16.dp,
                vertical = 10.dp
            )
            .clickable {
                showManager = true
            },
        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        colors = CardDefaults.cardColors(
            containerColor = SurfaceColor
        ),
        elevation = CardDefaults.cardElevation(
            defaultElevation = 3.dp
        ),
        border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(15.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = com.chris.mingalarpar.ui.theme.MPBrand.SoftRed
            ) {
                Icon(
                    imageVector =
                        Icons.Default.HourglassTop,
                    contentDescription = null,
                    tint = PrimaryColor,
                    modifier = Modifier
                        .padding(11.dp)
                        .size(28.dp)
                )
            }

            Spacer(Modifier.width(12.dp))

            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = "Pending Registrations",
                    color = PrimaryColor,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.ExtraBold
                )

                Text(
                    text =
                        if (pending.isEmpty()) {
                            "Approve လုပ်ရန် request မရှိသေးပါ"
                        } else {
                            "${pending.size} ယောက် Approve စောင့်နေပါသည်"
                        },
                    color = Color.Gray,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    color = PrimaryColor,
                    strokeWidth = 2.dp
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(50),
                    color =
                        if (pending.isEmpty()) {
                            Color.LightGray.copy(
                                alpha = 0.35f
                            )
                        } else {
                            Color(0xFFFFE082)
                        }
                ) {
                    Text(
                        text = pending.size.toString(),
                        modifier = Modifier.padding(
                            horizontal = 12.dp,
                            vertical = 6.dp
                        ),
                        color = PrimaryColor,
                        fontWeight = FontWeight.Black
                    )
                }
            }
        }
    }

    if (showManager) {
        Dialog(
            onDismissRequest = {
                showManager = false
            },
            properties = DialogProperties(
                usePlatformDefaultWidth = false
            )
        ) {
            PendingRegistrationManager(
                requests = pending,
                isLoading = isLoading,
                errorMessage = errorMessage,
                onClose = {
                    showManager = false
                },
                onRefresh = {
                    scope.launch {
                        loadPending()
                    }
                },
                onReview = {
                    selectedRequest = it
                }
            )
        }
    }

    selectedRequest?.let { request ->
        RegistrationReviewDialog(
            request = request,
            customerOnly = customerOnly,
            reviewerRole = currentReviewer?.role,
            onDismiss = {
                selectedRequest = null
            },
            onApprove = { role, initialWallet ->
                val reviewer =
                    currentReviewer
                        ?.userId
                        ?.takeIf { it.isNotBlank() }
                        ?: currentReviewer
                            ?.phone
                            ?.takeIf { it.isNotBlank() }
                        ?: "Admin"
                val allowedRoles = allowedApprovalRoles(currentReviewer?.role, request.selectedRole, customerOnly)
                val effectiveRole = role.takeIf { it in allowedRoles } ?: allowedRoles.first()
                val effectiveWallet = if (canSetInitialWalletOnApproval(currentReviewer?.role)) initialWallet else 0

                scope.launch {
                    repository.approveRegistration(
                        request = request,
                        selectedRole = effectiveRole,
                        initialWallet = effectiveWallet,
                        reviewedBy = reviewer
                    ).onSuccess { result ->
                        pending = pending.filterNot {
                            it.id == request.id
                        }
                        selectedRequest = null
                        onApproved()

                        Toast.makeText(
                            context,
                            "${result.userId} • ${result.role} အဖြစ် Approve လုပ်ပြီးပါပြီ။",
                            Toast.LENGTH_LONG
                        ).show()
                    }.onFailure {
                        Toast.makeText(
                            context,
                            it.message
                                ?: "Approve မအောင်မြင်ပါ။",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            },
            onDecline = {
                selectedRequest = null
                confirmDecline = request
            }
        )
    }

    confirmDecline?.let { request ->
        AlertDialog(
            onDismissRequest = {
                confirmDecline = null
            },
            icon = {
                Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    tint = com.chris.mingalarpar.ui.theme.MPBrand.Red
                )
            },
            title = {
                Text(com.chris.mingalarpar.utils.AppText.t("Decline registration request?", "စာရင်းသွင်းတောင်းဆိုချက် ပယ်မည်လား?"))
            },
            text = {
                Text(
                    "${request.name} (${request.phone}) ကို Decline လုပ်မည်။ နောက်တစ်ကြိမ် အချက်အလက်ပြန်ဖြည့်ပြီး Register ပြန်လုပ်နိုင်ပါသည်။"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val reviewer =
                            currentReviewer
                                ?.userId
                                ?.takeIf {
                                    it.isNotBlank()
                                }
                                ?: currentReviewer
                                    ?.phone
                                    ?.takeIf {
                                        it.isNotBlank()
                                    }
                                ?: "Admin"

                        scope.launch {
                            val reviewerLabel = currentReviewer?.role?.takeIf { it.isNotBlank() } ?: "Staff"
                            repository.declineRegistration(
                                requestId = request.id,
                                reviewedBy = reviewer,
                                reason =
                                    "Declined by $reviewerLabel"
                            ).onSuccess {
                                pending =
                                    pending.filterNot {
                                        it.id ==
                                            request.id
                                    }
                                confirmDecline = null
                                Toast.makeText(
                                    context,
                                    "Request ကို Decline လုပ်ပြီးပါပြီ။",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }.onFailure {
                                Toast.makeText(
                                    context,
                                    it.message
                                        ?: "Decline မအောင်မြင်ပါ။",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    },
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor =
                                com.chris.mingalarpar.ui.theme.MPBrand.Red
                        ),
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                ) {
                    Text("Decline")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        confirmDecline = null
                    }
                ) {
                    Text(com.chris.mingalarpar.utils.AppText.t("Cancel", "မလုပ်တော့ပါ"))
                }
            },
            shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
            containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
        )
    }
}
