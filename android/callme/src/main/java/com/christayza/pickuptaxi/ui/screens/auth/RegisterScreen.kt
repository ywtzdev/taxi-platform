package com.christayza.pickuptaxi.ui.screens.auth

import androidx.compose.material.icons.automirrored.filled.ArrowBack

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Pin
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.christayza.pickuptaxi.R
import com.christayza.pickuptaxi.models.RegistrationInput
import com.christayza.pickuptaxi.repository.RegistrationRepository
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RegisterScreen(
    onBack: () -> Unit,
    onGoToLogin: () -> Unit,
    initialRole: String = "Driver",
    roleLocked: Boolean = false
) {
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var passcode by remember { mutableStateOf("") }
    var confirmPasscode by remember {
        mutableStateOf("")
    }
    var licenseNo by remember { mutableStateOf("") }
    var carType by remember { mutableStateOf("") }
    var carNo by remember { mutableStateOf("") }
    var township by remember { mutableStateOf("") }
    var hasCng by remember { mutableStateOf(false) }
    var requestedRole by remember(initialRole) { mutableStateOf(initialRole) }
    // Explicit onboarding role lock

    var showPasscode by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf(false) }

    val repository = remember {
        RegistrationRepository()
    }
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val focusManager = LocalFocusManager.current

    Scaffold(
        containerColor = AuthBrandBlack,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Register",
                        color = AuthBrandMilk,
                        fontWeight = FontWeight.ExtraBold
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .background(
                                AuthBrandCream.copy(
                                    alpha = 0.72f
                                ),
                                CircleShape
                            )
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = AuthBrandNavy
                        )
                    }
                },
                colors =
                    TopAppBarDefaults.topAppBarColors(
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
                .navigationBarsPadding()
                .imePadding()
        ) {
            if (submitted) {
                if (requestedRole == "Customer") {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = "Customer Account ဖွင့်ပြီးပါပြီ။",
                            color = AuthBrandMilk,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Black,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "Approval မလိုပါ။ ယခု Login ဝင်ပြီး တန်းအသုံးပြုနိုင်ပါသည်။",
                            color = AuthBrandMilk.copy(alpha = 0.78f),
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(22.dp))
                        Button(
                            onClick = onGoToLogin,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AuthBrandCream,
                                contentColor = AuthBrandNavy
                            )
                        ) { Text("Login ဝင်မည်", fontWeight = FontWeight.Bold) }
                    }
                } else {
                    RegistrationSubmittedContent(
                        onGoToLogin = onGoToLogin,
                        onBack = onBack
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(
                            rememberScrollState()
                        )
                        .padding(
                            start = 18.dp,
                            end = 18.dp,
                            bottom = 28.dp
                        ),
                    horizontalAlignment =
                        Alignment.CenterHorizontally
                ) {
                    Image(
                        painter = painterResource(
                            R.drawable.callmetaxi_mark
                        ),
                        contentDescription = null,
                        modifier = Modifier.size(92.dp)
                    )

                    Text(
                        text = "CALL ME TAXI",
                        color = AuthBrandMilk,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 1.4.sp
                    )

                    Spacer(Modifier.height(4.dp))

                    Text(
                        text = "အကောင့်အသစ် ဖွင့်မည်",
                        color = AuthBrandMilk,
                        fontSize = 25.sp,
                        fontWeight = FontWeight.Black
                    )

                    Spacer(Modifier.height(4.dp))

                    Text(
                        text =
                            if (requestedRole == "Customer")
                                "Customer Account သည် Approval မလိုဘဲ တန်းအသုံးပြုနိုင်ပါသည်။"
                            else
                                "အချက်အလက်များ ဖြည့်ပြီးနောက် SuperAdmin အတည်ပြုမှ အကောင့်ဝင်နိုင်ပါမည်။",
                        color =
                            AuthBrandMilk.copy(
                                alpha = 0.68f
                            ),
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 560.dp)
                    )

                    Spacer(Modifier.height(18.dp))

                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp),
                        shape = RoundedCornerShape(26.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = AuthBrandCream
                        ),
                        elevation = CardDefaults.cardElevation(
                            defaultElevation = 8.dp
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp)
                        ) {
                            if (!roleLocked) {
                                Text(
                                    text = "Account Type",
                                    color = AuthBrandNavy,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    listOf("Driver", "Customer").forEach { role ->
                                        Button(
                                            onClick = { requestedRole = role; errorMessage = "" },
                                            enabled = !roleLocked,
                                            modifier = Modifier.weight(1f),
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = if (requestedRole == role) AuthBrandNavy else AuthBrandGold.copy(alpha = 0.28f),
                                                contentColor = if (requestedRole == role) AuthBrandMilk else AuthBrandNavy
                                            )
                                        ) { Text(role, fontWeight = FontWeight.Bold) }
                                    }
                                }
                                Spacer(Modifier.height(14.dp))
                            }

                            RegistrationField(
                                value = name,
                                onValueChange = {
                                    name = it.take(80)
                                    errorMessage = ""
                                },
                                label = "အမည်",
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Person,
                                        null
                                    )
                                }
                            )

                            RegistrationField(
                                value = phone,
                                onValueChange = {
                                    phone = it
                                        .filter(Char::isDigit)
                                        .take(11)
                                    errorMessage = ""
                                },
                                label = "Phone Number (09...)",
                                keyboardType =
                                    KeyboardType.Number,
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Phone,
                                        null
                                    )
                                }
                            )

                            RegistrationField(
                                value = passcode,
                                onValueChange = {
                                    passcode = it
                                        .filter(Char::isDigit)
                                        .take(16)
                                    errorMessage = ""
                                },
                                label =
                                    "Passcode (အနည်းဆုံး ၆ လုံး)",
                                keyboardType =
                                    KeyboardType.NumberPassword,
                                password = !showPasscode,
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Lock,
                                        null
                                    )
                                },
                                trailingIcon = {
                                    IconButton(
                                        onClick = {
                                            showPasscode =
                                                !showPasscode
                                        }
                                    ) {
                                        Icon(
                                            imageVector =
                                                if (
                                                    showPasscode
                                                ) {
                                                    Icons.Default
                                                        .VisibilityOff
                                                } else {
                                                    Icons.Default
                                                        .Visibility
                                                },
                                            contentDescription = null
                                        )
                                    }
                                }
                            )

                            RegistrationField(
                                value = confirmPasscode,
                                onValueChange = {
                                    confirmPasscode = it
                                        .filter(Char::isDigit)
                                        .take(16)
                                    errorMessage = ""
                                },
                                label = "Confirm Passcode",
                                keyboardType =
                                    KeyboardType.NumberPassword,
                                password = !showPasscode,
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Lock,
                                        null
                                    )
                                }
                            )

                            if (requestedRole == "Driver") {
                            RegistrationField(
                                value = licenseNo,
                                onValueChange = {
                                    licenseNo = it.take(50)
                                    errorMessage = ""
                                },
                                label =
                                    "License Number",
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Pin,
                                        null
                                    )
                                }
                            )

                            RegistrationField(
                                value = carType,
                                onValueChange = {
                                    carType = it.take(60)
                                    errorMessage = ""
                                },
                                label = "Car Type",
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.DirectionsCar,
                                        null
                                    )
                                }
                            )

                            RegistrationField(
                                value = carNo,
                                onValueChange = {
                                    carNo = it.take(40)
                                    errorMessage = ""
                                },
                                label = "Car Number",
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.DirectionsCar,
                                        null
                                    )
                                }
                            )

                            RegistrationField(
                                value = township,
                                onValueChange = {
                                    township = it.take(80)
                                    errorMessage = ""
                                },
                                label = "Township",
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Home,
                                        null
                                    )
                                }
                            )

                            Card(
                                modifier =
                                    Modifier.fillMaxWidth(),
                                shape =
                                    RoundedCornerShape(14.dp),
                                colors =
                                    CardDefaults.cardColors(
                                        containerColor =
                                            AuthBrandGold.copy(
                                                alpha = 0.28f
                                            )
                                    )
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(
                                            horizontal = 14.dp,
                                            vertical = 8.dp
                                        ),
                                    verticalAlignment =
                                        Alignment.CenterVertically,
                                    horizontalArrangement =
                                        Arrangement.SpaceBetween
                                ) {
                                    Column(
                                        modifier =
                                            Modifier.weight(1f)
                                    ) {
                                        Text(
                                            text = "CNG",
                                            color =
                                                AuthBrandNavy,
                                            fontWeight =
                                                FontWeight.Bold
                                        )
                                        Text(
                                            text =
                                                "ကားတွင် CNG ပါရှိပါသလား",
                                            color =
                                                AuthBrandMuted,
                                            fontSize = 12.sp
                                        )
                                    }

                                    Switch(
                                        checked = hasCng,
                                        onCheckedChange = {
                                            hasCng = it
                                        },
                                        colors =
                                            SwitchDefaults.colors(
                                                checkedThumbColor =
                                                    AuthBrandMilk,
                                                checkedTrackColor =
                                                    AuthBrandNavy
                                            )
                                    )
                                }
                            }

                            }

                            if (errorMessage.isNotBlank()) {
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    text = errorMessage,
                                    color =
                                        androidx.compose.ui.graphics
                                            .Color(
                                                0xFFB3261E
                                            ),
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp
                                )
                            }

                            Spacer(Modifier.height(22.dp))

                            Button(
                                onClick = {
                                    focusManager.clearFocus()
                                    errorMessage = ""

                                    if (
                                        passcode !=
                                        confirmPasscode
                                    ) {
                                        errorMessage =
                                            "Passcode နှစ်ခု မတူပါ။"
                                        return@Button
                                    }

                                    isSubmitting = true

                                    scope.launch {
                                        val result =
                                            repository
                                                .submitRegistration(
                                                    RegistrationInput(
                                                        name = name,
                                                        phone = phone,
                                                        passcode =
                                                            passcode,
                                                        licenseNo =
                                                            licenseNo,
                                                        carType =
                                                            carType,
                                                        carNo = carNo,
                                                        township =
                                                            township,
                                                        hasCng =
                                                            hasCng,
                                                        requestedRole =
                                                            requestedRole
                                                    )
                                                )

                                        result
                                            .onSuccess {
                                                submitted = true
                                            }
                                            .onFailure {
                                                errorMessage =
                                                    it.message
                                                        ?: "Register မအောင်မြင်ပါ။"
                                            }

                                        isSubmitting = false
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp),
                                enabled = !isSubmitting,
                                shape =
                                    RoundedCornerShape(16.dp),
                                colors =
                                    ButtonDefaults.buttonColors(
                                        containerColor =
                                            AuthBrandNavy,
                                        contentColor =
                                            AuthBrandMilk
                                    )
                            ) {
                                if (isSubmitting) {
                                    CircularProgressIndicator(
                                        modifier =
                                            Modifier.size(22.dp),
                                        color =
                                            AuthBrandMilk,
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Text(
                                        text =
                                            if (requestedRole == "Customer")
                                                "Customer Account ဖွင့်မည်"
                                            else
                                                "Register Request ပို့မည်",
                                        fontSize = 16.sp,
                                        fontWeight =
                                            FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
