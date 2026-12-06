package com.chris.mingalarpar.ui.screens.driver.dispatch

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.TextPrimary
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Person
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.material.icons.filled.ContentPaste
import com.chris.mingalarpar.utils.OrderPhoneInputPolicy

@Composable
fun DispatchFormFields(
    customerPhone: String, onCustomerPhoneChange: (String) -> Unit,
    onPickContact: () -> Unit,
    pickupAddress: String, onPickupAddressChange: (String) -> Unit,
    dropoffAddress: String, onDropoffAddressChange: (String) -> Unit,
    onPickPickupLocation: () -> Unit,
    onPickDropoffLocation: () -> Unit,
    isDongOrder: Boolean, onIsDongOrderChange: (Boolean) -> Unit,
    dongPriceStr: String, onDongPriceStrChange: (String) -> Unit,
    serviceFee: Int, onServiceFeeChange: (Int) -> Unit,
    userRole: String?,
    selectedExcludedDriversCount: Int,
    onShowDriverSelectDialog: () -> Unit
) {
    val orderPhoneClipboard = LocalClipboardManager.current

    OutlinedTextField(
        value = customerPhone,
        onValueChange = { onCustomerPhoneChange(OrderPhoneInputPolicy.extractPhone(it)) },
        label = { Text("Phone Number * (မဖြစ်မနေ ထည့်ရန်)") },
        modifier = Modifier.fillMaxWidth(),
        leadingIcon = {
            IconButton(onClick = {
                val pasted = orderPhoneClipboard.getText()?.text.orEmpty()
                onCustomerPhoneChange(OrderPhoneInputPolicy.extractPhone(pasted))
            }) {
                Icon(Icons.Default.ContentPaste, contentDescription = "Paste phone number")
            }
        },
        trailingIcon = {
            IconButton(onClick = onPickContact) {
                Icon(Icons.Default.Person, contentDescription = com.chris.mingalarpar.utils.AppText.t("Pick phone from contacts", "ဆက်သွယ်ရန်စာရင်းမှ ဖုန်းနံပါတ်ရွေးမည်"))
            }
        },
        shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone)
    )
    Spacer(modifier = Modifier.height(12.dp))

    OutlinedTextField(
        value = pickupAddress,
        onValueChange = onPickupAddressChange,
        label = { Text("စတင်မည့်နေရာ * (စာ သို့မဟုတ် Google Link)") },
        modifier = Modifier.fillMaxWidth(),
        trailingIcon = {
            IconButton(onClick = onPickPickupLocation) {
                Icon(Icons.Default.LocationOn, contentDescription = com.chris.mingalarpar.utils.AppText.t("Saved pickup location", "သိမ်းထားသော စမှတ်"))
            }
        },
        shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape
    )
    Spacer(modifier = Modifier.height(12.dp))

    OutlinedTextField(
        value = dropoffAddress,
        onValueChange = onDropoffAddressChange,
        label = { Text("ဆင်းမည့်နေရာ (စာ သို့မဟုတ် Google Link)") },
        modifier = Modifier.fillMaxWidth(),
        trailingIcon = {
            IconButton(onClick = onPickDropoffLocation) {
                Icon(Icons.Default.LocationOn, contentDescription = com.chris.mingalarpar.utils.AppText.t("Saved drop-off location", "သိမ်းထားသော ဆုံးမှတ်"))
            }
        },
        shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape
    )
    Spacer(modifier = Modifier.height(12.dp))

    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = isDongOrder,
            onCheckedChange = onIsDongOrderChange,
            colors = CheckboxDefaults.colors(checkedColor = com.chris.mingalarpar.ui.theme.MPBrand.Dong)
        )
        Text(com.chris.mingalarpar.utils.AppText.t("Create a fixed-fare order", "ဒုံး အော်ဒါ ဖြင့်တင်မည် (ပုံသေစျေး)"), fontWeight = FontWeight.Bold, color = if(isDongOrder) com.chris.mingalarpar.ui.theme.MPBrand.Dong else TextPrimary)
    }

    if (isDongOrder) {
        OutlinedTextField(
            value = dongPriceStr,
            onValueChange = onDongPriceStrChange,
            label = { Text(com.chris.mingalarpar.utils.AppText.t("Fixed fare amount (e.g. 5000)", "ဒုံးစျေး ငွေပမာဏ (ဥပမာ - 5000)")) },
            modifier = Modifier.fillMaxWidth(),
            shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
        )
    }
    Spacer(modifier = Modifier.height(12.dp))

    if (userRole == "Driver") {
        Text(com.chris.mingalarpar.utils.AppText.t("Driver order commission", "ယာဉ်မောင်း Order ကော်မရှင်"), fontWeight = FontWeight.Bold, color = TextPrimary)
        Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1000).forEach { fee ->
                val isSelected = serviceFee == fee
                OutlinedButton(
                    onClick = { onServiceFeeChange(fee) },
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (isSelected) PrimaryColor else Color.Transparent,
                        contentColor = if (isSelected) Color.White else PrimaryColor
                    ),
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text("$fee Ks", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
    }

    OutlinedTextField(
        value = if (selectedExcludedDriversCount == 0) "" else "$selectedExcludedDriversCount ဦး ရွေးချယ်ထားပါသည်",
        onValueChange = {},
        enabled = false,
        label = { Text(com.chris.mingalarpar.utils.AppText.t("Excluded drivers (tap to select)", "ဖယ်ချန်ထားလိုသော ယာဉ်မောင်းများ (ရွေးရန် နှိပ်ပါ)")) },
        modifier = Modifier.fillMaxWidth().clickable { onShowDriverSelectDialog() },
        shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape
    )
}
