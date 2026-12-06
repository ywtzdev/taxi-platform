package com.chris.mingalarpar.ui.screens.driver.meter

import com.taxi.core.core.domain.AccountRole
import com.chris.mingalarpar.core.backend.V39BusinessApi

import androidx.compose.material.icons.automirrored.filled.ExitToApp

import androidx.compose.material.icons.automirrored.filled.Chat

import androidx.compose.material.icons.automirrored.filled.ListAlt

import androidx.compose.material.icons.automirrored.filled.List

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.core.concurrency.rememberGuardedCoroutineScope
import com.chris.mingalarpar.models.APP_VERSION
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.ui.components.NotificationBellButton
import com.chris.mingalarpar.ui.components.media.rememberBase64ImageBitmap
import com.chris.mingalarpar.ui.screens.driver.DriverSidebarItem
import com.chris.mingalarpar.ui.theme.MPBrand
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.ImageScale
import io.appwrite.ID
import io.appwrite.Query
import io.appwrite.models.InputFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.NumberFormat
import java.util.Locale
import coil.compose.AsyncImage
import androidx.compose.runtime.LaunchedEffect

private const val MINGALARPAR_ZELLO_URL = "https://on.zello.com/5683oxq"

private fun openMingalarparExternalLink(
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
    val scope = rememberGuardedCoroutineScope()
    val numberFormat = remember { NumberFormat.getNumberInstance(Locale.US) }
    var drawerCoinBalance by remember(currentUserAccount?.userId) { mutableIntStateOf(currentUserAccount?.coinBalance ?: 0) }
    LaunchedEffect(currentUserAccount?.userId) {
        if (!currentUserAccount?.userId.isNullOrBlank()) {
            runCatching { V39BusinessApi.call("COIN_STATUS") }
                .onSuccess { drawerCoinBalance = it.optInt("coinBalance", drawerCoinBalance) }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MPBrand.Background)
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    brush = androidx.compose.ui.graphics.Brush.linearGradient(
                        listOf(MPBrand.Navy, Color(0xFF0B315B), MPBrand.Blue)
                    )
                )
                .padding(horizontal = 20.dp, vertical = 22.dp)
                .padding(top = 22.dp)
        ) {
            val ctx = LocalContext.current
            val profileImagePrefs = remember(ctx) { ctx.getSharedPreferences("MINGALARPAR_PROFILE_IMAGE_CACHE_V1", Context.MODE_PRIVATE) }
            val profileImageCacheKey = remember(currentUserAccount?.phone) { "profile_image_" + currentUserAccount?.phone.orEmpty() }
            var localProfilePic by remember(profileImageCacheKey) { mutableStateOf(currentProfile?.profilePicBase64.orEmpty().ifBlank { profileImagePrefs.getString(profileImageCacheKey, "").orEmpty() }) }
            var showAvatarDialog by remember { mutableStateOf(false) }
            LaunchedEffect(currentProfile?.profilePicBase64, profileImageCacheKey) {
                val serverImage = currentProfile?.profilePicBase64.orEmpty().trim()
                if (serverImage.isNotBlank()) { localProfilePic = serverImage; profileImagePrefs.edit().putString(profileImageCacheKey, serverImage).apply() }
                else if (localProfilePic.isBlank()) localProfilePic = profileImagePrefs.getString(profileImageCacheKey, "").orEmpty()
            }
            val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
                uri ?: return@rememberLauncherForActivityResult
                scope.launch {
                    try {
                        val compressedBase64 = withContext(Dispatchers.IO) {
                            val scaled = ImageScale.decodeScaled(ctx, uri, maxEdge = 640) ?: return@withContext null
                            try {
                                ImageScale.jpegBase64(scaled, quality = 70)
                            } finally {
                                if (!scaled.isRecycled) scaled.recycle()
                            }
                        }
                        if (compressedBase64.isNullOrBlank()) {
                            Toast.makeText(
                                ctx,
                                if (isEnglishMode) "Unable to load selected image." else "ရွေးချယ်ထားသောပုံ ဖတ်၍မရပါ။",
                                Toast.LENGTH_SHORT
                            ).show()
                            return@launch
                        }
                        localProfilePic = compressedBase64
                        profileImagePrefs.edit().putString(profileImageCacheKey, compressedBase64).apply()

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
                        com.taxi.core.core.logging.AppLog.w("MeterDrawer", "Profile image update failed", e)
                        Toast.makeText(
                            ctx,
                            if (isEnglishMode) "Failed to upload profile picture." else "ကိုယ်ရေးပုံ တင်၍မရပါ။ ထပ်ကြိုးစားပါ။",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                Box(
                    modifier = Modifier.size(84.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.18f), CircleShape).clickable { showAvatarDialog = true },
                    contentAlignment = Alignment.Center
                ) {
                    val profileImageSource = remember(localProfilePic) {
                        localProfilePic.trim().takeUnless { android.net.Uri.parse(it).host.equals("api.mmfootball.xyz", ignoreCase = true) }.orEmpty()
                    }
                    when {
                        profileImageSource.startsWith("https://", true) || profileImageSource.startsWith("http://", true) ->
                            AsyncImage(model = profileImageSource, contentDescription = "Profile", modifier = Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Crop)
                        profileImageSource.isNotBlank() -> {
                            val bitmap = rememberBase64ImageBitmap(profileImageSource, maxEdge = 512)
                            if (bitmap != null) Image(bitmap, "Profile", modifier = Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Crop)
                            else Icon(Icons.Default.Person, "Profile", modifier = Modifier.size(44.dp), tint = Color.White)
                        }
                        else -> Icon(Icons.Default.Person, "Profile", modifier = Modifier.size(44.dp), tint = Color.White)
                    }
                    Icon(Icons.Default.Edit, "Edit Profile", tint = Color.White, modifier = Modifier.align(Alignment.BottomEnd).size(22.dp).background(Color(0xFFC81E1E), CircleShape).padding(3.dp))
                }

                if (showAvatarDialog) {
                    AlertDialog(
                        onDismissRequest = { showAvatarDialog = false },
                        title = { Text(if(isEnglishMode) "Select Profile Picture" else "ကိုယ်ရေးပုံ ရွေးချယ်ရန်", color = MPBrand.Navy, fontWeight = FontWeight.ExtraBold) },
                        text = { Text(if(isEnglishMode) "Choose from Gallery. Image will be compressed." else "Gallery မှ ပုံရွေးချယ်တင်ပါ။ Image Size အလိုအလျောက် သေးသွားပါမည်။", color = MPBrand.Muted, fontSize = 14.sp) },
                        confirmButton = {
                            Button(
                                onClick = { imagePicker.launch("image/*"); showAvatarDialog = false },
                                shape = MPBrand.ButtonShape,
                                colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Gold, contentColor = MPBrand.Navy)
                            ) { Text(if(isEnglishMode) "Choose from Gallery" else "Gallery မှ ရွေးမည်", fontWeight = FontWeight.Bold) }
                        },
                        dismissButton = { TextButton(onClick = { showAvatarDialog = false }) { Text(if(isEnglishMode) "Cancel" else "ပိတ်မည်", color = MPBrand.Muted) } },
                        shape = MPBrand.CardShape,
                        containerColor = MPBrand.White
                    )
                }

                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        NotificationBellButton(onClick = {
                            closeDrawer()
                            onNavigate("NOTIFICATION_CENTER")
                        })
                        Spacer(Modifier.width(4.dp))
                        TextButton(
                            onClick = { closeDrawer(); onNavigate("COIN_REDEEM") },
                            modifier = Modifier
                                .height(38.dp)
                                .background(Color.White.copy(alpha = 0.12f), MPBrand.ChipShape)
                                .border(1.dp, MPBrand.Gold.copy(alpha = 0.7f), MPBrand.ChipShape)
                        ) {
                            Text("🪙 ${numberFormat.format(drawerCoinBalance)}", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, color = MPBrand.Gold)
                        }
                    }
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        TextButton(
                            onClick = onToggleLanguage,
                            modifier = Modifier
                                .height(38.dp)
                                .widthIn(min = 76.dp)
                                .background(Color.White.copy(alpha = 0.12f), MPBrand.ChipShape)
                                .border(1.dp, MPBrand.Gold.copy(alpha = 0.7f), MPBrand.ChipShape),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                        ) {
                            Text(
                                text = if (isEnglishMode) "🇺🇸 EN" else "🇲🇲 MM",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = MPBrand.Gold,
                                maxLines = 1
                            )
                        }
                        MingalarparDrawerOfflineSilentControls(
                            isOfflineMode = isOfflineMode,
                            onToggleOffline = onToggleOffline
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))
            Spacer(modifier = Modifier.height(3.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MPBrand.ChipShape)
                    .clickable {
                        closeDrawer()
                        onNavigate("PROFILE_SETUP_SCREEN")
                    }
                    .padding(vertical = 3.dp)
            ) {
                Text(
                    currentProfile?.name ?: if(isEnglishMode) "Driver" else "ယာဉ်မောင်း",
                    fontSize = 23.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(8.dp))
                Icon(Icons.Default.Edit, contentDescription = "Edit Profile", tint = Color.White, modifier = Modifier.size(18.dp))
            }

            Text(com.chris.mingalarpar.utils.AppText.t("ID: ${currentUserAccount?.userId ?: "N/A"}", "ID: ${currentUserAccount?.userId ?: "မရှိ"}"), fontSize = 13.sp, color = Color.White.copy(alpha = 0.78f), fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(16.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MPBrand.CardShape)
                    .background(Color.White.copy(alpha = 0.12f))
                    .border(1.dp, Color.White.copy(alpha = 0.18f), MPBrand.CardShape)
                    .clickable { closeDrawer(); onNavigate("WALLET_SCREEN") }
                    .padding(horizontal = 13.dp, vertical = 11.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Wallet", fontSize = 12.sp, color = Color.White.copy(alpha = 0.78f), fontWeight = FontWeight.ExtraBold)
                    Text("${numberFormat.format(currentUserAccount?.balance ?: 0)} Ks", fontSize = 18.sp, color = MPBrand.Gold, fontWeight = FontWeight.ExtraBold)
                }
            }
        }
        HorizontalDivider(thickness = 3.dp, color = MPBrand.Gold)
        Text(
            if (isEnglishMode) "DRIVER TOOLS" else "ယာဉ်မောင်း လုပ်ဆောင်ချက်များ",
            modifier = Modifier.padding(start = 20.dp, top = 18.dp, bottom = 5.dp),
            color = MPBrand.Muted,
            fontSize = 12.sp,
            fontWeight = FontWeight.ExtraBold
        )

        DriverSidebarItem(
            Icons.Default.AccountBalanceWallet,
            if(isEnglishMode) "Manage Finances"
            else "ငွေကြေးစီမံရန်"
        ) {
            closeDrawer()
            onNavigate("WALLET_SCREEN")
        }

        val supportBadgeStr = if(unreadChatCount > 0) "($unreadChatCount)" else ""
        val supportTitle = if(unreadChatCount > 0) {
            if(isEnglishMode) "Support Chat (Unread)" else "Support Chat (စာအသစ်)"
        } else {
            if(isEnglishMode) "Support Chat" else "အကူအညီ စကားဝိုင်း"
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

        DriverSidebarItem(Icons.Default.DateRange, if(isEnglishMode) "Trip History" else "ခရီးစဉ် မှတ်တမ်းများ") {
            closeDrawer(); onNavigateToHistory()
        }
        if (onBackToAdmin != null) {
            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MPBrand.Divider)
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

        DriverSidebarItem(Icons.Default.Settings, if (isEnglishMode) "Settings" else "ဆက်တင်များ") {
            closeDrawer(); onNavigate("APP_SETTINGS")
        }
        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(color = MPBrand.Divider)

        DriverSidebarItem(
            Icons.AutoMirrored.Filled.ExitToApp,
            if(isEnglishMode) "Logout" else "အကောင့်ထွက်မည်",
            isDestructive = true
        ) {
            closeDrawer(); onLogout()
        }

        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            color = MPBrand.Divider
        )

        DriverSidebarItem(
            icon = Icons.Default.RecordVoiceOver,
            title = "Mingalarpar Zello"
        ) {
            closeDrawer()
            openMingalarparExternalLink(
                context = context,
                url = MINGALARPAR_ZELLO_URL,
                preferredPackage = "com.loudtalks",
                failureMessage = if (isEnglishMode) "Unable to open Zello link." else "Zello link ကို ဖွင့်မရပါ။"
            )
        }

        DriverSidebarItem(
            icon = com.chris.mingalarpar.ui.screens.auth.MingalarparSocialIcons.Telegram,
            title = "Mingalarpar Telegram"
        ) {
            closeDrawer()
            com.chris.mingalarpar.ui.screens.auth.MingalarparContactLinks.openTelegram(
                context = context,
                url = com.chris.mingalarpar.ui.screens.auth.MingalarparContactLinks.IN_APP_TELEGRAM_GROUP_URL
            )
        }

        DriverSidebarItem(
            icon = com.chris.mingalarpar.ui.screens.auth.MingalarparSocialIcons.TikTok,
            title = "Mingalarpar TikTok"
        ) {
            closeDrawer()
            com.chris.mingalarpar.ui.screens.auth.MingalarparContactLinks.openTikTok(context)
        }

        Column(
            modifier = Modifier
                .padding(top = 6.dp, bottom = 5.dp)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = if(isEnglishMode) "Version ${APP_VERSION}" else "ဗားရှင်း ${APP_VERSION}",
                fontSize = 12.sp,
                color = MPBrand.Muted,
                fontWeight = FontWeight.ExtraBold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Developed by Chris",
                fontSize = 12.sp,
                color = MPBrand.Muted
            )
        }

    }
}

@androidx.compose.runtime.Composable
private fun MingalarparDrawerOfflineSilentControls(
    isOfflineMode: Boolean,
    onToggleOffline: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val silentState = androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(
            com.chris.mingalarpar.utils.OrderAutoAudioPolicy.isSilent(context)
        )
    }

    androidx.compose.foundation.layout.Row(
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
    ) {
        androidx.compose.material3.TextButton(
            onClick = onToggleOffline,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 7.dp, vertical = 0.dp),
            modifier = androidx.compose.ui.Modifier
                .height(34.dp)
                .background(
                    if (isOfflineMode) androidx.compose.ui.graphics.Color(0xFFFFE5E5)
                    else androidx.compose.ui.graphics.Color(0xFFE8F5E9),
                    androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
                )
        ) {
            androidx.compose.material3.Text(
                text = if (isOfflineMode) "Offline" else "Online",
                maxLines = 1,
                softWrap = false,
                fontSize = 10.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                color = if (isOfflineMode) androidx.compose.ui.graphics.Color(0xFFC62828)
                else androidx.compose.ui.graphics.Color(0xFF2E7D32)
            )
        }

        androidx.compose.material3.TextButton(
            onClick = {
                val next = !silentState.value
                com.chris.mingalarpar.utils.OrderAutoAudioPolicy.setSilent(context, next)
                silentState.value = next
            },
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 7.dp, vertical = 0.dp),
            modifier = androidx.compose.ui.Modifier
                .height(34.dp)
                .background(
                    if (silentState.value) androidx.compose.ui.graphics.Color(0xFFFFF3E0)
                    else androidx.compose.ui.graphics.Color(0xFFE3F2FD),
                    androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
                )
        ) {
            androidx.compose.material3.Text(
                text = if (silentState.value) "Silent" else "Audio",
                maxLines = 1,
                softWrap = false,
                fontSize = 10.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                color = if (silentState.value) androidx.compose.ui.graphics.Color(0xFFB85C00)
                else androidx.compose.ui.graphics.Color(0xFF1565C0)
            )
        }
    }
}

