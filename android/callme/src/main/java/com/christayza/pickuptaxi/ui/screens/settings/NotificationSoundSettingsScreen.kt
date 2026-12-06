package com.christayza.pickuptaxi.ui.screens.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.ui.theme.BackgroundColor
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.utils.EmbeddedRingtone
import com.christayza.pickuptaxi.utils.EmbeddedRingtoneCatalog
import com.christayza.pickuptaxi.utils.NotificationSoundManager

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationSoundSettingsScreen(
    currentUserAccount: UserAccount?,
    onBack: () -> Unit
) {
    BackHandler { onBack() }
    val context = LocalContext.current
    val account = currentUserAccount
    var chosenRingtone by remember { mutableStateOf<EmbeddedRingtone?>(null) }
    var revision by remember { mutableStateOf(0) }

    LaunchedEffect(account?.phone, account?.role) {
        NotificationSoundManager.setActiveAccount(context, account)
    }

    val categories = NotificationSoundManager.categoriesFor(account)

    Scaffold(
        containerColor = BackgroundColor,
        topBar = {
            TopAppBar(
                title = { Text("Notification Settings", fontWeight = FontWeight.Bold, color = PrimaryColor) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back", tint = PrimaryColor)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SecondaryColor)
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Account: ${account?.let { it.userId.ifBlank { it.phone } } ?: "N/A"}",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = PrimaryColor
                )
                Text(
                    text = "ရွေးချယ်မှုများကို ဒီဖုန်းထဲမှာ Account အလိုက်သီးသန့် သိမ်းထားပါသည်။",
                    fontSize = 12.sp,
                    color = Color.Gray
                )
            }

            item {
                Text("လက်ရှိ သတ်မှတ်ထားသော အသံများ", fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
            }

            items(categories, key = { "summary-${it.key}-$revision" }) { category ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White)
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(category.englishLabel, fontWeight = FontWeight.Bold, color = PrimaryColor)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = account?.let {
                                NotificationSoundManager.selectedLabel(context, it, category)
                            } ?: "Default (Call Me Taxi)",
                            fontSize = 13.sp
                        )
                        if (account != null) {
                            TextButton(onClick = {
                                NotificationSoundManager.resetSelection(context, account, category)
                                revision++
                            }) {
                                Text("Default ပြန်ထားရန်")
                            }
                        }
                    }
                }
            }

            item {
                Spacer(Modifier.height(4.dp))
                Text("Embedded MP3 Ringtones", fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                Text(
                    "Ringtone ကိုနှိပ်လျှင် Preview တီးပြီး ဘယ် Notification အတွက် သုံးမလဲ ရွေးနိုင်ပါသည်။",
                    fontSize = 12.sp,
                    color = Color.Gray
                )
            }

            items(EmbeddedRingtoneCatalog.items, key = { it.key }) { ringtone ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(ringtone.displayName, fontWeight = FontWeight.Bold)
                        Text("MP3 ringtone", fontSize = 11.sp, color = Color.Gray)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            TextButton(
                                onClick = {
                                    NotificationSoundManager.preview(context, ringtone)
                                }
                            ) {
                                Text("▶ Preview")
                            }
                            Button(
                                enabled = account != null,
                                onClick = {
                                    // Assignment is intentionally separate from preview.
                                    chosenRingtone = ringtone
                                }
                            ) {
                                Text("အသုံးပြုရန်")
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(20.dp)) }
        }
    }

    chosenRingtone?.let { ringtone ->
        AlertDialog(
            onDismissRequest = { chosenRingtone = null },
            title = { Text(ringtone.displayName, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("ဒီ MP3 ကို အသုံးပြုမည့် Notification ကိုရွေးပါ။")
                    categories.forEach { category ->
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = account != null,
                            onClick = {
                                account?.let {
                                    NotificationSoundManager.setSelection(context, it, category, ringtone.key)
                                    revision++
                                }
                                chosenRingtone = null
                            }
                        ) {
                            Text(category.englishLabel)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { chosenRingtone = null }) { Text("ပိတ်မည်") }
            }
        )
    }
}
