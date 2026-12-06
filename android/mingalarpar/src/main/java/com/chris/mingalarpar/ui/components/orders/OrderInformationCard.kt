package com.chris.mingalarpar.ui.components.orders
import com.chris.mingalarpar.ui.theme.MPBrand

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.models.RideOrder
import com.chris.mingalarpar.ui.components.audio.AudioPlayerRow
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.TextPrimary
import com.chris.mingalarpar.utils.openDialerApp
import com.taxi.core.ui.components.orders.OrderCommissionDisplay
import com.taxi.core.ui.components.orders.TransferOrderUiPolicy

/** Full immutable Order information used by both active and archived private-chat screens. */
@Composable
fun OrderInformationCard(
    order: RideOrder,
    modifier: Modifier = Modifier
,
    compact: Boolean = false,
    onCustomerPhoneClick: (() -> Unit)? = null) {
    // Compact spacing preserves every existing information field.

    val context = LocalContext.current
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        elevation = CardDefaults.cardElevation(2.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider)
    ) {
        Column(modifier = Modifier.padding(if (compact) 5.dp else 12.dp)) {
            // Source-company badge + ride info only.
            // The transfer title/status rows are moved to the order detail/management
            // view so this card reads the same as a normal order's information.
            OrderTransferSection(order, headerOnly = true)
            Text(
                "ခရီးစဉ် အချက်အလက်များ",
                fontWeight = FontWeight.Bold,
                color = PrimaryColor,
                fontSize = if (compact) 13.sp else 14.sp
            )
            Spacer(modifier = Modifier.height(if (compact) 2.dp else 8.dp))

            if (order.customerPhone.isNotBlank()) {
                PhoneRow(
                    icon = Icons.Default.Person,
                    label = com.chris.mingalarpar.utils.AppText.t("Passenger phone: ${order.customerPhone}", "စီးမည့်သူ ဖုန်း (ခရီးသည်): ${order.customerPhone}"),
                    color = com.chris.mingalarpar.ui.theme.MPBrand.Success,
                    compact = compact,
                    onClick = { onCustomerPhoneClick?.invoke() ?: openDialerApp(context, order.customerPhone) }
                )
            }
            if (order.createdBy.isNotBlank() || order.creatorId.isNotBlank()) {
                PhoneRow(
                    icon = Icons.Default.PhoneAndroid,
                    label = com.chris.mingalarpar.utils.AppText.t("order creator: ${TransferOrderUiPolicy.participantLabel(order, creator = true)}", "အော်ဒါ တင်သူ: ${TransferOrderUiPolicy.participantLabel(order, creator = true)}"),
                    color = Color(0xFFE65100),
                    compact = compact,
                    onClick = { openDialerApp(context, TransferOrderUiPolicy.creatorPhone(order)) }
                )
            }
            if (order.customerPortalOrder && order.customerNote.isNotBlank()) {
                CustomerBookingNoteText(
                    order.customerNote,
                    prefix = com.chris.mingalarpar.utils.AppText.t("Customer note: ", "Customer မှတ်ချက်: "),
                    fontSize = if (compact) 12.sp else 13.sp
                )
            }
            OrderCommissionDisplay.text(order)?.let { line ->
                Text(line, fontWeight = FontWeight.Bold, color = Color(0xFF2E7D32), fontSize = if (compact) 13.sp else 14.sp,
                    modifier = Modifier.padding(vertical = if (compact) 2.dp else 6.dp))
            }
            if (TransferOrderUiPolicy.hasDriver(order)) {
                PhoneRow(
                    icon = Icons.Default.DirectionsCar,
                    label = com.chris.mingalarpar.utils.AppText.t("Driver: ${TransferOrderUiPolicy.participantLabel(order, creator = false)}", "ယာဉ်မောင်း: ${TransferOrderUiPolicy.participantLabel(order, creator = false)}"),
                    color = PrimaryColor,
                    compact = compact,
                    onClick = { openDialerApp(context, TransferOrderUiPolicy.driverPhone(order)) }
                )
            }

            if (order.pickupAddress.isNotBlank()) {
                LocationRow(
                    context = context,
                    label = com.chris.mingalarpar.utils.AppText.t("Pickup point (tap to copy/open):", "စမှတ် (နှိပ်၍ ကူးယူ/ဖွင့်ရန်):"),
                    value = order.pickupAddress,
                    openLink = order.pickupMapLink,
                    tint = PrimaryColor,
                    copiedMessage = "စမှတ် ကို Copy ကူးပြီးပါပြီ",
                    clipboard = clipboard,
                    compact = compact,
                    showLabel = !compact
                )
            }
            if (order.dropoffAddress.isNotBlank()) {
                LocationRow(
                    context = context,
                    label = com.chris.mingalarpar.utils.AppText.t("Drop-off point (tap to copy/open):", "ဆုံးမှတ် (နှိပ်၍ ကူးယူ/ဖွင့်ရန်):"),
                    value = order.dropoffAddress,
                    openLink = order.dropoffMapLink,
                    tint = com.chris.mingalarpar.ui.theme.MPBrand.Danger,
                    copiedMessage = "ဆုံးမှတ် ကို Copy ကူးပြီးပါပြီ",
                    clipboard = clipboard,
                    compact = compact,
                    showLabel = !compact
                )
            }

            if (order.audioBase64.isNotBlank()) {
                Spacer(modifier = Modifier.height(if (compact) 3.dp else 12.dp))
                if (!compact) {
                    Text(com.chris.mingalarpar.utils.AppText.t("order voice recording:", "အော်ဒါ အသံဖိုင် (အသံဖိုင်):"), fontSize = 11.sp, color = Color.Gray)
                    Spacer(modifier = Modifier.height(4.dp))
                }
                AudioPlayerRow(audioBase64 = order.audioBase64, context = context)
            }
        }
    }
}

@Composable
private fun PhoneRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    color: Color,
    compact: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = if (compact) 2.dp else 6.dp)
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(if (compact) 16.dp else 18.dp)
        )
        Spacer(modifier = Modifier.width(if (compact) 6.dp else 8.dp))
        Text(
            label,
            fontWeight = FontWeight.Bold,
            color = color,
            fontSize = if (compact) 13.sp else 14.sp
        )
    }
}

@Composable
private fun LocationRow(
    context: Context,
    label: String,
    value: String,
    openLink: String = "",
    tint: Color,
    copiedMessage: String,
    clipboard: android.content.ClipboardManager,
    compact: Boolean = false,
    showLabel: Boolean = true
) {
    val resolvedOpenLink = openLink.ifBlank {
        value.takeIf { it.contains("http://") || it.contains("https://") }.orEmpty()
    }
    val isLink = resolvedOpenLink.isNotBlank()
    Row(
        verticalAlignment = Alignment.Top,
        modifier = Modifier.fillMaxWidth().clickable {
            if (isLink) {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(resolvedOpenLink))) }
            } else {
                clipboard.setPrimaryClip(ClipData.newPlainText("MingalarParTaxi", value))
                Toast.makeText(context, copiedMessage, Toast.LENGTH_SHORT).show()
            }
        }.padding(vertical = if (compact) 2.dp else 6.dp)
    ) {
        Icon(
            Icons.Default.LocationOn,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(if (compact) 16.dp else 18.dp)
        )
        Spacer(modifier = Modifier.width(if (compact) 6.dp else 8.dp))
        Column {
            if (showLabel) {
                Text(label, fontSize = 11.sp, color = Color.Gray)
            }
            Text(
                value,
                color = if (isLink) MPBrand.Red else TextPrimary,
                textDecoration = if (isLink) TextDecoration.Underline else TextDecoration.None,
                fontSize = if (compact) 12.sp else 13.sp
            )
        }
    }
}
