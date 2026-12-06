package com.christayza.pickuptaxi.ui.screens.auth

import androidx.compose.material.icons.automirrored.filled.ArrowBack

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.christayza.pickuptaxi.R
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.repository.RegistrationRepository
import com.christayza.pickuptaxi.viewmodels.AuthViewModel
import kotlinx.coroutines.launch
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoginScreen(
    authViewModel: AuthViewModel,
    onBack: () -> Unit,
    onRegister: () -> Unit,
    onLoginSuccess: (UserAccount) -> Unit
) {
    var phone by remember { mutableStateOf("") }
    var passcode by remember { mutableStateOf("") }
    var localErrorMsg by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    var showPasscode by remember { mutableStateOf(false) }
    val loginBannerReason by authViewModel.loginBannerReason.collectAsState()

    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val registrationRepository = remember {
        RegistrationRepository()
    }
    val prefs = context.getSharedPreferences(
        "CallMeTaxiPrefs",
        Context.MODE_PRIVATE
    )

    val onLoginClick: () -> Unit = {
        focusManager.clearFocus()
        localErrorMsg = ""
        authViewModel.clearLoginBannerReason()

        when {
            phone.isBlank() || passcode.isBlank() -> {
                localErrorMsg =
                    "ဖုန်းနံပါတ်နှင့် Passcode ဖြည့်ပါ။"
            }

            phone.any { !it.isDigit() } -> {
                localErrorMsg =
                    "ဖုန်းနံပါတ်တွင် ဂဏန်းများသာ ထည့်ပါ။"
            }

            passcode.any { !it.isDigit() } -> {
                localErrorMsg =
                    "Passcode တွင် ဂဏန်းများသာ ထည့်ပါ။"
            }

            else -> {
                isLoading = true

                val deviceId = com.christayza.pickuptaxi.core.backend.DeviceIdentityStore.getOrCreate(context)

                authViewModel.loginUser(
                    phone = phone.trim(),
                    pass = passcode,
                    deviceId = deviceId
                ) { success, account, errorMsg ->
                    if (success && account != null) {
                        isLoading = false
                        prefs.edit()
                            .putString(
                                "LOGGED_IN_PHONE",
                                account.phone
                            )
                            .putString(
                                "USER_ROLE",
                                account.role
                            )
                            .apply()
                        onLoginSuccess(account)
                    } else {
                        scope.launch {
                            val registrationStatus =
                                registrationRepository
                                    .getRegistrationStatus(
                                        phone.trim()
                                    )

                            localErrorMsg = when (
                                registrationStatus
                            ) {
                                "pending" ->
                                    "သင့် Register request ကို SuperAdmin အတည်ပြုရန် စောင့်ဆိုင်းနေပါသည်။"

                                "declined" ->
                                    "သင့် Register request ကို အတည်မပြုရသေးပါ။ အချက်အလက်မှန်ကန်စွာ ပြန် Register လုပ်နိုင်ပါသည်။"

                                else ->
                                    errorMsg
                                        ?: "အကောင့်ဝင်ရာတွင် အမှားအယွင်းရှိပါသည်။"
                            }

                            isLoading = false
                        }
                    }
                }
            }
        }
    }

    Scaffold(
        containerColor = AuthBrandBlack,
        topBar = {
            TopAppBar(
                title = { },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .background(
                                color = AuthBrandCream.copy(
                                    alpha = 0.72f
                                ),
                                shape = CircleShape
                            )
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = AuthBrandNavy
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = AuthBrandBlack
                )
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(AuthBrandBlack)
                .padding(padding)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(
                        horizontal = 22.dp,
                        vertical = 12.dp
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Image(
                    painter = painterResource(
                        R.drawable.callmetaxi_mark
                    ),
                    contentDescription = "Call Me Taxi",
                    modifier = Modifier.size(118.dp)
                )

                Spacer(Modifier.height(6.dp))

                Text(
                    text = "CALL ME TAXI",
                    color = AuthBrandMilk,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 1.5.sp
                )

                Spacer(Modifier.height(8.dp))

                Text(
                    text = "ပြန်လည်ကြိုဆိုပါသည်",
                    color = AuthBrandMilk,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Black,
                    textAlign = TextAlign.Center
                )

                Text(
                    text = "ဆက်လက်အသုံးပြုရန် အကောင့်ဝင်ပါ",
                    color = AuthBrandMilk.copy(alpha = 0.72f),
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center
                )

                Spacer(Modifier.height(22.dp))

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 560.dp),
                    shape = RoundedCornerShape(28.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = AuthBrandCream
                    ),
                    elevation = CardDefaults.cardElevation(
                        defaultElevation = 10.dp
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(22.dp)
                    ) {
                        if (!loginBannerReason.isNullOrBlank()) {
                            androidx.compose.material3.Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 14.dp),
                                shape = RoundedCornerShape(12.dp),
                                color = androidx.compose.ui.graphics.Color(0xFFFDECEC),
                                border = androidx.compose.foundation.BorderStroke(
                                    1.dp,
                                    androidx.compose.ui.graphics.Color(0xFFE5A09D)
                                )
                            ) {
                                Text(
                                    text = loginBannerReason.orEmpty(),
                                    color = androidx.compose.ui.graphics.Color(0xFF9C1F18),
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                )
                            }
                        }

                        OutlinedTextField(
                            value = phone,
                            onValueChange = {
                                phone = it
                                    .filter(Char::isDigit)
                                    .take(15)
                                localErrorMsg = ""
                            },
                            label = {
                                Text("Phone Number")
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.Phone,
                                    contentDescription = null
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Number,
                                imeAction = ImeAction.Next
                            ),
                            keyboardActions = KeyboardActions(
                                onNext = {
                                    focusManager.moveFocus(
                                        FocusDirection.Down
                                    )
                                }
                            ),
                            colors = authFieldColors()
                        )

                        Spacer(Modifier.height(14.dp))

                        OutlinedTextField(
                            value = passcode,
                            onValueChange = {
                                passcode = it
                                    .filter(Char::isDigit)
                                    .take(16)
                                localErrorMsg = ""
                            },
                            label = {
                                Text("Passcode")
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.Lock,
                                    contentDescription = null
                                )
                            },
                            trailingIcon = {
                                IconButton(
                                    onClick = {
                                        showPasscode = !showPasscode
                                    }
                                ) {
                                    Icon(
                                        imageVector =
                                            if (showPasscode) {
                                                Icons.Default.VisibilityOff
                                            } else {
                                                Icons.Default.Visibility
                                            },
                                        contentDescription =
                                            if (showPasscode) {
                                                "Hide passcode"
                                            } else {
                                                "Show passcode"
                                            }
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            visualTransformation =
                                if (showPasscode) {
                                    VisualTransformation.None
                                } else {
                                    PasswordVisualTransformation()
                                },
                            keyboardOptions = KeyboardOptions(
                                keyboardType =
                                    KeyboardType.NumberPassword,
                                imeAction = ImeAction.Done
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    onLoginClick()
                                }
                            ),
                            colors = authFieldColors()
                        )

                        if (localErrorMsg.isNotBlank()) {
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = localErrorMsg,
                                color = androidx.compose.ui.graphics.Color(
                                    0xFFB3261E
                                ),
                                fontSize = 13.sp,
                                lineHeight = 19.sp
                            )
                        }

                        Spacer(Modifier.height(22.dp))

                        Button(
                            onClick = onLoginClick,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(54.dp),
                            enabled = !isLoading,
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AuthBrandNavy,
                                contentColor = AuthBrandMilk
                            )
                        ) {
                            if (isLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(22.dp),
                                    color = AuthBrandMilk,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Text(
                                    text = "အကောင့်ဝင်မည်",
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        Spacer(Modifier.height(12.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement =
                                Arrangement.Center,
                            verticalAlignment =
                                Alignment.CenterVertically
                        ) {
                            Text(
                                text = "အကောင့်မရှိသေးဘူးလား?",
                                color = AuthBrandMuted,
                                fontSize = 13.sp
                            )

                            TextButton(
                                onClick = onRegister
                            ) {
                                Text(
                                    text = "Register",
                                    color = AuthBrandNavy,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(22.dp))
            }
        }
    }
}
