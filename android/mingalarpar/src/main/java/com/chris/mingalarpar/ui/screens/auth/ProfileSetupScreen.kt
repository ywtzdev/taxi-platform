package com.chris.mingalarpar.ui.screens.auth

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.models.DriverProfile
import com.chris.mingalarpar.ui.components.media.rememberBase64ImageBitmap
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SecondaryColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileSetupScreen(
    phone: String,
    currentProfile: DriverProfile?,
    currentVehicleClass: String = currentProfile?.vehicleClass.orEmpty(),
    vehicleClassRequired: Boolean = false,
    onSave: (DriverProfile) -> Unit
) {
    var name by remember { mutableStateOf(currentProfile?.name ?: "") }
    var licenseNo by remember { mutableStateOf(currentProfile?.licenseNo ?: "") }
    var carType by remember { mutableStateOf(currentProfile?.carType ?: "") }
    var carNo by remember { mutableStateOf(currentProfile?.carNo ?: "") }
    var township by remember { mutableStateOf(currentProfile?.township ?: "") }
    var hasCng by remember { mutableStateOf(currentProfile?.hasCng ?: false) }
    var profilePicBase64 by remember { mutableStateOf(currentProfile?.profilePicBase64 ?: "") }
    val initialVehicleClass = remember(currentVehicleClass, currentProfile?.vehicleClass) {
        com.chris.mingalarpar.utils.VehicleChoicePolicy.normalize(currentVehicleClass)
            ?: com.chris.mingalarpar.utils.VehicleChoicePolicy.normalize(currentProfile?.vehicleClass)
            ?: ""
    }
    var vehicleState by remember(phone, vehicleClassRequired) { mutableStateOf<com.chris.mingalarpar.repository.ProfileVehicleRepository.VehicleState?>(null) }
    var vehicleStateLoading by remember(phone, vehicleClassRequired) { mutableStateOf(true) }
    var vehicleStateError by remember(phone, vehicleClassRequired) { mutableStateOf<String?>(null) }
    var vehicleClass by remember(currentVehicleClass, currentProfile?.vehicleClass) { mutableStateOf(initialVehicleClass) }
    val vehicleClassEditable = vehicleState?.let { it.editable && !it.conflict } == true

    var vehicleReload by remember(phone) { mutableStateOf(0) }
    LaunchedEffect(phone, vehicleClassRequired, vehicleReload) {
        vehicleStateLoading = true
        vehicleStateError = null
        runCatching { com.chris.mingalarpar.repository.ProfileVehicleRepository.vehicleState() }
            .onSuccess { state ->
                vehicleState = state
                if (state.locked && state.vehicleClass.isNotBlank()) vehicleClass = state.vehicleClass
            }
            .onFailure {
                vehicleState = null
                vehicleStateError = it.message ?: "Vehicle Class status ဖတ်၍မရပါ။"
            }
        vehicleStateLoading = false
    }

    val saveScope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var isSaving by remember { mutableStateOf(false) }
    val context = LocalContext.current

    val photoScope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val imagePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        photoScope.launch {
            val scaled = runCatching { com.chris.mingalarpar.utils.ImageScale.decodeScaled(context, uri) }.getOrNull()
            if (scaled == null) { Toast.makeText(context, "ပုံရွေးချယ်ရာတွင် အမှားရှိပါသည်", Toast.LENGTH_SHORT).show(); return@launch }
            profilePicBase64 = com.chris.mingalarpar.utils.ImageScale.jpegBase64(scaled)
        }
    }

    Scaffold(topBar = { TopAppBar(title = { Text(com.chris.mingalarpar.utils.AppText.t("Set up profile", "ကိုယ်ရေးအချက်အလက် သတ်မှတ်ရန်"), fontWeight = FontWeight.Bold, color = com.chris.mingalarpar.ui.theme.MPBrand.White) }, colors = com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors()) },
    containerColor = com.chris.mingalarpar.ui.theme.BackgroundColor) { padding ->
        val profileBitmap = rememberBase64ImageBitmap(profilePicBase64, maxEdge = 512)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {

            Box(contentAlignment = Alignment.BottomEnd, modifier = Modifier.padding(bottom = 8.dp)) {
                Box(
                    modifier = Modifier
                        .size(100.dp)
                        .background(Color(0xFFE0E0E0), CircleShape)
                        .clip(CircleShape)
                        .clickable(enabled = !isSaving) { imagePickerLauncher.launch("image/*") },
                    contentAlignment = Alignment.Center
                ) {
                    if (profileBitmap != null) {
                        Image(profileBitmap, "Profile", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    } else {
                        Image(
                            painter = painterResource(com.chris.mingalarpar.R.drawable.mingalarpar_logo_primary),
                            contentDescription = com.chris.mingalarpar.utils.AppText.t("Mingalar Par default profile", "Mingalar Par ပုံသေကိုယ်ရေးပုံ"),
                            modifier = Modifier.fillMaxSize().padding(8.dp),
                            contentScale = ContentScale.Fit
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .background(PrimaryColor, CircleShape)
                        .clickable(enabled = !isSaving) { imagePickerLauncher.launch("image/*") }
                        .padding(6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Edit, contentDescription = com.chris.mingalarpar.utils.AppText.t("Edit profile picture", "ကိုယ်ရေးပုံ ပြောင်းရန်"), tint = Color.White)
                }
            }

            Text("Profile ပုံ ပြောင်းရန် နှိပ်ပါ", fontSize = 12.sp, color = Color.Gray)
            Spacer(modifier = Modifier.height(24.dp))

            OutlinedTextField(
                enabled = !isSaving,
                value = name,
                onValueChange = { name = it },
                label = { Text("အမည် *") },
                modifier = Modifier.fillMaxWidth(),
                shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                trailingIcon = { Icon(Icons.Default.Edit, contentDescription = com.chris.mingalarpar.utils.AppText.t("Edit name", "အမည် ပြင်ရန်"), tint = PrimaryColor) }
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(enabled = !isSaving, value = licenseNo, onValueChange = { licenseNo = it }, label = { Text(com.chris.mingalarpar.utils.AppText.t("License number", "လိုင်စင်နံပါတ်")) }, modifier = Modifier.fillMaxWidth(), shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape, trailingIcon = { Icon(Icons.Default.Edit, contentDescription = com.chris.mingalarpar.utils.AppText.t("Edit", "ပြင်မည်"), tint = Color.Gray) })
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(enabled = !isSaving, value = carType, onValueChange = { carType = it }, label = { Text("ကားအမျိုးအစား * (ဥပမာ - Honda Fit)") }, modifier = Modifier.fillMaxWidth(), shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape, trailingIcon = { Icon(Icons.Default.Edit, contentDescription = com.chris.mingalarpar.utils.AppText.t("Edit", "ပြင်မည်"), tint = Color.Gray) })
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(enabled = !isSaving, value = carNo, onValueChange = { carNo = it }, label = { Text("ကားနံပါတ် *") }, modifier = Modifier.fillMaxWidth(), shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape, trailingIcon = { Icon(Icons.Default.Edit, contentDescription = com.chris.mingalarpar.utils.AppText.t("Edit", "ပြင်မည်"), tint = Color.Gray) })
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(enabled = !isSaving, value = township, onValueChange = { township = it }, label = { Text(com.chris.mingalarpar.utils.AppText.t("Township", "မြို့နယ်")) }, modifier = Modifier.fillMaxWidth(), shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape, trailingIcon = { Icon(Icons.Default.Edit, contentDescription = com.chris.mingalarpar.utils.AppText.t("Edit", "ပြင်မည်"), tint = Color.Gray) })
            Spacer(modifier = Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(enabled = !isSaving, checked = hasCng, onCheckedChange = { hasCng = it }, colors = CheckboxDefaults.colors(checkedColor = PrimaryColor))
                Text(com.chris.mingalarpar.utils.AppText.t("Is CNG installed?", "CNG တပ်ဆင်ထားပါသလား?"))
            }

            vehicleStateError?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.fillMaxWidth())
                TextButton(onClick = { vehicleReload += 1 }, enabled = !isSaving) { Text("ပြန်စမ်းမည်") }
                Spacer(modifier = Modifier.height(8.dp))
            }
            if (vehicleState?.conflict == true) {
                Text("Vehicle Class အဟောင်းအချက်အလက် မကိုက်ညီပါ။ Admin ဖြင့်စစ်ဆေးပါ။", color = MaterialTheme.colorScheme.error, modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(8.dp))
            }

            run { // V140: selector remains visible after first selection; server controls editability.
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    com.chris.mingalarpar.utils.AppText.t(
                        "Select Vehicle Class",
                        "ယာဉ်အမျိုးအစား ရွေးရန်"
                    ),
                    modifier = Modifier.fillMaxWidth(),
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    com.chris.mingalarpar.utils.VehicleChoicePolicy.choices.forEach { option ->
                        Button(
                            onClick = { vehicleClass = option },
                            enabled = !isSaving && vehicleClassEditable,
                            modifier = Modifier.weight(1f),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (vehicleClass == option) PrimaryColor else Color.LightGray
                            ),
                            shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                        ) {
                            Text(com.chris.mingalarpar.utils.VehicleChoicePolicy.label(option), maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(32.dp))
            Button(
                onClick = {
                    if (vehicleStateLoading) {
                        Toast.makeText(context, "ယာဉ်အမျိုးအစား အချက်အလက် ရယူနေပါသည်... ခဏစောင့်ပါ။", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    val chosenVehicle = com.chris.mingalarpar.utils.VehicleChoicePolicy.normalize(vehicleClass)
                    val state = vehicleState
                    val vehicleClassValid = state != null && vehicleClassEditable && chosenVehicle != null
                    if (name.isNotBlank() && carNo.isNotBlank() && carType.isNotBlank() && vehicleClassValid) {
                        val savedVehicle = chosenVehicle!!
                        val savedProfile = DriverProfile(phone = phone, name = name.trim(), licenseNo = licenseNo.trim(),
                            carType = carType.trim(), carNo = carNo.trim(), township = township.trim(), hasCng = hasCng,
                            profilePicBase64 = profilePicBase64, vehicleClass = savedVehicle)
                        val saveOwner = com.chris.mingalarpar.utils.SessionEventGate.snapshot()
                        isSaving = true
                        saveScope.launch(Dispatchers.IO) {
                            try {
                                // Both rows are verified by the repository.
                                com.chris.mingalarpar.repository.ProfileVehicleRepository.save(savedProfile, false, expectedVehicleClass = state!!.vehicleClass)

                                withContext(Dispatchers.Main) {
                                    isSaving = false
                                    if (saveOwner == null || !com.chris.mingalarpar.utils.SessionEventGate.isCurrent(saveOwner.epoch)) return@withContext
                                    Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Profile saved successfully.", "ကိုယ်ရေးအချက်အလက် အောင်မြင်စွာ ပြင်ဆင်သိမ်းဆည်းပြီးပါပြီ"), Toast.LENGTH_SHORT).show()
                                    onSave(savedProfile)
                                }
                            } catch (e: Exception) {
                                withContext(Dispatchers.Main) {
                                    isSaving = false
                                    Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("An error occurred: ${e.message}", "အမှားအယွင်းဖြစ်ပေါ်နေပါသည်: ${e.message}"), Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    } else {
                        Toast.makeText(
                            context,
                            when {
                                state == null -> "Vehicle Class အချက်အလက် ဖတ်၍မရသေးပါ။ ပြန်စမ်းမည် ကို နှိပ်ပါ။"
                                state.conflict -> "Vehicle Class အဟောင်းအချက်အလက် မကိုက်ညီပါ။ Admin ဖြင့်စစ်ဆေးပါ။"
                                !vehicleClassValid -> "EV, Fielder သို့မဟုတ် Others ကို ရွေးပါ။"
                                else -> "အမည်၊ ကားအမျိုးအစား နှင့် ကားနံပါတ် မဖြစ်မနေ ထည့်ပါ။"
                            },
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                modifier = Modifier.fillMaxWidth().height(54.dp),
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape,
                enabled = !isSaving && !vehicleStateLoading
            ) {
                Text(
                    when {
                        isSaving -> com.chris.mingalarpar.utils.AppText.t("Saving...", "သိမ်းဆည်းနေသည်...")
                        vehicleStateLoading -> com.chris.mingalarpar.utils.AppText.t("Checking vehicle class...", "ယာဉ်အမျိုးအစား စစ်ဆေးနေသည်...")
                        else -> com.chris.mingalarpar.utils.AppText.t("Save and continue", "သိမ်းဆည်းပြီး ရှေ့ဆက်မည်")
                    },
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = SecondaryColor
                )
            }
        }
    }
}
