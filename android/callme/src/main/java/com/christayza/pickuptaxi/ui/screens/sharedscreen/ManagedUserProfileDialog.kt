package com.christayza.pickuptaxi.ui.screens.sharedscreen

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.ui.components.media.rememberBase64ImageBitmap
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.formatKs
import io.appwrite.Query

@Composable
fun ManagedUserProfileDialog(
    account: UserAccount,
    initialProfile: DriverProfile?,
    onDismiss: () -> Unit
) {
    var profile by remember(account.phone) { mutableStateOf(initialProfile) }
    var loading by remember(account.phone) { mutableStateOf(true) }

    LaunchedEffect(account.phone) {
        if (account.phone.isNotBlank()) {
            runCatching {
                AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_DRIVERS,
                    queries = listOf(Query.equal("phone", account.phone), Query.limit(1))
                ).documents.firstOrNull()
            }.getOrNull()?.let { doc ->
                val d = doc.data
                profile = DriverProfile(
                    phone = d["phone"]?.toString().orEmpty().ifBlank { account.phone },
                    name = d["name"]?.toString().orEmpty(),
                    licenseNo = d["licenseNo"]?.toString().orEmpty(),
                    carType = d["carType"]?.toString().orEmpty(),
                    carNo = d["carNo"]?.toString().orEmpty(),
                    township = d["township"]?.toString().orEmpty(),
                    hasCng = when (val value = d["hasCng"]) {
                        is Boolean -> value
                        is Number -> value.toInt() != 0
                        else -> value?.toString()?.toBooleanStrictOrNull() ?: false
                    },
                    profilePicBase64 = d["profilePicBase64"]?.toString().orEmpty()
                )
            }
        }
        loading = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Profile ကြည့်ရန်", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                if (loading) {
                    Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }

                val bitmap = rememberBase64ImageBitmap(profile?.profilePicBase64.orEmpty(), maxEdge = 256)
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = "Profile",
                            modifier = Modifier.size(92.dp).clip(CircleShape),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Icon(Icons.Default.Person, contentDescription = null, modifier = Modifier.size(72.dp), tint = Color.Gray)
                    }
                }
                Spacer(Modifier.height(2.dp))
                ProfileLine("Name", profile?.name.orEmpty())
                ProfileLine("User ID", account.userId)
                ProfileLine("Phone", account.phone)
                ProfileLine("Role", account.role)
                ProfileLine("License No", profile?.licenseNo.orEmpty())
                ProfileLine("Car Type", profile?.carType.orEmpty())
                ProfileLine("Car No", profile?.carNo.orEmpty())
                ProfileLine("Township", profile?.township.orEmpty())
                ProfileLine("CNG", if (profile?.hasCng == true) "Yes" else "No")
                ProfileLine("Driver Wallet", formatKs(account.balance))
                ProfileLine("Cash Wallet", formatKs(account.cashWallet))
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("ပိတ်မည်") } }
    )
}

@Composable
private fun ProfileLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Color.Gray)
        Text(value.ifBlank { "-" }, fontWeight = FontWeight.SemiBold)
    }
}
