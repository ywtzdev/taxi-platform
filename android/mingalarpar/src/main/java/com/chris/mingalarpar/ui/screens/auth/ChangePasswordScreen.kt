package com.chris.mingalarpar.ui.screens.auth

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChangePasswordScreen(
    phone: String,
    authViewModel: com.chris.mingalarpar.viewmodels.AuthViewModel,
    onPasswordChanged: (String) -> Unit
) {
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showPasscode by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    val context = LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(com.chris.mingalarpar.utils.AppText.t("Change passcode", "Passcode အသစ် ပြောင်းရန်")) },
    colors = com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors())
        },
        containerColor = com.chris.mingalarpar.ui.theme.BackgroundColor
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Text(text = com.chris.mingalarpar.utils.AppText.t("Phone: $phone", "ဖုန်း: $phone"), fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                text = com.chris.mingalarpar.utils.AppText.t(
                    "Set a new passcode using at least 6 digits.",
                    "Passcode အသစ်ကို အနည်းဆုံး ဂဏန်း ၆ လုံး သတ်မှတ်ပါ။"
                ),
                color = androidx.compose.ui.graphics.Color.Gray
            )
            Spacer(Modifier.height(20.dp))
            OutlinedTextField(
                value = newPassword,
                onValueChange = { newPassword = it.filter(Char::isDigit).take(16); error = "" },
                label = { Text(com.chris.mingalarpar.utils.AppText.t("New Passcode (min 6 digits)", "Passcode အသစ် (အနည်းဆုံး ၆ လုံး)")) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = KeyboardType.NumberPassword
                ),
                visualTransformation = if (showPasscode) VisualTransformation.None else PasswordVisualTransformation(),
                leadingIcon = { Icon(Icons.Default.Lock, null) },
                trailingIcon = {
                    IconButton(onClick = { showPasscode = !showPasscode }) {
                        Icon(
                            if (showPasscode) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = if (showPasscode) "Hide passcode" else "Show passcode"
                        )
                    }
                },
                shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape
            )
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = confirmPassword,
                onValueChange = { confirmPassword = it.filter(Char::isDigit).take(16); error = "" },
                label = { Text(com.chris.mingalarpar.utils.AppText.t("Confirm Passcode", "Passcode အတည်ပြုရန်")) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = KeyboardType.NumberPassword
                ),
                visualTransformation = if (showPasscode) VisualTransformation.None else PasswordVisualTransformation(),
                leadingIcon = { Icon(Icons.Default.Lock, null) },
                shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape
            )
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = {
                    when {
                        newPassword.isBlank() -> error = "Passcode အသစ် ထည့်ပါ။"
                        newPassword.length < 6 -> error = "Passcode သည် အနည်းဆုံး ဂဏန်း ၆ လုံး ဖြစ်ရပါမည်။"
                        newPassword == com.chris.mingalarpar.repository.AccountManagementRepository.DEFAULT_RESET_PASSCODE ->
                            error = "Default Passcode (1234) ကို ပြန်မသုံးပါနှင့်။"
                        newPassword != confirmPassword -> error = "Passcode နှစ်ခု မတူပါ။"
                        phone.isBlank() -> error = "ဖုန်းနံပါတ် အမှားအယွင်းဖြစ်နေပါသည်။"
                        else -> {
                            isLoading = true
                            error = ""
                            authViewModel.changePassword(phone, newPassword,
                                onSuccess = {
                                    isLoading = false
                                    Toast.makeText(context, "Passcode အသစ် ပြောင်းပြီးပါပြီ။", Toast.LENGTH_SHORT).show()
                                    onPasswordChanged(newPassword)
                                },
                                onError = { message -> isLoading = false; error = message }
                            )
                        }
                    }
                },
                enabled = !isLoading,
                modifier = Modifier.fillMaxWidth(),
                shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Text(com.chris.mingalarpar.utils.AppText.t("Save Passcode", "Passcode သိမ်းမည်"))
                }
            }
            if (error.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(text = error, color = com.chris.mingalarpar.ui.theme.MPBrand.Danger)
            }
        }
    }
}
