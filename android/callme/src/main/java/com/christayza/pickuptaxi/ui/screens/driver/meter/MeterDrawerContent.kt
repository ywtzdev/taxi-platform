package com.christayza.pickuptaxi.ui.screens.driver.meter

import androidx.compose.runtime.collectAsState

import com.taxi.core.core.domain.AccountRole

import androidx.compose.material.icons.automirrored.filled.ExitToApp

import androidx.compose.material.icons.automirrored.filled.Chat

import androidx.compose.material.icons.automirrored.filled.ListAlt

import androidx.compose.material.icons.automirrored.filled.List

import android.content.Context
import android.content.Intent
import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.core.concurrency.rememberGuardedCoroutineScope
import com.christayza.pickuptaxi.models.APP_VERSION
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.ui.components.NotificationBellButton
import com.christayza.pickuptaxi.ui.components.media.rememberBase64ImageBitmap
import com.christayza.pickuptaxi.ui.screens.driver.DriverSidebarItem
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.ui.theme.SurfaceColor
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.ImageScale
import com.christayza.pickuptaxi.utils.OrderAutoAudioPolicy
import com.christayza.pickuptaxi.utils.compressImageForProfile
import com.christayza.pickuptaxi.utils.formatKs
import io.appwrite.ID
import io.appwrite.Query
import io.appwrite.models.InputFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import androidx.compose.ui.text.style.TextOverflow

private const val CALLME_ZELLO_URL = "https://on.zello.com/llpziz"
private fun openCallMeExternalLink(
    context: Context,
    url: String,
    preferredPackage: String,
    failureMessage: String
) {
    val uri = Uri.parse(url)
    val preferredIntent = Intent(Intent.ACTION_VIEW, uri).apply {
        setPackage(preferredPackage)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(preferredIntent)
        return
    } catch (_: ActivityNotFoundException) {
        // Preferred app is not installed; fall through to any browser/app handler.
    }

    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    } catch (_: Exception) {
        Toast.makeText(context, failureMessage, Toast.LENGTH_SHORT).show()
    }
}

@Composable
fun MeterDrawerContent(
    currentProfile: DriverProfile?,
    currentUserAccount: UserAccount?,
    isEnglishMode: Boolean,
    unreadChatCount: Int,
    activeCount: Int,
    myOrdersUnreadBadge: String,
    onToggleLanguage: () -> Unit,
    isOfflineMode: Boolean,
    onToggleOffline: () -> Unit,
    onNavigate: (String) -> Unit,
    onNavigateToHistory: () -> Unit,
    onNavigateToMyOrders: () -> Unit,
    onLogout: () -> Unit,
    closeDrawer: () -> Unit,
    onBackToAdmin: (() -> Unit)?
) {
    val context = LocalContext.current
    val isOrderAudioSilent by OrderAutoAudioPolicy.silent.collectAsState()
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var updateApkUrl by remember { mutableStateOf("") }
    var newVersionName by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SurfaceColor)
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(PrimaryColor)
                .padding(24.dp)
                .padding(top = 24.dp)
        ) {
            var localProfilePic by remember(currentProfile?.profilePicBase64) { mutableStateOf(currentProfile?.profilePicBase64 ?: "") }
            var showAvatarDialog by remember { mutableStateOf(false) }
            val ctx = LocalContext.current
            val drawerScope = rememberGuardedCoroutineScope()

            val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
                uri?.let {
                    drawerScope.launch {
                        val previousPic = localProfilePic
                        try {
                            val bitmap = ImageScale.decodeScaled(ctx, it, maxEdge = 400)
                            if (bitmap == null) {
                                Toast.makeText(ctx, if (isEnglishMode) "Unable to read image." else "ပုံဖတ်၍မရပါ", Toast.LENGTH_SHORT).show()
                                return@launch
                            }
                            val compressedBase64 = withContext(Dispatchers.Default) {
                                compressImageForProfile(bitmap)
                            }
                            localProfilePic = compressedBase64

                            withContext(Dispatchers.IO) {
                                val bytes = android.util.Base64.decode(compressedBase64, android.util.Base64.DEFAULT)
                                val tempFile = File.createTempFile("profile", ".jpg", ctx.cacheDir)
                                try {
                                    FileOutputStream(tempFile).use { fos -> fos.write(bytes) }
                                    val uploadedFile = AppwriteClient.storage.createFile(
                                        bucketId = AppwriteClient.BUCKET_ID,
                                        fileId = ID.unique(),
                                        file = InputFile.fromFile(tempFile)
                                    )
                                    val fileUrl = "${AppwriteClient.ENDPOINT}/storage/buckets/${AppwriteClient.BUCKET_ID}/files/${uploadedFile.id}/view?project=${AppwriteClient.PROJECT_ID}"
                                    val q = AppwriteClient.databases.listDocuments(
                                        databaseId = AppwriteClient.DATABASE_ID,
                                        collectionId = AppwriteClient.COL_DRIVERS,
                                        queries = listOf(Query.equal("phone", currentProfile?.phone ?: ""), Query.limit(1))
                                    )
                                    if (q.documents.isNotEmpty()) {
                                        AppwriteClient.databases.updateDocument(
                                            databaseId = AppwriteClient.DATABASE_ID,
                                            collectionId = AppwriteClient.COL_DRIVERS,
                                            documentId = q.documents.first().id,
                                            data = mapOf("profileImageUrl" to fileUrl, "profilePicBase64" to "")
                                        )
                                    }
                                } finally {
                                    tempFile.delete()
                                }
                            }
                        } catch (e: Exception) {
                            localProfilePic = previousPic
                            Toast.makeText(
                                ctx,
                                if (isEnglishMode) "Failed to update profile picture." else "Profile ပုံ ပြောင်းမရပါ။ ထပ်ကြိုးစားပါ။",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }

            val profileBitmap = rememberBase64ImageBitmap(localProfilePic, maxEdge = 256)

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .background(Color.White.copy(alpha = 0.2f), CircleShape)
                        .clip(CircleShape)
                        .clickable { showAvatarDialog = true },
                    contentAlignment = Alignment.Center
                ) {
                    if (profileBitmap != null) {
                        Image(bitmap = profileBitmap, contentDescription = "Profile", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    } else {
                        Icon(Icons.Default.Person, "Profile", modifier = Modifier.size(40.dp), tint = Color.White)
                    }
                    Icon(Icons.Default.Edit, "", tint = Color.White, modifier = Modifier.align(Alignment.BottomEnd).size(20.dp).background(PrimaryColor, CircleShape).padding(2.dp))
                }

                if (showAvatarDialog) {
                    AlertDialog(
                        onDismissRequest = { showAvatarDialog = false },
                        title = { Text(if(isEnglishMode) "Select Profile Picture" else "Profile ပုံ ရွေးချယ်ရန်") },
                        text = { Text(if(isEnglishMode) "Choose from Gallery. Image will be compressed." else "Gallery မှ ပုံရွေးချယ်တင်ပါ။ Image Size အလိုအလျောက် သေးသွားပါမည်။") },
                        confirmButton = { Button(onClick = { imagePicker.launch("image/*"); showAvatarDialog = false }) { Text(if(isEnglishMode) "Choose from Gallery" else "Gallery မှ ရွေးမည်") } },
                        dismissButton = { TextButton(onClick = { showAvatarDialog = false }) { Text(if(isEnglishMode) "Cancel" else "ပိတ်မည်") } }
                    )
                }

                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    NotificationBellButton(onClick = {
                        closeDrawer()
                        onNavigate("NOTIFICATION_CENTER")
                    })
                    Spacer(Modifier.height(2.dp))
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        TextButton(
                            onClick = onToggleLanguage,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier
                                .background(Color.White.copy(alpha = 0.1f), RoundedCornerShape(8.dp))
                                .height(34.dp)
                        ) {
                            Text(
                                text = if (isEnglishMode) "🇺🇸 EN" else "🇲🇲 MM",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = SecondaryColor
                            )
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = onToggleOffline,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                modifier = Modifier
                                    .background(Color.White.copy(alpha = 0.1f), RoundedCornerShape(8.dp))
                                    .height(34.dp)
                            ) {
                                Text(
                                    text = if (isOfflineMode) "🔴 Offline" else "🟢 Online",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color.White,
                                    maxLines = 1
                                )
                            }

                            TextButton(
                                onClick = {
                                    val next = !isOrderAudioSilent
                                    OrderAutoAudioPolicy.setSilent(context, next)

                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                modifier = Modifier
                                    .background(Color.White.copy(alpha = 0.1f), RoundedCornerShape(8.dp))
                                    .height(34.dp)
                            ) {
                                Text(
                                    text = if (isOrderAudioSilent) "🔇 Silent" else "🔊 Audio",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = if (isOrderAudioSilent) Color(0xFFFFCDD2) else SecondaryColor,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                        closeDrawer()
                        onNavigate("PROFILE_SETUP_SCREEN")
                    }
                    .padding(vertical = 4.dp, horizontal = 4.dp)
            ) {
                Text(
                    currentProfile?.name ?: if (isEnglishMode) "Driver" else "ယာဉ်မောင်း",
                    modifier = Modifier.weight(1f),
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(8.dp))
                Icon(Icons.Default.Edit, contentDescription = "Edit Profile", tint = Color.White, modifier = Modifier.size(18.dp))
            }

            Text("ID: ${currentUserAccount?.userId ?: "N/A"}", fontSize = 14.sp, color = Color.White.copy(alpha = 0.8f), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp))
            Spacer(modifier = Modifier.height(16.dp))

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(modifier = Modifier.weight(1f).background(Color.White.copy(alpha=0.1f), RoundedCornerShape(8.dp)).padding(8.dp)) {
                    Text("Driver Wallet", fontSize = 11.sp, color = Color.White.copy(alpha = 0.8f))
                    Text(formatKs(currentUserAccount?.balance ?: 0), fontSize = 16.sp, color = SecondaryColor, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha=0.1f)).clickable { closeDrawer(); onNavigate("CASH_WALLET_SCREEN") }.padding(8.dp)) {
                    Text("Cash Wallet", fontSize = 11.sp, color = Color.White.copy(alpha = 0.8f))
                    Text(formatKs(currentUserAccount?.cashWallet ?: 0), fontSize = 16.sp, color = SecondaryColor, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))

        DriverSidebarItem(
            Icons.Default.AccountBalanceWallet,
            if(isEnglishMode) "Manage Finances"
            else "ငွေကြေးစီမံရန်"
        ) {
            closeDrawer()
            onNavigate("TOP_UP_SCREEN")
        }

        val supportBadgeStr = if(unreadChatCount > 0) "($unreadChatCount)" else ""
        val supportTitle = if(unreadChatCount > 0) {
            if(isEnglishMode) "Support Chat (Unread)" else "Support Chat (စာအသစ်)"
        } else {
            if(isEnglishMode) "Support Chat" else "Support Chat"
        }
        DriverSidebarItem(icon = if (unreadChatCount > 0) Icons.Default.MarkChatUnread else Icons.AutoMirrored.Filled.Chat, title = supportTitle, badge = supportBadgeStr) {
            closeDrawer(); onNavigate("CHAT_SCREEN")
        }

        DriverSidebarItem(
            Icons.Default.DateRange,
            if(isEnglishMode) "Personal Report" else "ကိုယ်ပိုင် အစီရင်ခံစာ"
        ) {
            closeDrawer()
            onNavigate("PERSONAL_REPORT")
        }

        DriverSidebarItem(Icons.AutoMirrored.Filled.List, if(isEnglishMode) "Active Orders" else "လက်ရှိ Order များ", badge = if(activeCount > 0) "$activeCount" else "") {
            closeDrawer(); onNavigate("ACTIVE_ORDERS")
        }

        val unreadOrderCount = myOrdersUnreadBadge.toIntOrNull() ?: 0
        val orderBadgeStr = if (unreadOrderCount > 0) "($unreadOrderCount)" else ""
        val orderTitle = if (unreadOrderCount > 0) {
            if(isEnglishMode) "Your Orders (Unread)" else "သင့် Order များ (စာအသစ်)"
        } else {
            if(isEnglishMode) "Your Orders" else "သင့် Order များ"
        }
        DriverSidebarItem(icon = if (unreadOrderCount > 0) Icons.Default.MarkChatUnread else Icons.AutoMirrored.Filled.ListAlt, title = orderTitle, badge = orderBadgeStr) {
            closeDrawer(); onNavigateToMyOrders()
        }

        if (com.christayza.pickuptaxi.ui.screens.fakeorder.FakeOrderAccess
                .canCreate(currentUserAccount?.userId)) {
            DriverSidebarItem(
                Icons.Default.Settings,
                "App Order တင်ရန်"
            ) {
                closeDrawer()
                onNavigate("FAKE_ORDER_SCREEN")
            }
        }

        DriverSidebarItem(Icons.Default.DateRange, if(isEnglishMode) "Trip History" else "ခရီးစဉ် မှတ်တမ်းများ") {
            closeDrawer(); onNavigateToHistory()
        }
        if (onBackToAdmin != null) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            when (AccountRole.fromWire(currentUserAccount?.role)) {
                AccountRole.SUPER_ADMIN -> {
                    DriverSidebarItem(Icons.Default.Security, if(isEnglishMode) "Switch to SuperAdmin Mode" else "SuperAdmin ပုံစံသို့ ပြောင်းရန်") { closeDrawer(); onNavigate("SUPER_ADMIN_HUB") }
                }
                AccountRole.ADMIN -> {
                    DriverSidebarItem(Icons.Default.AdminPanelSettings, if(isEnglishMode) "Switch to Admin Mode" else "Admin ပုံစံသို့ ပြောင်းရန်") { closeDrawer(); onNavigate("ADMIN_HUB") }
                }
                AccountRole.MONITOR -> {
                    DriverSidebarItem(Icons.Default.AdminPanelSettings, if(isEnglishMode) "Switch to Monitor Mode" else "Monitor ပုံစံသို့ ပြောင်းရန်") { closeDrawer(); onNavigate("MONITOR_HUB") }
                }
                else -> Unit
            }
        }

        DriverSidebarItem(
            Icons.Default.Notifications,
            if (isEnglishMode) "Notification Settings" else "Notification အသံ သတ်မှတ်ရန်"
        ) {
            closeDrawer()
            onNavigate("NOTIFICATION_SOUND_SETTINGS")
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
        DriverSidebarItem(
            icon = Icons.Default.MenuBook,
            title = if (isEnglishMode) "Guide & Terms" else "အသုံးပြုပုံ နှင့် စည်းကမ်းချက်များ"
        ) {
            closeDrawer()
            onNavigate("GUIDE_TERMS")
        }

        DriverSidebarItem(Icons.AutoMirrored.Filled.ExitToApp, if(isEnglishMode) "Logout" else "အကောင့်ထွက်မည်", isDestructive = true) {
            closeDrawer(); onLogout()
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        DriverSidebarItem(
            icon = Icons.Default.RecordVoiceOver,
            title = "CallMeTaxi Zello"
        ) {
            closeDrawer()
            openCallMeExternalLink(
                context = context,
                url = CALLME_ZELLO_URL,
                preferredPackage = "com.loudtalks",
                failureMessage = if (isEnglishMode) "Unable to open Zello link." else "Zello link ကို ဖွင့်မရပါ။"
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = if (isEnglishMode) "App Version ${APP_VERSION}" else "App ဗားရှင်း ${APP_VERSION}",
                fontSize = 12.sp,
                color = Color.Gray,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Developed by Chris",
                fontSize = 12.sp,
                color = Color.Gray
            )
        }

        // Operator-requested inquiry shortcuts removed.

        Spacer(modifier = Modifier.height(12.dp))
    }
}
