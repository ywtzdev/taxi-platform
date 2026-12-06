package com.christayza.pickuptaxi.ui.screens.driver.dispatch

import androidx.compose.material.icons.automirrored.filled.ArrowBack

import android.Manifest
import android.content.pm.PackageManager
import android.app.Activity
import android.content.Intent
import android.provider.ContactsContract
import android.media.MediaRecorder
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.taxi.core.core.compat.BackendCapabilityRegistry
import com.taxi.core.core.concurrency.rememberGuardedCoroutineScope
import com.christayza.pickuptaxi.ui.theme.BackgroundColor
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.ui.theme.SurfaceColor
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import io.appwrite.ID
import io.appwrite.Query
import io.appwrite.models.InputFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import com.christayza.pickuptaxi.ui.components.orders.ScheduledOrderControls
import com.christayza.pickuptaxi.ui.components.orders.ScheduledOrderDraftState
import com.christayza.pickuptaxi.ui.components.orders.OrderAlertPolicy
import com.christayza.pickuptaxi.feature.locations.SavedLocationPickerDialog
import com.christayza.pickuptaxi.feature.orders.domain.OrderWalletPolicy
import android.media.MediaMetadataRetriever

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DispatchScreen(currentPhone: String, currentUserAccount: UserAccount?, onBack: (() -> Unit)?) {
    val scope = rememberGuardedCoroutineScope()

    var customerPhone by remember { mutableStateOf("") }
    var pickupAddress by remember { mutableStateOf("") }
    var dropoffAddress by remember { mutableStateOf("") }
    var pickupMapLink by remember { mutableStateOf("") }
    var dropoffMapLink by remember { mutableStateOf("") }
    var savedLocationPickerTarget by remember { mutableStateOf<String?>(null) }
    var serviceFee by remember { mutableIntStateOf(com.christayza.pickuptaxi.utils.CommissionRules.DEFAULT_DRIVER_COMMISSION) }
    var useCustomServiceFee by remember { mutableStateOf(false) }
    var customServiceFeeStr by remember { mutableStateOf("") }
    var mapLink by remember { mutableStateOf("") }
    var smartDispatchType by remember { mutableStateOf(SmartDispatchType.GLOBAL) }
    var smartDispatchCenter by remember { mutableStateOf<SmartDispatchCenter?>(null) }

    var selectedExcludedDrivers by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showDriverSelectDialog by remember { mutableStateOf(false) }
    var driverProfilesList by remember { mutableStateOf<List<DriverProfile>>(emptyList()) }
    var isLoadingDrivers by remember { mutableStateOf(false) }

    var isDongOrder by remember { mutableStateOf(false) }
    var dongPriceStr by remember { mutableStateOf("") }

    var appCommissionRate by remember { mutableIntStateOf(0) }
    var adminOrderFee by remember { mutableIntStateOf(0) }
    var domeFeeRate by remember { mutableIntStateOf(0) }

    val context = LocalContext.current
    val creatorPhone = currentPhone.trim()
        .ifBlank { currentUserAccount?.phone.orEmpty().trim() }
        .ifBlank { currentUserAccount?.userId.orEmpty().trim() }
    val creatorUserId = currentUserAccount?.userId.orEmpty().trim().ifBlank { creatorPhone }
    var isRecording by remember { mutableStateOf(false) }
    var hasRecordedAudio by remember { mutableStateOf(false) }
    var isUploading by remember { mutableStateOf(false) }
    var mediaRecorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recordingLease by remember { mutableStateOf<Long?>(null) }
    val audioFile = remember { File(context.cacheDir, "record.m4a") }
    var recordingTimeLeft by remember { mutableIntStateOf(20) }

    if (onBack != null) BackHandler { if (!isUploading) onBack() }

    fun finishDispatchRecording(keep: Boolean) {
        val active = mediaRecorder
        val lease = recordingLease
        mediaRecorder = null
        recordingLease = null
        isRecording = false
        val stopped = active != null && runCatching { active.stop() }.isSuccess
        runCatching { active?.release() }
        com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.release(lease)
        hasRecordedAudio = keep && stopped && audioFile.exists() && audioFile.length() > 500L
        if (!hasRecordedAudio) runCatching { audioFile.delete() }
    }

    fun startDispatchRecording() {
        if (isRecording) return
        hasRecordedAudio = false
        if (!com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.acquireExclusive(context) {
                finishDispatchRecording(false)
            }) {
            Toast.makeText(context, "ဖုန်းခေါ်ဆိုမှု သို့မဟုတ် အခြား Recording ရှိနေပါသည်", Toast.LENGTH_SHORT).show()
            return
        }
        recordingLease = com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.currentLeaseId()
        if (recordingLease == null) {
            com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.release()
            return
        }
        try {
            val next = createMediaRecorderCompat(context)
            mediaRecorder = next
            next.setOnErrorListener { failed, _, _ -> if (mediaRecorder === failed) finishDispatchRecording(false) }
            next.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44_100)
                setAudioEncodingBitRate(96_000)
                setOutputFile(audioFile.absolutePath)
                prepare()
                start()
            }
            mediaRecorder = next
            isRecording = true
        } catch (_: Exception) {
            finishDispatchRecording(false)
            Toast.makeText(context, "အသံဖမ်းယူမှု စတင်၍မရပါ", Toast.LENGTH_SHORT).show()
        }
    }

    // Most orders do not use the excluded-driver picker. Do not download the full
    // driver directory when the screen opens; load it only when the picker is used.
    LaunchedEffect(showDriverSelectDialog) {
        if (!showDriverSelectDialog || driverProfilesList.isNotEmpty()) return@LaunchedEffect
        isLoadingDrivers = true
        try {
            val profiles = withContext(Dispatchers.IO) {
                runCatching {
                    AppwriteClient.databases.listDocuments(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_DRIVERS,
                        queries = listOf(
                            Query.limit(1000),
                            Query.select(listOf("phone", "name", "licenseNo", "carType", "carNo", "township", "hasCng"))
                        )
                    ).documents.map { obj ->
                        DriverProfile(
                            phone = obj.data["phone"] as? String ?: "",
                            name = obj.data["name"] as? String ?: "",
                            licenseNo = obj.data["licenseNo"] as? String ?: "",
                            carType = obj.data["carType"] as? String ?: "",
                            carNo = obj.data["carNo"] as? String ?: "",
                            township = obj.data["township"] as? String ?: "",
                            hasCng = obj.data["hasCng"] as? Boolean ?: false,
                            profilePicBase64 = ""
                        )
                    }
                }.getOrElse { emptyList() }
            }
            driverProfilesList = profiles
        } finally {
            isLoadingDrivers = false
        }
    }

    LaunchedEffect(Unit) {
        val settingsDoc = withContext(Dispatchers.IO) {
            runCatching {
                AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_SETTINGS,
                    queries = listOf(Query.limit(1))
                ).documents.firstOrNull()
            }.getOrNull()
        }
        if (settingsDoc != null) {
            appCommissionRate = (settingsDoc.data["appCommission"] as? Number)?.toInt() ?: 0
            adminOrderFee = (settingsDoc.data["adminOrderFee"] as? Number)?.toInt() ?: 0
            domeFeeRate = (settingsDoc.data["domeFee"] as? Number)?.toInt() ?: 0
        }
    }

    val requestPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        if (isGranted) startDispatchRecording() else Toast.makeText(
            context, "Microphone permission is required", Toast.LENGTH_SHORT
        ).show()
    }

    val contactPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                null,
                null,
                null
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use
                val index = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                if (index < 0) return@use
                val raw = cursor.getString(index).orEmpty().trim()
                val digits = raw.filter(Char::isDigit)
                val normalized = if (raw.startsWith("+95") && digits.startsWith("95")) {
                    "0" + digits.drop(2)
                } else {
                    digits
                }
                if (normalized.isNotBlank()) customerPhone = normalized
            }
        }.onFailure {
            Toast.makeText(context, "Contact phone number ကိုဖတ်၍မရပါ", Toast.LENGTH_SHORT).show()
        }
    }

    fun launchPhoneContactPicker() {
        contactPickerLauncher.launch(
            Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)
        )
    }

    val recordingLifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(recordingLifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP || event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) {
                if (mediaRecorder != null || recordingLease != null) finishDispatchRecording(false)
            }
        }
        recordingLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            recordingLifecycleOwner.lifecycle.removeObserver(observer)
            if (mediaRecorder != null || recordingLease != null) finishDispatchRecording(false)
        }
    }

    LaunchedEffect(isRecording) {
        if (isRecording) {
            recordingTimeLeft = 20
            while (recordingTimeLeft > 0 && isRecording) {
                kotlinx.coroutines.delay(1_000L)
                recordingTimeLeft--
            }
            if (isRecording) finishDispatchRecording(true)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Order အသစ်တင်ရန်", fontWeight = FontWeight.Bold, color = PrimaryColor) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(enabled = !isUploading, onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "", tint = PrimaryColor) }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SecondaryColor)
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().background(BackgroundColor).padding(padding)) {
            Card(modifier = Modifier.fillMaxWidth().padding(16.dp), shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = SurfaceColor)) {
                Column(
                    modifier = Modifier
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(20.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text("အောက်ပါ အချက်အလက်များကို ဖြည့်သွင်းပါ။", color = Color.Gray, fontSize = 14.sp)
                    Spacer(modifier = Modifier.height(16.dp))

                    DispatchAudioRecorder(
                        isRecording = isRecording,
                        hasRecordedAudio = hasRecordedAudio,
                        recordingTimeLeft = recordingTimeLeft,
                        onRecordClick = {
                            if (ContextCompat.checkSelfPermission(
                                context, Manifest.permission.RECORD_AUDIO
                            ) != PackageManager.PERMISSION_GRANTED) {
                                requestPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            } else if (isRecording) {
                                finishDispatchRecording(true)
                            } else {
                                startDispatchRecording()
                            }
                        }
                    )

                    Spacer(modifier = Modifier.height(16.dp))
                    SmartDispatchControls(
                        dispatchType = smartDispatchType,
                        onDispatchTypeChange = { smartDispatchType = it },
                        center = smartDispatchCenter,
                        onCenterChange = { smartDispatchCenter = it }
                    )
                    Spacer(modifier = Modifier.height(16.dp))

                    DispatchFormFields(
                        // Typed digits as before; pasted text keeps only the phone number.
                        customerPhone = customerPhone, onCustomerPhoneChange = {
                            if (it.all { char -> char.isDigit() }) customerPhone = it
                            else com.christayza.pickuptaxi.utils.PhoneTextExtractor.extract(it)?.let { phone -> customerPhone = phone }
                        },
                        onPastePhone = {
                            val clip = (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                                .primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                            val phone = com.christayza.pickuptaxi.utils.PhoneTextExtractor.extract(clip)
                            if (phone != null) customerPhone = phone
                            else Toast.makeText(context, "Copy ထားသောစာထဲတွင် ဖုန်းနံပါတ် မတွေ့ပါ", Toast.LENGTH_SHORT).show()
                        },
                        // The system picker grants read access to the chosen contact only: no READ_CONTACTS needed.
                        onPickContact = { launchPhoneContactPicker() },
                        pickupAddress = pickupAddress, onPickupAddressChange = { pickupAddress = it; pickupMapLink = "" },
                        dropoffAddress = dropoffAddress, onDropoffAddressChange = { dropoffAddress = it; dropoffMapLink = "" },
                        isDongOrder = isDongOrder, onIsDongOrderChange = { isDongOrder = it },
                        dongPriceStr = dongPriceStr, onDongPriceStrChange = { if (it.all { char -> char.isDigit() }) dongPriceStr = it },
                        useCustomServiceFee = useCustomServiceFee, onUseCustomServiceFeeChange = { useCustomServiceFee = it },
                        customServiceFeeStr = customServiceFeeStr, onCustomServiceFeeStrChange = { if (it.all { char -> char.isDigit() }) customServiceFeeStr = it },
                        serviceFee = serviceFee, onServiceFeeChange = { serviceFee = it },
                        userRole = currentUserAccount?.role, selectedExcludedDriversCount = selectedExcludedDrivers.size,
                        onShowDriverSelectDialog = { showDriverSelectDialog = true },
                        onPickPickupLocation = { savedLocationPickerTarget = "pickup" },
                        onPickDropoffLocation = { savedLocationPickerTarget = "dropoff" }
                    )

                    ScheduledOrderControls()

                    // The location icon of the order form lists the saved
                    // locations (Admin > Saved Locations) only, not the customer start/end map screen.
                    savedLocationPickerTarget?.let { target ->
                        SavedLocationPickerDialog(
                            title = if (target == "pickup") "စမှတ် • သိမ်းထားသော နေရာများ" else "ဆုံးမှတ် • သိမ်းထားသော နေရာများ",
                            onDismiss = { savedLocationPickerTarget = null },
                            onSelect = { item ->
                                val link = "https://www.google.com/maps/search/?api=1&query=${item.latitude},${item.longitude}"
                                if (target == "pickup") {
                                    pickupAddress = item.name
                                    pickupMapLink = link
                                } else {
                                    dropoffAddress = item.name
                                    dropoffMapLink = link
                                }
                                savedLocationPickerTarget = null
                            }
                        )
                    }

                    if (showDriverSelectDialog) {
                        DispatchDriverDialog(
                            driverProfilesList = driverProfilesList,
                            selectedExcludedDrivers = selectedExcludedDrivers,
                            isLoading = isLoadingDrivers,
                            onDismiss = { showDriverSelectDialog = false },
                            onSelectionChange = { selectedExcludedDrivers = it }
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    Button(
                        onClick = {
                            if (customerPhone.isNotEmpty() && hasRecordedAudio && audioFile.exists()) {
                                if (isDongOrder && dongPriceStr.isEmpty()) {
                                    Toast.makeText(context, "ဒုံးဈေး Amount ကို ထည့်သွင်းပါ", Toast.LENGTH_SHORT).show()
                                    return@Button
                                }
                                if (smartDispatchType == SmartDispatchType.DISTANCE && smartDispatchCenter == null) {
                                    Toast.makeText(context, "Distance Order အတွက် Center Location ကိုရွေးပါ", Toast.LENGTH_LONG).show()
                                    return@Button
                                }

                                val parsedCustomFee = customServiceFeeStr.toIntOrNull() ?: 0
                                if (useCustomServiceFee && parsedCustomFee < 2000) {
                                    Toast.makeText(context, "Custom Commission သည် 2000 Ks အထက် ဖြစ်ရပါမည်", Toast.LENGTH_SHORT).show()
                                    return@Button
                                }

                                if (creatorPhone.isBlank()) {
                                    Toast.makeText(context, "Account phone/User ID မရှိသဖြင့် Order တင်၍မရပါ။ Login ပြန်ဝင်ပါ။", Toast.LENGTH_LONG).show()
                                    return@Button
                                }

                                isUploading = true
                                val dateStr = SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date())

                                scope.launch {
                                    try {
                                        val audioBytes = withContext(Dispatchers.IO) {
                                            runCatching { audioFile.readBytes() }.getOrElse { ByteArray(0) }
                                        }
                                        if (audioBytes.isEmpty() || audioBytes.size < 500) {
                                            isUploading = false
                                            Toast.makeText(context, "အသံဖိုင် မှားယွင်းနေပါသည်။ ကျေးဇူးပြု၍ ပြန်လည်ဖမ်းယူပါ", Toast.LENGTH_SHORT).show()
                                            return@launch
                                        }

                                        val shownId = withContext(Dispatchers.IO) {
                                            // Re-read the creator's live wallet before allocating an
                                            // order number or uploading audio. V39 repeats the check.
                                            val liveCreator = AppwriteClient.databases.listDocuments(
                                                AppwriteClient.DATABASE_ID,
                                                AppwriteClient.COL_USERS,
                                                listOf(
                                                    Query.equal("userId", creatorUserId),
                                                    Query.limit(1),
                                                    Query.select(listOf("balance"))
                                                )
                                            ).documents.singleOrNull()
                                                ?: error("Account information is unavailable.")
                                            val liveCreatorBalance =
                                                (liveCreator.data["balance"] as? Number)?.toInt() ?: 0
                                            if (!OrderWalletPolicy.canCreateOrAccept(liveCreatorBalance)) {
                                                error("ငွေလက်ကျန် ၂၀၀၀ ကျပ်အောက် ဖြစ်နေသဖြင့် Order တင်၍မရပါ။")
                                            }

                                            val creatorName = currentUserAccount?.driverName.orEmpty().trim().ifBlank {
                                                val myProfileQ = AppwriteClient.databases.listDocuments(
                                                    AppwriteClient.DATABASE_ID,
                                                    AppwriteClient.COL_DRIVERS,
                                                    listOf(
                                                        Query.equal("phone", creatorPhone),
                                                        Query.limit(1),
                                                        Query.select(listOf("name"))
                                                    )
                                                )
                                                (myProfileQ.documents.firstOrNull()?.data?.get("name") as? String).orEmpty().ifBlank { "Admin" }
                                            }

                                            val counterQ = AppwriteClient.databases.listDocuments(
                                                AppwriteClient.DATABASE_ID,
                                                AppwriteClient.COL_SYSTEM_COUNTERS,
                                                listOf(Query.equal("counterName", "DailyOrder_$dateStr"), Query.limit(1))
                                            )
                                            val count = if (counterQ.documents.isNotEmpty()) {
                                                val doc = counterQ.documents.first()
                                                val c = (doc.data["count"] as? Number)?.toInt() ?: 0
                                                AppwriteClient.databases.updateDocument(AppwriteClient.DATABASE_ID, AppwriteClient.COL_SYSTEM_COUNTERS, doc.id, mapOf("count" to c + 1))
                                                c + 1
                                            } else {
                                                AppwriteClient.databases.createDocument(AppwriteClient.DATABASE_ID, AppwriteClient.COL_SYSTEM_COUNTERS, ID.unique(), mapOf("counterName" to "DailyOrder_$dateStr", "count" to 1))
                                                1
                                            }

                                            val visibleId = String.format("%03d", count)
                                            val customId = UUID.randomUUID().toString()
                                            val v2Allocation = if (BackendCapabilityRegistry.current().orderIdV2Enabled) {
                                                V39BusinessApi.call(
                                                    action = "ALLOCATE_ORDER_ID",
                                                    payload = JSONObject()
                                                        .put("source", if (smartDispatchType == SmartDispatchType.DISTANCE) "distance" else "app")
                                                        .put("mode", if (isDongOrder) "dong" else "meter")
                                                        .put("operationKey", "app-order:$customId")
                                                )
                                            } else null
                                            val orderDisplayIdV2 = v2Allocation?.optString("displayId").orEmpty()
                                            val reservationId = v2Allocation?.optString("reservationId").orEmpty()

                                            val tempAudioFile = File.createTempFile("audio", ".m4a", context.cacheDir)
                                            val audioUrl = try {
                                                FileOutputStream(tempAudioFile).use { it.write(audioBytes) }
                                                val uploadedFile = AppwriteClient.storage.createFile(AppwriteClient.BUCKET_ID, ID.unique(), InputFile.fromFile(tempAudioFile))
                                                "${AppwriteClient.ENDPOINT}/storage/buckets/${AppwriteClient.BUCKET_ID}/files/${uploadedFile.id}/view?project=${AppwriteClient.PROJECT_ID}"
                                            } finally {
                                                tempAudioFile.delete()
                                            }

                                            val dp = dongPriceStr.toIntOrNull() ?: 0
                                            val role = currentUserAccount?.role ?: "Driver"
                                            val isAdmin = role == "Admin" || role == "SuperAdmin" || role == "Monitor"

                                            val orderCreatedAt = System.currentTimeMillis()
                                            val scheduledEnabled = ScheduledOrderDraftState.enabled.value
                                            val scheduledAtValue = ScheduledOrderDraftState.scheduledAt.value
                                            if (scheduledEnabled && scheduledAtValue <= orderCreatedAt) {
                                                throw IllegalArgumentException("ကြိုတင် Order အတွက် အနာဂတ် Date / Time ကိုရွေးပါ။")
                                            }
                                            val orderAlertExpiresAt = orderCreatedAt + OrderAlertPolicy.TTL_MS
                                            val audioDurationMs = runCatching {
                                                val retriever = MediaMetadataRetriever()
                                                try {
                                                    retriever.setDataSource(audioFile.absolutePath)
                                                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                                        ?.toLongOrNull() ?: 0L
                                                } finally { retriever.release() }
                                            }.getOrDefault(0L).coerceIn(0L, 120_000L)
                                            val selectedCenter = smartDispatchCenter

                                            val orderData = mutableMapOf<String, Any>(
                                                    "customId" to customId,
                                                    "customerPhone" to customerPhone,
                                                    "pickupAddress" to pickupAddress,
                                                    "dropoffAddress" to dropoffAddress,
                                                    "mapLink" to mapLink,
                                                    "pickupMapLink" to pickupMapLink,
                                                    "dropoffMapLink" to dropoffMapLink,
                                                    "audioBase64" to audioUrl,
                                                    "status" to "pending",
                                                    "createdBy" to creatorPhone,
                                                    "creatorId" to creatorUserId,
                                                    "creatorName" to (creatorName ?: ""),
                                                    "iceOrder" to false,
                                                    "timestamp" to orderCreatedAt,
                                                    "visibleOrderId" to visibleId,
                                                    "isDongOrder" to isDongOrder,
                                                    "dongPrice" to dp,
                                                    "appCommission" to appCommissionRate,
                                                    "adminOrderCommission" to if (isAdmin) adminOrderFee else 0,
                                                    "serviceFee" to if (isAdmin) 0 else serviceFee,
                                                    "customServiceFee" to if (isAdmin || !useCustomServiceFee) 0 else parsedCustomFee,
                                                    "domeFee" to domeFeeRate,
                                                    "isAdminOrder" to isAdmin,
                                                    "excludedDriverIds" to selectedExcludedDrivers.toList(),
                                                    "isLocked" to false,
                                                    "isScheduled" to scheduledEnabled,
                                                    "scheduledAt" to if (scheduledEnabled) scheduledAtValue else 0L,
                                                    "alertRevision" to 1,
                                                    "alertRequestedAt" to orderCreatedAt,
                                                    "alertExpiresAt" to orderAlertExpiresAt,
                                                    "scheduledReminderSentAt" to 0L,
                                                    "dispatchRevision" to 1,
                                                    "dispatchType" to smartDispatchType.name,
                                                    "dispatchCenterLat" to (selectedCenter?.latitude ?: 0.0),
                                                    "dispatchCenterLng" to (selectedCenter?.longitude ?: 0.0),
                                                    "dispatchCenterName" to (selectedCenter?.name ?: ""),
                                                    "dispatchCenterSource" to (selectedCenter?.source?.name ?: ""),
                                                    "dispatchCenterRef" to (selectedCenter?.reference ?: ""),
                                                    "dispatchStartedAt" to orderCreatedAt,
                                                    "dispatchWave" to "",
                                                    "dispatchHasClaim" to false,
                                                    "dispatchClaimRevealAt" to 0L,
                                                    "audioDurationMs" to audioDurationMs
                                                )
                                            if (smartDispatchType == SmartDispatchType.DISTANCE && selectedCenter != null) {
                                                orderData["pickupLat"] = selectedCenter.latitude
                                                orderData["pickupLng"] = selectedCenter.longitude
                                            }
                                            if (orderDisplayIdV2.isNotBlank()) {
                                                orderData["orderDisplayIdV2"] = orderDisplayIdV2
                                                orderData["orderIdSchemeVersion"] = 2
                                            }
                                            V39BusinessApi.call(
                                                action = "CREATE_ORDER",
                                                payload = JSONObject()
                                                    .put("orderDocumentId", customId)
                                                    .put("operationKey", "app-order:$customId")
                                                    .put("orderData", JSONObject(orderData.toMap()))
                                            ).also { createdOrder ->
                                                val authoritativeDisplayId = createdOrder.optString("displayId").trim()
                                                require(authoritativeDisplayId.isNotBlank()) { "Order number is unavailable." }
                                                if (orderDisplayIdV2.isNotBlank()) {
                                                    require(authoritativeDisplayId == orderDisplayIdV2) {
                                                        "Server order number does not match the allocated order number."
                                                    }
                                                }
                                            }
                                            ScheduledOrderDraftState.reset()

                                            // New-order wave targeting is server-authoritative.

                                            AppSyncCoordinator.requestOrderRefresh(customId, "LOCAL_CREATE")
                                            orderDisplayIdV2.ifBlank { visibleId }
                                        }

                                        isUploading = false
                                        Toast.makeText(context, "Order အသစ် တင်ပြီးပါပြီ (ID: $shownId)", Toast.LENGTH_LONG).show()
                                        customerPhone = ""; pickupAddress = ""; dropoffAddress = ""; mapLink = ""; dongPriceStr = ""; isDongOrder = false; hasRecordedAudio = false; useCustomServiceFee = false; customServiceFeeStr = ""; serviceFee = com.christayza.pickuptaxi.utils.CommissionRules.DEFAULT_DRIVER_COMMISSION
                                        smartDispatchType = SmartDispatchType.GLOBAL
                                        smartDispatchCenter = null
                                        if (onBack != null) onBack()
                                    } catch (e: Exception) {
                                        isUploading = false
                                        Toast.makeText(context, "Order တင်ရာတွင် အမှားရှိပါသည်: ${e.message}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            } else {
                                Toast.makeText(context, "Phone Number နှင့် အသံဖမ်းယူမှု မဖြစ်မနေ လိုအပ်ပါသည်", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                        enabled = !isUploading
                    ) {
                        Text(if (isUploading) "Order တင်နေပါသည်..." else "ကားငှားရန် Order တင်မည်", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = if (isUploading) Color.White else SecondaryColor)
                    }
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
private fun createMediaRecorderCompat(context: android.content.Context): MediaRecorder =
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
        MediaRecorder(context)
    } else {
        MediaRecorder()
    }
