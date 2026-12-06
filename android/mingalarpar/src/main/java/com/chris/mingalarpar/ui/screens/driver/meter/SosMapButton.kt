package com.chris.mingalarpar.ui.screens.driver.meter

import android.Manifest
import android.content.pm.PackageManager
import android.location.Location
import android.widget.Toast
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.ui.theme.MPBrand
import com.chris.mingalarpar.utils.AppwriteClient
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import io.appwrite.ID
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
internal fun SosMapButton(
    currentUserAccount: UserAccount?,
    fusedLocationClient: FusedLocationProviderClient,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var sending by remember { mutableStateOf(false) }

    fun valid(location: Location?): Boolean =
        location != null &&
            location.latitude in -90.0..90.0 &&
            location.longitude in -180.0..180.0

    fun publish(location: Location) {
        val account=currentUserAccount
        if (account == null || account.userId.isBlank() || account.phone.isBlank()) {
            sending=false
            Toast.makeText(context, "SOS ပို့ရန် User Account မရသေးပါ။", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            runCatching {
                val coordinate=String.format(Locale.US,"%.6f,%.6f",location.latitude,location.longitude)
                val mapLink="https://maps.google.com/?q=$coordinate"
                val body=buildString {
                    append("🆘 SOS ALERT — အရေးပေါ်အကူအညီလိုအပ်ပါသည်\n")
                    append("User ID: ${account.userId}\n")
                    append("Phone: ${account.phone}\n")
                    append("လက်ရှိတည်နေရာ:\n")
                    append(mapLink)
                }
                val now=System.currentTimeMillis()
                AppwriteClient.databases.createDocument(
                    databaseId=AppwriteClient.DATABASE_ID,
                    collectionId=AppwriteClient.COL_CHATS,
                    documentId=ID.unique(),
                    data=mapOf(
                        "customId" to "sos:${account.userId}:$now",
                        "chatCategory" to "support_chats",
                        "channelId" to account.phone,
                        "senderId" to account.userId,
                        "senderName" to "User ${account.userId}",
                        "senderPhone" to account.phone,
                        "senderRole" to account.role,
                        "text" to body,
                        "message" to body,
                        "imageBase64" to "",
                        "audioBase64" to "",
                        "timestamp" to now,
                        "type" to "sos",
                        "isRead" to false
                    )
                )
            }.onSuccess {
                Toast.makeText(context,"SOS အရေးပေါ်သတိပေးချက် ပို့ပြီးပါပြီ။",Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(context,"SOS ပို့၍မရပါ။ Network/GPS ကိုစစ်ပြီး ထပ်နှိပ်ပါ။",Toast.LENGTH_LONG).show()
            }
            sending=false
        }
    }

    fun cachedFallback() {
        try {
            fusedLocationClient.lastLocation
                .addOnSuccessListener { location ->
                    val fresh=location != null &&
                        (System.currentTimeMillis()-location.time).coerceAtLeast(0L) <= 120_000L
                    if (fresh && valid(location)) publish(location!!)
                    else {
                        sending=false
                        Toast.makeText(context,"လက်ရှိ GPS Location မရသေးပါ။ GPS ဖွင့်ပြီး ထပ်နှိပ်ပါ။",Toast.LENGTH_LONG).show()
                    }
                }
                .addOnFailureListener {
                    sending=false
                    Toast.makeText(context,"GPS Location မရပါ။",Toast.LENGTH_LONG).show()
                }
        } catch (_: SecurityException) {
            sending=false
            Toast.makeText(context,"Location permission လိုအပ်ပါသည်။",Toast.LENGTH_LONG).show()
        }
    }

    Button(
        onClick={
            if (sending) return@Button
            val fine=ContextCompat.checkSelfPermission(context,Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
            val coarse=ContextCompat.checkSelfPermission(context,Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED
            if (!fine && !coarse) {
                Toast.makeText(context,"SOS အတွက် Location permission လိုအပ်ပါသည်။",Toast.LENGTH_LONG).show()
                return@Button
            }
            sending=true
            try {
                val token=CancellationTokenSource()
                fusedLocationClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY,token.token)
                    .addOnSuccessListener { location ->
                        if (valid(location)) publish(location!!) else cachedFallback()
                    }
                    .addOnFailureListener { cachedFallback() }
            } catch (_: SecurityException) {
                sending=false
                Toast.makeText(context,"Location permission လိုအပ်ပါသည်။",Toast.LENGTH_LONG).show()
            }
        },
        enabled=!sending,
        modifier=modifier.size(58.dp),
        shape=CircleShape,
        colors=ButtonDefaults.buttonColors(
            containerColor=MPBrand.Danger,
            contentColor=MPBrand.White,
            disabledContainerColor=MPBrand.Danger.copy(alpha=0.65f),
            disabledContentColor=MPBrand.White
        ),
        contentPadding=PaddingValues(0.dp)
    ) {
        Text(if (sending) "..." else "SOS",fontWeight=FontWeight.ExtraBold,fontSize=14.sp,color=MPBrand.White)
    }
}
