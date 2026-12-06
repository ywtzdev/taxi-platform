package com.chris.mingalarpar.ui.screens.auth

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.ui.theme.MPBrand

internal object MingalarparSocialIcons {
    val Telegram: ImageVector by lazy {
        ImageVector.Builder(
            name = "TelegramIcon",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(21.93f, 4.33f)
                curveTo(22.15f, 3.41f, 21.33f, 2.66f, 20.43f, 3.01f)
                lineTo(2.69f, 9.86f)
                curveTo(1.74f, 10.23f, 1.77f, 11.58f, 2.74f, 11.9f)
                lineTo(7.28f, 13.39f)
                lineTo(17.75f, 6.82f)
                curveTo(18.18f, 6.55f, 18.61f, 7.11f, 18.24f, 7.45f)
                lineTo(9.79f, 15.17f)
                lineTo(9.46f, 19.65f)
                curveTo(9.41f, 20.36f, 10.27f, 20.75f, 10.79f, 20.26f)
                lineTo(13.42f, 17.77f)
                lineTo(17.92f, 21.08f)
                curveTo(18.68f, 21.64f, 19.77f, 21.21f, 19.97f, 20.29f)
                close()
            }
        }.build()
    }

    val TikTok: ImageVector by lazy {
        ImageVector.Builder(
            name = "TikTokIcon",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(16.6f, 5.82f)
                curveTo(15.92f, 5.04f, 15.54f, 4.04f, 15.54f, 3.0f)
                horizontalLineTo(12.45f)
                verticalLineTo(15.4f)
                curveTo(12.45f, 16.73f, 11.37f, 17.8f, 10.05f, 17.8f)
                curveTo(8.72f, 17.8f, 7.65f, 16.73f, 7.65f, 15.4f)
                curveTo(7.65f, 14.07f, 8.72f, 13.0f, 10.05f, 13.0f)
                curveTo(10.31f, 13.0f, 10.56f, 13.04f, 10.8f, 13.12f)
                verticalLineTo(9.95f)
                curveTo(10.55f, 9.92f, 10.3f, 9.9f, 10.05f, 9.9f)
                curveTo(7.01f, 9.9f, 4.55f, 12.36f, 4.55f, 15.4f)
                curveTo(4.55f, 18.44f, 7.01f, 20.9f, 10.05f, 20.9f)
                curveTo(13.09f, 20.9f, 15.55f, 18.44f, 15.55f, 15.4f)
                verticalLineTo(9.12f)
                curveTo(16.76f, 9.99f, 18.24f, 10.5f, 19.84f, 10.5f)
                verticalLineTo(7.42f)
                curveTo(18.54f, 7.42f, 17.39f, 6.81f, 16.6f, 5.82f)
                close()
            }
        }.build()
    }
}

internal object MingalarparContactLinks {
    const val VIBER_URI = "viber://chat?number=%2B959000000111"
    const val VIBER_FALLBACK_URI = "viber://contact?number=%2B959000000111"
    const val VIBER_ADD_URI = "viber://add?number=959000000111"
    const val VIBER_STORE_URL = "https://play.google.com/store/apps/details?id=com.viber.voip"
    const val TELEGRAM_URL = "https://t.me/+959000000111"
    const val IN_APP_TELEGRAM_GROUP_URL = "https://t.me/+nHC3fPQ5owg5YTQ9"
    const val ZELLO_URL = "https://on.zello.com/5683oxq"
    const val TIKTOK_URL = "https://www.tiktok.com/@mingalarpartaxi?_r=1&_t=ZS-9BrjIzabqNw"

    const val PKG_VIBER = "com.viber.voip"
    const val PKG_TELEGRAM = "org.telegram.messenger"
    const val PKG_TELEGRAM_WEB = "org.telegram.messenger.web"
    const val PKG_ZELLO = "com.loudtalks"
    const val PKG_TIKTOK_GLOBAL = "com.zhiliaoapp.musically"
    const val PKG_TIKTOK_ASIA = "com.ss.android.ugc.trill"

    fun openViber(context: Context) {
        val attempts = listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse(VIBER_URI)).setPackage(PKG_VIBER),
            Intent(Intent.ACTION_VIEW, Uri.parse(VIBER_URI)),
            Intent(Intent.ACTION_VIEW, Uri.parse(VIBER_FALLBACK_URI)).setPackage(PKG_VIBER),
            Intent(Intent.ACTION_VIEW, Uri.parse(VIBER_FALLBACK_URI)),
            Intent(Intent.ACTION_VIEW, Uri.parse(VIBER_ADD_URI)).setPackage(PKG_VIBER),
            Intent(Intent.ACTION_VIEW, Uri.parse(VIBER_ADD_URI))
        )
        if (tryStartAny(context, attempts)) return
        Toast.makeText(context, "Viber App မရှိသေးပါသဖြင့် Viber ထည့်သွင်းရန် ဖွင့်ပေးနေပါသည်။", Toast.LENGTH_SHORT).show()
        tryStartAny(context, listOf(Intent(Intent.ACTION_VIEW, Uri.parse(VIBER_STORE_URL))))
    }

    fun openTelegram(context: Context, url: String = TELEGRAM_URL) {
        val uri = Uri.parse(url)
        val attempts = listOf(
            Intent(Intent.ACTION_VIEW, uri).setPackage(PKG_TELEGRAM),
            Intent(Intent.ACTION_VIEW, uri).setPackage(PKG_TELEGRAM_WEB),
            Intent(Intent.ACTION_VIEW, uri)
        )
        if (!tryStartAny(context, attempts)) {
            Toast.makeText(context, "Telegram ကို ဖွင့်၍မရပါ။", Toast.LENGTH_SHORT).show()
        }
    }

    fun openZello(context: Context) {
        val uri = Uri.parse(ZELLO_URL)
        val attempts = listOf(
            Intent(Intent.ACTION_VIEW, uri).setPackage(PKG_ZELLO),
            Intent(Intent.ACTION_VIEW, uri)
        )
        if (!tryStartAny(context, attempts)) {
            Toast.makeText(context, "Zello ကို ဖွင့်၍မရပါ။", Toast.LENGTH_SHORT).show()
        }
    }

    fun openTikTok(context: Context) {
        val uri = Uri.parse(TIKTOK_URL)
        val attempts = listOf(
            Intent(Intent.ACTION_VIEW, uri).setPackage(PKG_TIKTOK_GLOBAL),
            Intent(Intent.ACTION_VIEW, uri).setPackage(PKG_TIKTOK_ASIA),
            Intent(Intent.ACTION_VIEW, uri)
        )
        if (!tryStartAny(context, attempts)) {
            Toast.makeText(context, "TikTok ကို ဖွင့်၍မရပါ။", Toast.LENGTH_SHORT).show()
        }
    }

    private fun tryStartAny(context: Context, intents: List<Intent>): Boolean {
        for (raw in intents) {
            val intent = Intent(raw).apply {
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            try {
                context.startActivity(intent)
                return true
            } catch (_: ActivityNotFoundException) {
                // Try next handler / browser fallback.
            } catch (_: SecurityException) {
                // Try next handler / browser fallback.
            } catch (_: Exception) {
                // Try next handler / browser fallback.
            }
        }
        return false
    }
}

private val ViberPurple = Color(0xFF7360F2)
private val TelegramBlue = Color(0xFF229ED9)
private val ZelloAmber = Color(0xFFF59E0B)
private val TikTokBlack = Color(0xFF111827)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WelcomeContactUsSection(
    modifier: Modifier = Modifier,
    onDarkBrand: Boolean = false
) {
    val context = LocalContext.current
    var showContactSheet by remember { mutableStateOf(false) }

    val pillColor = if (onDarkBrand) MPBrand.White.copy(alpha = 0.14f) else MPBrand.SoftRed
    val pillBorder = if (onDarkBrand) MPBrand.White.copy(alpha = 0.52f) else MPBrand.Navy.copy(alpha = 0.22f)
    val badgeBg = if (onDarkBrand) MPBrand.White.copy(alpha = 0.18f) else MPBrand.Red.copy(alpha = 0.12f)
    val badgeTint = if (onDarkBrand) MPBrand.White else MPBrand.Red
    val titleColor = if (onDarkBrand) MPBrand.White else MPBrand.Navy
    val subtitleColor = if (onDarkBrand) MPBrand.White.copy(alpha = 0.80f) else MPBrand.Muted
    val chevronColor = if (onDarkBrand) MPBrand.White.copy(alpha = 0.86f) else MPBrand.Navy.copy(alpha = 0.7f)

    Surface(
        onClick = { showContactSheet = true },
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        color = pillColor,
        border = BorderStroke(1.dp, pillBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(badgeBg, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.SupportAgent,
                        contentDescription = null,
                        tint = badgeTint,
                        modifier = Modifier.size(19.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        text = "ဆက်သွယ်ရန်",
                        color = titleColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1
                    )
                    Text(
                        text = "Viber • Telegram • Zello • TikTok",
                        color = subtitleColor,
                        fontSize = 10.sp,
                        maxLines = 1
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                MiniContactDot(ViberPurple, Icons.Default.Forum)
                MiniContactDot(TelegramBlue, MingalarparSocialIcons.Telegram)
                MiniContactDot(ZelloAmber, Icons.Default.RecordVoiceOver)
                MiniContactDot(TikTokBlack, MingalarparSocialIcons.TikTok)
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = chevronColor,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }

    if (showContactSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showContactSheet = false },
            sheetState = sheetState,
            containerColor = MPBrand.White,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            text = "ဆက်သွယ်ရန်",
                            color = MPBrand.Navy,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            text = "Mingalar Par Taxi Group",
                            color = MPBrand.Muted,
                            fontSize = 12.sp
                        )
                    }
                    IconButton(
                        onClick = { showContactSheet = false },
                        modifier = Modifier
                            .size(36.dp)
                            .background(MPBrand.SurfaceSoft, CircleShape)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "ပိတ်မည်",
                            tint = MPBrand.Navy,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Spacer(Modifier.height(2.dp))

                ContactChannelCard(
                    title = "Viber",
                    actionLabel = "ဖွင့်ရန်",
                    badgeColor = ViberPurple,
                    icon = Icons.Default.Forum,
                    onClick = {
                        showContactSheet = false
                        MingalarparContactLinks.openViber(context)
                    }
                )
                ContactChannelCard(
                    title = "Telegram",
                    actionLabel = "ဖွင့်ရန်",
                    badgeColor = TelegramBlue,
                    icon = MingalarparSocialIcons.Telegram,
                    onClick = {
                        showContactSheet = false
                        MingalarparContactLinks.openTelegram(context)
                    }
                )
                ContactChannelCard(
                    title = "Zello",
                    actionLabel = "ဖွင့်ရန်",
                    badgeColor = ZelloAmber,
                    icon = Icons.Default.RecordVoiceOver,
                    onClick = {
                        showContactSheet = false
                        MingalarparContactLinks.openZello(context)
                    }
                )
                ContactChannelCard(
                    title = "TikTok",
                    actionLabel = "ဖွင့်ရန်",
                    badgeColor = TikTokBlack,
                    icon = MingalarparSocialIcons.TikTok,
                    onClick = {
                        showContactSheet = false
                        MingalarparContactLinks.openTikTok(context)
                    }
                )

                Spacer(Modifier.height(2.dp))
                OutlinedButton(
                    onClick = { showContactSheet = false },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                    shape = RoundedCornerShape(23.dp),
                    border = BorderStroke(1.dp, MPBrand.Divider)
                ) {
                    Text(
                        text = "ပိတ်မည်",
                        color = MPBrand.Navy,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniContactDot(color: Color, icon: ImageVector) {
    Box(
        modifier = Modifier
            .size(19.dp)
            .background(color, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(11.dp)
        )
    }
}

@Composable
private fun ContactChannelCard(
    title: String,
    actionLabel: String,
    badgeColor: Color,
    icon: ImageVector,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MPBrand.SoftBackground,
        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.28f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(badgeColor, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(21.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    text = title,
                    color = MPBrand.Ink,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1
                )
            }
            Spacer(Modifier.width(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = actionLabel,
                    color = badgeColor,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = badgeColor,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
