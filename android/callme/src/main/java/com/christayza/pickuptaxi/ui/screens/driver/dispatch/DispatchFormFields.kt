package com.christayza.pickuptaxi.ui.screens.driver.dispatch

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
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.TextPrimary
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.ContentPaste

@Composable
fun DispatchFormFields(
    customerPhone: String, onCustomerPhoneChange: (String) -> Unit,
    onPickContact: () -> Unit,
    onPastePhone: () -> Unit = {},
    pickupAddress: String, onPickupAddressChange: (String) -> Unit,
    dropoffAddress: String, onDropoffAddressChange: (String) -> Unit,
    onPickPickupLocation: () -> Unit,
    onPickDropoffLocation: () -> Unit,
    isDongOrder: Boolean, onIsDongOrderChange: (Boolean) -> Unit,
    dongPriceStr: String, onDongPriceStrChange: (String) -> Unit,
    useCustomServiceFee: Boolean, onUseCustomServiceFeeChange: (Boolean) -> Unit,
    customServiceFeeStr: String, onCustomServiceFeeStrChange: (String) -> Unit,
    serviceFee: Int, onServiceFeeChange: (Int) -> Unit,
    userRole: String?,
    selectedExcludedDriversCount: Int,
    onShowDriverSelectDialog: () -> Unit
) {
    OutlinedTextField(
        value = customerPhone,
        onValueChange = onCustomerPhoneChange,
        label = { Text("Phone Number * (မဖြစ်မနေ ထည့်ရန်)") },
        modifier = Modifier.fillMaxWidth(),
        // One tap pastes the number out of whatever text was copied.
        leadingIcon = {
            IconButton(onClick = onPastePhone) {
                Icon(Icons.Default.ContentPaste, contentDescription = "Paste phone number")
            }
        },
        trailingIcon = {
            IconButton(onClick = onPickContact) {
                Icon(Icons.Default.Person, contentDescription = "Pick phone from contacts")
            }
        },
        shape = RoundedCornerShape(12.dp),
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
                Icon(Icons.Default.LocationOn, contentDescription = "Saved pickup location")
            }
        },
        shape = RoundedCornerShape(12.dp)
    )
    Spacer(modifier = Modifier.height(12.dp))

    OutlinedTextField(
        value = dropoffAddress,
        onValueChange = onDropoffAddressChange,
        label = { Text("ဆင်းမည့်နေရာ (စာ သို့မဟုတ် Google Link)") },
        modifier = Modifier.fillMaxWidth(),
        trailingIcon = {
            IconButton(onClick = onPickDropoffLocation) {
                Icon(Icons.Default.LocationOn, contentDescription = "Saved dropoff location")
            }
        },
        shape = RoundedCornerShape(12.dp)
    )
    Spacer(modifier = Modifier.height(12.dp))

    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = isDongOrder,
            onCheckedChange = onIsDongOrderChange,
            colors = CheckboxDefaults.colors(checkedColor = Color(0xFF9C27B0))
        )
        Text("ဒုံး Order ဖြင့်တင်မည် (ပုံသေစျေး)", fontWeight = FontWeight.Bold, color = if(isDongOrder) Color(0xFF9C27B0) else TextPrimary)
    }

    if (isDongOrder) {
        OutlinedTextField(
            value = dongPriceStr,
            onValueChange = onDongPriceStrChange,
            label = { Text("ဒုံးစျေး Amount (ဥပမာ - 5000)") },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
        )
    }
    Spacer(modifier = Modifier.height(12.dp))

    if (userRole == "Driver") {
        Text("ဝန်ဆောင်ခ / Service fees (Optional)", fontWeight = FontWeight.Bold, color = TextPrimary)
        Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            // Hidden default 500; visible FULL presets 1000/1500 only.
            listOf(1_000, 1_500).forEach { fee ->
                val isSelected = !useCustomServiceFee && serviceFee == fee
                OutlinedButton(
                    onClick = {
                        onUseCustomServiceFeeChange(false)
                        onCustomServiceFeeStrChange("")
                        onServiceFeeChange(if (serviceFee == fee) com.christayza.pickuptaxi.utils.CommissionRules.DEFAULT_DRIVER_COMMISSION else fee)
                    },
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (isSelected) PrimaryColor else Color.Transparent,
                        contentColor = if (isSelected) Color.White else PrimaryColor
                    ),
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text(if (fee == 0) "None" else "$fee Ks", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))

        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = useCustomServiceFee,
                onCheckedChange = {
                    onUseCustomServiceFeeChange(it)
                    if (it) {
                        onServiceFeeChange(0)
                    } else {
                        onCustomServiceFeeStrChange("")
                        onServiceFeeChange(com.christayza.pickuptaxi.utils.CommissionRules.DEFAULT_DRIVER_COMMISSION)
                    }
                },
                colors = CheckboxDefaults.colors(checkedColor = PrimaryColor)
            )
            Text("Custom Commission (2000 Ks အထက်)", fontWeight = FontWeight.Bold, color = if(useCustomServiceFee) PrimaryColor else TextPrimary)
        }

        if (useCustomServiceFee) {
            OutlinedTextField(
                value = customServiceFeeStr,
                onValueChange = onCustomServiceFeeStrChange,
                label = { Text("Amount (ဥပမာ - 5000)") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
    }

    OutlinedTextField(
        value = if (selectedExcludedDriversCount == 0) "" else "$selectedExcludedDriversCount ဦး ရွေးချယ်ထားပါသည်",
        onValueChange = {},
        enabled = false,
        label = { Text("ဖယ်ချန်ထားလိုသော ယာဉ်မောင်းများ (ရွေးရန် နှိပ်ပါ)") },
        modifier = Modifier.fillMaxWidth().clickable { onShowDriverSelectDialog() },
        shape = RoundedCornerShape(12.dp)
    )
}
