package com.christayza.pickuptaxi.ui.screens.auth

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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import androidx.compose.ui.unit.dp
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.hashPasscode
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChangePasswordScreen(
    phone: String,
    onPasswordChanged: (String) -> Unit
) {
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Passcode ပြောင်းရန်") })
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Text(text = "Phone: $phone", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(20.dp))
            OutlinedTextField(
                value = newPassword,
                onValueChange = { newPassword = it.filter(Char::isDigit).take(16) },
                label = { Text("New Passcode") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = KeyboardType.NumberPassword
                ),
                visualTransformation = PasswordVisualTransformation(),
                leadingIcon = { Icon(Icons.Default.Lock, null) }
            )
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = confirmPassword,
                onValueChange = { confirmPassword = it.filter(Char::isDigit).take(16) },
                label = { Text("Confirm Passcode") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = KeyboardType.NumberPassword
                ),
                visualTransformation = PasswordVisualTransformation(),
                leadingIcon = { Icon(Icons.Default.Lock, null) }
            )
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = {
                    when {
                        newPassword.isBlank() -> error = "Passcode ထည့်ပါ"
                        newPassword != confirmPassword -> error = "Passcode မတူပါ"
                        phone.isBlank() -> error = "ဖုန်းနံပါတ် အမှားအယွင်းဖြစ်နေပါသည်။"
                        else -> {
                            isLoading = true
                            error = ""
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val query = AppwriteClient.databases.listDocuments(
                                            databaseId = AppwriteClient.DATABASE_ID,
                                            collectionId = AppwriteClient.COL_USERS,
                                            queries = listOf(Query.equal("phone", phone), Query.limit(1))
                                        )
                                        val account = query.documents.firstOrNull()
                                            ?: throw IllegalStateException(
                                                "Account ရှာမတွေ့ပါ သို့မဟုတ် ဖုန်းနံပါတ်မှားနေပါသည်။"
                                            )
                                        AppwriteClient.databases.updateDocument(
                                            databaseId = AppwriteClient.DATABASE_ID,
                                            collectionId = AppwriteClient.COL_USERS,
                                            documentId = account.id,
                                            data = mapOf(
                                                "passcode" to hashPasscode(newPassword),
                                                "firstLogin" to false
                                            )
                                        )
                                        com.christayza.pickuptaxi.core.backend.V39BackendSession.updatePasscodeProof(hashPasscode(newPassword))
                                    }
                                }
                                isLoading = false
                                result.onSuccess {
                                    Toast.makeText(
                                        context,
                                        "Passcode ပြောင်းပြီးပါပြီ",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    onPasswordChanged(newPassword)
                                }.onFailure {
                                    error = it.message ?: "Unknown Error"
                                }
                            }
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Text("Save Passcode")
                }
            }
            if (error.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(text = error, color = androidx.compose.ui.graphics.Color.Red)
            }
        }
    }
}
