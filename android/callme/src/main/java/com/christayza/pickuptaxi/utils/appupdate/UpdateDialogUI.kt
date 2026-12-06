package com.christayza.pickuptaxi.utils.appupdate

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import com.taxi.core.utils.appupdate.UpdateState

@Composable
fun UpdateDialogUI(
    updateManager: AppUpdateManager,
    deferUpdatePrompt: Boolean = false
) {
    val state by updateManager.updateState.collectAsState()
    val storeLinkError by updateManager.storeLinkError.collectAsState()
    if (deferUpdatePrompt && (state is UpdateState.UpdateAvailable || state is UpdateState.Maintenance)) {
        return
    }
    val context = LocalContext.current
    val updateDialogConfiguration = LocalConfiguration.current
    val updateDialogMaxHeight = when {
        updateDialogConfiguration.screenHeightDp < 560 -> 220.dp
        updateDialogConfiguration.screenHeightDp < 640 -> 280.dp
        updateDialogConfiguration.screenHeightDp < 760 -> 360.dp
        else -> 500.dp
    }

    when (val currentState = state) {
        is UpdateState.UpdateSuccess -> {
            AlertDialog(
                onDismissRequest = { updateManager.resetState() },
                properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
                title = { Text("Update အောင်မြင်ပါသည်", fontWeight = FontWeight.Bold, color = Color(0xFF4CAF50)) },
                text = { Text("Call Me Taxi ကို Version ${currentState.version} သို့ အောင်မြင်စွာ Update ပြုလုပ်ပြီးပါပြီ။") },
                confirmButton = {
                    Button(onClick = { updateManager.resetState() }) {
                        Text("OK")
                    }
                }
            )
        }
        is UpdateState.Maintenance -> {
            Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
                    Column(modifier = Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("System Maintenance", fontWeight = FontWeight.Bold, color = Color.Red, fontSize = 20.sp)
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(currentState.message, fontSize = 15.sp, color = Color.Gray)
                    }
                }
            }
        }
        is UpdateState.UpdateAvailable -> {
            val settings = currentState.settings
            val currentVersionName = remember { updateManager.currentAppVersionName() }
            val latestVersionName = settings.latestVersionName.ifBlank {
                settings.latestVersionCode.toString()
            }

            // Any newer latestVersionCode is mandatory — works pre-login & on fresh install.
            AlertDialog(
                onDismissRequest = {},
                properties = DialogProperties(
                    dismissOnBackPress = false,
                    dismissOnClickOutside = false
                ),
                title = {
                    Text(
                        "Update လုပ်ရန် လိုအပ်ပါသည်",
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    Column(
                        modifier = Modifier
                            .heightIn(max = updateDialogMaxHeight)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            "သင့် Call Me Taxi App သည် Version အဟောင်း ($currentVersionName) ဖြစ်နေပါသည်။ Version အသစ် ($latestVersionName) ထွက်ရှိနေပြီဖြစ်၍ Google Play Store မှ Update လုပ်ပြီးမှ ဆက်လက်အသုံးပြုနိုင်ပါမည်။",
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 20.sp
                        )

                        if (settings.releaseNotes.isNotBlank()) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Text("အသစ်ပါဝင်ချက်များ:", fontWeight = FontWeight.Bold)
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(text = settings.releaseNotes, fontSize = 14.sp)
                        }

                        if (storeLinkError != null) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = storeLinkError.orEmpty(),
                                color = Color.Red,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { updateManager.promptDownload(settings) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = "Google Play Store"
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Google Play Store တွင် Update လုပ်မည်")
                    }
                }
            )
        }
        is UpdateState.NetworkPrompt -> {
            AlertDialog(
                onDismissRequest = {},
                properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
                title = { Text("Download via Mobile Data?") },
                text = { Text("The update size is ${currentState.settings.apkFileSize}. Downloading over Wi-Fi is recommended.") },
                confirmButton = {
                    Button(onClick = { updateManager.executeDownload(currentState.settings, wifiOnly = false) }) {
                        Text("Continue Anyway")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { updateManager.executeDownload(currentState.settings, wifiOnly = true) }) {
                        Text("Wi-Fi Only")
                    }
                }
            )
        }
        is UpdateState.PermissionRequired -> {
            AlertDialog(
                onDismissRequest = {},
                properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
                title = { Text("Permission Required") },
                text = { Text("Please allow Pickup Taxi to install updates from unknown sources.") },
                confirmButton = {
                    Button(onClick = { context.startActivity(currentState.intent) }) { Text("Grant Permission") }
                },
                dismissButton = {
                    TextButton(onClick = { updateManager.checkPermissionAndInstall() }) { Text("Continue Installation") }
                }
            )
        }
        is UpdateState.Downloading -> {
            Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
                    Column(modifier = Modifier.padding(24.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Downloading...", fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.height(16.dp))
                        LinearProgressIndicator(progress = { currentState.progress / 100f }, modifier = Modifier.fillMaxWidth())
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("${currentState.progress}%", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        is UpdateState.Preparing -> {
            Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
                    Column(modifier = Modifier.padding(24.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(16.dp))
                        Text("Preparing installer...", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        is UpdateState.Error -> {
            AlertDialog(
                onDismissRequest = { if (!currentState.isForceUpdate) updateManager.resetState() },
                properties = DialogProperties(dismissOnBackPress = !currentState.isForceUpdate, dismissOnClickOutside = !currentState.isForceUpdate),
                title = { Text("Update Failed") },
                text = { Text(currentState.message) },
                confirmButton = {
                    Button(onClick = { updateManager.checkForUpdates(isManual = true) }) { Text("Retry") }
                },
                dismissButton = {
                    if (!currentState.isForceUpdate) {
                        TextButton(onClick = { updateManager.resetState() }) { Text("Cancel") }
                    }
                }
            )
        }
        else -> { /* Idle or Checking */ }
    }
}
