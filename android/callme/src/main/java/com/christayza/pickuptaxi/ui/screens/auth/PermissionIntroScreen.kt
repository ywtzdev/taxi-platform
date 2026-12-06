package com.christayza.pickuptaxi.ui.screens.auth

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.christayza.pickuptaxi.ui.theme.BackgroundColor
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.ui.theme.SurfaceColor
import com.christayza.pickuptaxi.ui.theme.TextPrimary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionIntroScreen(onAccept: () -> Unit, onDecline: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasLocation by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) }
    var hasMic by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) }
    var hasNoti by remember { mutableStateOf(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED else true) }

    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    var hasBackground by remember { mutableStateOf(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) pm.isIgnoringBatteryOptimizations(context.packageName) else true) }
    var hasOverlay by remember { mutableStateOf(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(context) else true) }

    val locationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        hasLocation = isGranted
        if (!isGranted) Toast.makeText(context, "တည်နေရာ ခွင့်ပြုချက် မရရှိပါ", Toast.LENGTH_SHORT).show()
    }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        hasMic = isGranted
        if (!isGranted) Toast.makeText(context, "မိုက်ခရိုဖုန်း ခွင့်ပြုချက် မရရှိပါ", Toast.LENGTH_SHORT).show()
    }
    val notiLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        hasNoti = isGranted
        if (!isGranted) Toast.makeText(context, "အသိပေးချက် ခွင့်ပြုချက် မရရှိပါ", Toast.LENGTH_SHORT).show()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasLocation = ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                hasMic = ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    hasNoti = ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    hasBackground = pm.isIgnoringBatteryOptimizations(context.packageName)
                    hasOverlay = Settings.canDrawOverlays(context)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val openSettings = { action: String ->
        try {
            val intent = Intent(action)
            intent.data = Uri.parse("package:${context.packageName}")
            context.startActivity(intent)
        } catch (e: Exception) {
            try {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                intent.data = Uri.parse("package:${context.packageName}")
                context.startActivity(intent)
            } catch (e2: Exception) {
                Toast.makeText(context, "Settings သို့သွား၍မရပါ", Toast.LENGTH_SHORT).show()
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("ခွင့်ပြုချက်များ လိုအပ်ပါသည်", fontWeight = FontWeight.Bold, color = PrimaryColor) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SecondaryColor)
            )
        },
        bottomBar = {
            Surface(shadowElevation = 8.dp, color = SurfaceColor) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Button(
                        onClick = onAccept,
                        enabled = hasLocation && hasMic && hasNoti && hasOverlay,
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor)
                    ) {
                        Text("ဆက်လုပ်မည်", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            }
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().background(BackgroundColor).padding(padding).padding(16.dp).verticalScroll(rememberScrollState())) {

            Text("Call Me Taxi အား အကောင်းဆုံးအသုံးပြုနိုင်ရန် အောက်ပါခွင့်ပြုချက်များ လိုအပ်ပါသည်။", fontSize = 14.sp, color = Color.Gray)
            Spacer(Modifier.height(16.dp))

            Text("မဖြစ်မနေ လိုအပ်သော ခွင့်ပြုချက်များ (Must)", fontWeight = FontWeight.Bold, color = PrimaryColor, fontSize = 16.sp)
            Spacer(Modifier.height(8.dp))

            PermissionItemRow(
                title = "Location (တည်နေရာ)",
                desc = "ယာဉ်မောင်းနှင့် ခရီးသည် အတိအကျချိတ်ဆက်ပေးရန်",
                icon = Icons.Default.LocationOn,
                isGranted = hasLocation,
                onClick = {
                    if (!hasLocation) {
                        locationLauncher.launch(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    } else {
                        openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    }
                }
            )
            PermissionItemRow(
                title = "Microphone (မိုက်ခရိုဖုန်း)",
                desc = "အသံဖမ်း၍ Order တင်နိုင်ရန်",
                icon = Icons.Default.Mic,
                isGranted = hasMic,
                onClick = {
                    if (!hasMic) {
                        micLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
                    } else {
                        openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    }
                }
            )
            PermissionItemRow(
                title = "Notifications (အသိပေးချက်များ)",
                desc = "Order အသစ်ဝင်ခြင်းကို အသိပေးရန်",
                icon = Icons.Default.Notifications,
                isGranted = hasNoti,
                onClick = {
                    if (!hasNoti && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notiLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    }
                }
            )
            PermissionItemRow(
                title = "Display Over Other Apps (Floating Orders)",
                desc = "App အပြင်နှင့် Screen lock အချိန် Order popup ပြရန် မဖြစ်မနေလိုအပ်သည်",
                icon = Icons.Default.Layers,
                isGranted = hasOverlay,
                onClick = {
                    try {
                        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                        intent.data = Uri.parse("package:${context.packageName}")
                        context.startActivity(intent)
                    } catch (e: Exception) {
                        openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    }
                }
            )

            Spacer(Modifier.height(24.dp))
            Text("ရွေးချယ်နိုင်သော ခွင့်ပြုချက်များ (Optional)", fontWeight = FontWeight.Bold, color = PrimaryColor, fontSize = 16.sp)
            Text("အက်ပ်ကို ပိုမိုချောမွေ့စွာ အသုံးပြုနိုင်ရန်", fontSize = 12.sp, color = Color.Gray)
            Spacer(Modifier.height(8.dp))

            PermissionItemRow(
                title = "Background Run",
                desc = "အက်ပ်ပိတ်ထားချိန်တွင်ပါ အလုပ်လုပ်နိုင်ရန် (Battery Optimization ပိတ်ရန်)",
                icon = Icons.Default.BatteryStd,
                isGranted = hasBackground,
                onClick = {
                    try {
                        @SuppressLint("BatteryLife")
                        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        intent.data = Uri.parse("package:${context.packageName}")
                        context.startActivity(intent)
                    } catch (e: Exception) {
                        openSettings(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    }
                }
            )
        }
    }
}

@Composable
fun PermissionItemRow(title: String, desc: String, icon: androidx.compose.ui.graphics.vector.ImageVector, isGranted: Boolean, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).clickable { onClick() },
        colors = CardDefaults.cardColors(containerColor = SurfaceColor),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = title, tint = if (isGranted) Color(0xFF4CAF50) else Color.Gray, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = TextPrimary)
                Text(desc, fontSize = 12.sp, color = Color.Gray)
            }
            if (isGranted) {
                Icon(Icons.Default.CheckCircle, "Granted", tint = Color(0xFF4CAF50))
            } else {
                Icon(Icons.Default.ChevronRight, "Settings", tint = Color.Gray)
            }
        }
    }
}
