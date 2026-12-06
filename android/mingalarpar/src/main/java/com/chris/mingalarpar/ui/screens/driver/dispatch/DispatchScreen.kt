package com.chris.mingalarpar.ui.screens.driver.dispatch

import com.chris.mingalarpar.utils.RecordingSilenceGuard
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
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.chris.mingalarpar.core.backend.PendingCommandKeys
import com.chris.mingalarpar.core.backend.CommandArtifactIdentity
import com.chris.mingalarpar.ui.theme.BackgroundColor
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SecondaryColor
import com.chris.mingalarpar.ui.theme.SurfaceColor
import com.taxi.core.core.concurrency.rememberGuardedCoroutineScope
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.chris.mingalarpar.utils.SessionEventGate
import io.appwrite.exceptions.AppwriteException
import io.appwrite.Query
import io.appwrite.models.InputFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import com.chris.mingalarpar.ui.components.orders.ScheduledOrderControls
import com.chris.mingalarpar.ui.components.orders.ScheduledOrderDraftState
import com.chris.mingalarpar.ui.components.orders.OrderAlertPolicy
import com.chris.mingalarpar.feature.locations.SavedLocationPickerDialog
import android.media.MediaMetadataRetriever
import com.chris.mingalarpar.utils.OrderRecordingAudioFocus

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
    var serviceFee by remember { mutableIntStateOf(1000) }
    var mapLink by remember { mutableStateOf("") }
    var smartDispatchType by remember { mutableStateOf(SmartDispatchType.GLOBAL) }
    var smartDispatchCenter by remember { mutableStateOf<SmartDispatchCenter?>(null) }

    var driverIdsByPhone by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var driverDirectoryLoading by remember { mutableStateOf(false) }
    var driverDirectoryError by remember { mutableStateOf("") }
    var driverDirectoryLoaded by remember { mutableStateOf(false) }
    var driverDirectoryReload by remember { mutableIntStateOf(0) }
    var selectedExcludedDrivers by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showDriverSelectDialog by remember { mutableStateOf(false) }
    var driverProfilesList by remember { mutableStateOf<List<DriverProfile>>(emptyList()) }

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
    if (onBack != null) {
        BackHandler {
            if (!isUploading) onBack()
        }
    }
    var mediaRecorder by remember { mutableStateOf<MediaRecorder?>(null) }
    val audioFile = remember { File(context.cacheDir, "dispatch_audio_${java.util.UUID.randomUUID()}.m4a") }
    var recordingTimeLeft by remember { mutableIntStateOf(20) }
    var recordingLease by remember { mutableStateOf<Long?>(null) }
    // Keep Mic and Contacts as separate actions; suppress accidental post-record Contacts launch.
    var lastRecordInteractionAt by remember { mutableStateOf(0L) }
    val RECORD_CONTACT_DEBOUNCE_MS = 1_500L

    fun finishDispatchRecording(keep: Boolean) {
        val recorder = mediaRecorder
        val lease = recordingLease

        // Ignore stale duplicate finish callbacks after ownership was already cleared.
        // A real active recording still follows the normal stop/release/delete path.
        val ownsRecording = recorder != null || lease != null || isRecording
        if (!ownsRecording) return

        mediaRecorder = null
        recordingLease = null
        isRecording = false
        if (keep) {
            lastRecordInteractionAt = android.os.SystemClock.elapsedRealtime()
        }
        val stopped = recorder != null && runCatching { recorder.stop() }.isSuccess
        runCatching { recorder?.release() }
        OrderRecordingAudioFocus.release(lease)
        hasRecordedAudio = keep && stopped && audioFile.exists() && audioFile.length() > 500
        if (!hasRecordedAudio) runCatching { audioFile.delete() }
    }

    fun startDispatchRecording() {
        if (isRecording) return
        hasRecordedAudio = false
        if (!OrderRecordingAudioFocus.acquireExclusive(context) { finishDispatchRecording(false) }) {
            Toast.makeText(context, "အခြားအသံများကို မပိတ်နိုင်သေးပါ။ အသံဖမ်းခြင်း မစတင်ပါ။", Toast.LENGTH_SHORT).show()
            return
        }
        recordingLease = OrderRecordingAudioFocus.currentLeaseId()
        if (recordingLease == null) return
        try {
            val recorder = createMediaRecorderCompat(context)
            mediaRecorder = recorder // Own it before prepare/start can throw.
            recorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44_100)
                setAudioEncodingBitRate(96_000)
                setOutputFile(audioFile.absolutePath)
                prepare()
                start()
            }
            isRecording = true
        } catch (_: Exception) {
            finishDispatchRecording(false)
            Toast.makeText(context, "အသံဖမ်းယူမှု စတင်၍မရပါ", Toast.LENGTH_SHORT).show()
        }
    }

    // Most orders do not use the excluded-driver picker. Do not download the full
    // driver directory when the screen opens; load it only when the picker is used.
    LaunchedEffect(showDriverSelectDialog, driverDirectoryReload) {
        if (!showDriverSelectDialog || driverDirectoryLoaded) return@LaunchedEffect
        driverDirectoryLoading = true
        driverDirectoryError = ""
        try {
            val directory = withContext(Dispatchers.IO) { loadExcludedDriverDirectory() }
            driverProfilesList = directory.profiles
            driverIdsByPhone = directory.idsByPhone
            driverDirectoryLoaded = true
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { driverDirectoryError = "ယာဉ်မောင်းစာရင်း မရရှိပါ။ ထပ်စမ်းပါ။" }
        finally { driverDirectoryLoading = false }
    }

    LaunchedEffect(Unit) {
        try {
            val results = withContext(Dispatchers.IO) {
                AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_SETTINGS,
                    queries = listOf(Query.limit(1))
                )
            }
            if (results.documents.isNotEmpty()) {
                val obj = results.documents.first()
                appCommissionRate = (obj.data["appCommission"] as? Number)?.toInt() ?: 0
                adminOrderFee = (obj.data["adminOrderFee"] as? Number)?.toInt() ?: 0
                domeFeeRate = (obj.data["domeFee"] as? Number)?.toInt() ?: 0
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            com.taxi.core.core.logging.AppLog.w("DispatchScreen", "Failed to load fee settings", e)
            Toast.makeText(
                context,
                com.chris.mingalarpar.utils.AppText.t(
                    "Unable to load fee settings. Check your connection.",
                    "နှုန်းထားဆက်တင်များ ဖတ်၍မရပါ။ ကွန်ရက်စစ်ဆေးပါ။"
                ),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val requestPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        if (!isGranted) Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Microphone permission is required", "မိုက်ခရိုဖုန်း ခွင့်ပြုချက် လိုအပ်ပါသည်"), Toast.LENGTH_SHORT).show()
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
            Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Unable to read the contact phone number.", "ဆက်သွယ်ရန် ဖုန်းနံပါတ် ကိုဖတ်၍မရပါ"), Toast.LENGTH_SHORT).show()
        }
    }

    fun launchPhoneContactPicker() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (
            isRecording ||
            now - lastRecordInteractionAt < RECORD_CONTACT_DEBOUNCE_MS
        ) {
            return
        }
        runCatching {
            contactPickerLauncher.launch(
                Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)
            )
        }.onFailure {
            Toast.makeText(
                context,
                com.chris.mingalarpar.utils.AppText.t("Unable to open contacts.", "ဆက်သွယ်ရန်စာရင်း ဖွင့်၍မရပါ"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }


    DisposableEffect(Unit) {
        onDispose {
            // Delegated state is read here, not captured at the preceding composition.
            if (mediaRecorder != null || recordingLease != null) finishDispatchRecording(false)
            runCatching { audioFile.delete() }
        }
    }
    RecordingSilenceGuard(isRecording, recordingLease) { finishDispatchRecording(false) }

    LaunchedEffect(isRecording) {
        if (isRecording) {
            recordingTimeLeft = 20
            while (recordingTimeLeft > 0 && isRecording) {
                delay(1000)
                recordingTimeLeft--
            }
            if (isRecording) {
                finishDispatchRecording(true)
                Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("The 20-second recording limit was reached", "အသံဖမ်းချိန် စက္ကန့် ၂၀ ပြည့်သွားပါပြီ"), Toast.LENGTH_SHORT).show()
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(com.chris.mingalarpar.utils.AppText.t("Create new order", "Order အသစ်တင်ရန်"), fontWeight = FontWeight.Bold, color = com.chris.mingalarpar.ui.theme.MPBrand.White) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(enabled = !isUploading, onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "", tint = com.chris.mingalarpar.ui.theme.MPBrand.White) }
                    }
                },
                colors = com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors()
            )
        },
        containerColor = com.chris.mingalarpar.ui.theme.BackgroundColor
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(BackgroundColor)
                .padding(padding)
                .consumeWindowInsets(padding)
                .navigationBarsPadding()
                .imePadding()
        ) {
            Card(modifier = Modifier.fillMaxWidth().padding(16.dp), shape = RoundedCornerShape(28.dp), colors = CardDefaults.cardColors(containerColor = SurfaceColor),
    border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
        elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
                    Text(com.chris.mingalarpar.utils.AppText.t("Fill in the information below.", "အောက်ပါ အချက်အလက်များကို ဖြည့်သွင်းပါ။"), color = Color.Gray, fontSize = 14.sp)
                    Spacer(modifier = Modifier.height(16.dp))

                    DispatchAudioRecorder(
                        isRecording = isRecording,
                        hasRecordedAudio = hasRecordedAudio,
                        recordingTimeLeft = recordingTimeLeft,
                        onRecordClick = {
                            lastRecordInteractionAt = android.os.SystemClock.elapsedRealtime()
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                requestPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            } else {
                                if (isRecording) finishDispatchRecording(true) else startDispatchRecording()
                            }
                        }
                    )

                    Spacer(modifier = Modifier.height(16.dp))
                    // Global/Distance is available to every order creator. Staff-first
                    // routing for a GLOBAL order remains private backend behavior.
                    SmartDispatchControls(
                        dispatchType = smartDispatchType,
                        onDispatchTypeChange = { smartDispatchType = it },
                        center = smartDispatchCenter,
                        onCenterChange = { smartDispatchCenter = it }
                    )
                    Spacer(modifier = Modifier.height(16.dp))

                    DispatchFormFields(
                        customerPhone = customerPhone, onCustomerPhoneChange = { if (it.all { char -> char.isDigit() }) customerPhone = it },
                        // The system picker grants read access to the chosen contact only: no READ_CONTACTS needed.
                        onPickContact = { launchPhoneContactPicker() },
                        pickupAddress = pickupAddress, onPickupAddressChange = { pickupAddress = it; pickupMapLink = "" },
                        dropoffAddress = dropoffAddress, onDropoffAddressChange = { dropoffAddress = it; dropoffMapLink = "" },
                        isDongOrder = isDongOrder, onIsDongOrderChange = { isDongOrder = it },
                        dongPriceStr = dongPriceStr, onDongPriceStrChange = { if (it.all { char -> char.isDigit() }) dongPriceStr = it },
                        serviceFee = serviceFee, onServiceFeeChange = { serviceFee = if (currentUserAccount?.role.equals("Driver", ignoreCase = true)) 1000 else it },
                        userRole = currentUserAccount?.role, selectedExcludedDriversCount = selectedExcludedDrivers.size,
                        onShowDriverSelectDialog = { showDriverSelectDialog = true },
                        onPickPickupLocation = { savedLocationPickerTarget = "pickup" },
                        onPickDropoffLocation = { savedLocationPickerTarget = "dropoff" }
                    )

                    ScheduledOrderControls()

                    savedLocationPickerTarget?.let { target ->
                        SavedLocationPickerDialog(
                            title = if (target == "pickup") com.chris.mingalarpar.utils.AppText.t("saved pickup location", "စတင်မည့် သိမ်းထားသောနေရာ") else com.chris.mingalarpar.utils.AppText.t("saved drop-off location", "ဆင်းမည့် သိမ်းထားသောနေရာ"),
                            onDismiss = { savedLocationPickerTarget = null },
                            onSelect = { location ->
                                if (target == "pickup") {
                                    pickupAddress = location.name
                                    pickupMapLink = location.mapLink
                                } else {
                                    dropoffAddress = location.name
                                    dropoffMapLink = location.mapLink
                                }
                                savedLocationPickerTarget = null
                            }
                        )
                    }

                    if (showDriverSelectDialog) {
                        DispatchDriverDialog(
                            driverProfilesList = driverProfilesList, selectedExcludedDrivers = selectedExcludedDrivers,
                            driverIdsByPhone = driverIdsByPhone, loading = driverDirectoryLoading, error = driverDirectoryError,
                            onRetry = { driverDirectoryLoaded = false; driverDirectoryReload++ },
                            onDismiss = { showDriverSelectDialog = false }, onSelectionChange = { selectedExcludedDrivers = it }
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    Button(
                        onClick = {
                            com.chris.mingalarpar.utils.LowWalletAlerts.attempt(context, currentUserAccount?.userId.orEmpty(), currentUserAccount?.balance, "create_submit")
                            // Submit uses the actual finished audio file as truth; hasRecordedAudio is UI state only.
                            val submitPhoneReady = customerPhone.trim().isNotEmpty()
                            val submitAudioSize = runCatching { if (audioFile.exists()) audioFile.length() else 0L }.getOrDefault(0L)
                            val submitAudioReady = !isRecording && submitAudioSize > 500L
                            hasRecordedAudio = submitAudioReady
                            if (!submitPhoneReady) {
                                Toast.makeText(context, "ဖုန်းနံပါတ် မဖြစ်မနေလိုအပ်ပါသည်", Toast.LENGTH_SHORT).show()
                                return@Button
                            }
                            if (!submitAudioReady) {
                                Toast.makeText(context, "အသံဖမ်းယူမှု မဖြစ်မနေလိုအပ်ပါသည်။ အသံကိုဖမ်းပြီး Stop လုပ်ပါ", Toast.LENGTH_SHORT).show()
                                return@Button
                            }
                            if (submitPhoneReady && submitAudioReady) {
                                if (isDongOrder && dongPriceStr.isEmpty()) {
                                    Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Enter the fixed fare amount.", "ဒုံးဈေး ငွေပမာဏကို ထည့်သွင်းပါ"), Toast.LENGTH_SHORT).show()
                                    return@Button
                                }
                                if (smartDispatchType == SmartDispatchType.DISTANCE && smartDispatchCenter == null) {
                                    Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Select a center location for the distance order.", "အကွာအဝေးအလိုက် အော်ဒါ အတွက် ဗဟို တည်နေရာ ကိုရွေးပါ"), Toast.LENGTH_LONG).show()
                                    return@Button
                                }

                                val isDriverCreator = currentUserAccount?.role.equals("Driver", ignoreCase = true)
                                if (isDriverCreator && serviceFee != 1000) {
                                    Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Driver order commission is 1000 Ks.", "Driver အော်ဒါ ကော်မရှင်မှာ ၁၀၀၀ ကျပ် ဖြစ်ပါသည်။"), Toast.LENGTH_SHORT).show()
                                    return@Button
                                }

                                if (creatorPhone.isBlank()) {
                                    Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Cannot create an order because the account phone/User ID is missing. Please sign in again.", "အကောင့်ဖုန်း/အသုံးပြုသူ ID မရှိသဖြင့် အော်ဒါတင်၍မရပါ။ အကောင့်ပြန်ဝင်ပါ။"), Toast.LENGTH_LONG).show()
                                    return@Button
                                }

                                isUploading = true
                                val owner = SessionEventGate.snapshot()
                                if (owner == null || owner.phone != creatorPhone || owner.userId != creatorUserId) {
                                    isUploading = false
                                    Toast.makeText(context, "Login ပြန်ဝင်ပါ။", Toast.LENGTH_LONG).show()
                                    return@Button
                                }
                                val staffCreator = currentUserAccount?.role.orEmpty().replace(" ", "").lowercase() in
                                    setOf("admin", "superadmin", "monitor")
                                val selectedCenter = smartDispatchCenter
                                val scheduledEnabled = ScheduledOrderDraftState.enabled.value
                                val scheduledAtValue = if (scheduledEnabled) ScheduledOrderDraftState.scheduledAt.value else 0L
                                // Freeze every field before launching IO: edits or realtime settings
                                // refreshes must not mutate a payload after its intent key was chosen.
                                val draft = buildMap<String, Any> {
                                    put("customerPhone", customerPhone); put("pickupAddress", pickupAddress)
                                    put("dropoffAddress", dropoffAddress); put("mapLink", mapLink)
                                    put("pickupMapLink", pickupMapLink); put("dropoffMapLink", dropoffMapLink)
                                    put("status", "pending"); put("createdBy", creatorPhone); put("creatorId", creatorUserId)
                                    put("iceOrder", false); put("isDongOrder", isDongOrder)
                                    put("dongPrice", (dongPriceStr.toIntOrNull() ?: 0))
                                    put("appCommission", appCommissionRate)
                                    put("adminOrderCommission", if (staffCreator) adminOrderFee else 0)
                                    put("serviceFee", if (staffCreator) 0 else if (isDriverCreator) 1000 else serviceFee)
                                    put("customServiceFee", 0); put("domeFee", domeFeeRate)
                                    put("isAdminOrder", staffCreator); put("excludedDriverIds", selectedExcludedDrivers.sorted())
                                    put("isLocked", false); put("isScheduled", scheduledEnabled); put("scheduledAt", scheduledAtValue)
                                    put("alertRevision", 1); put("scheduledReminderSentAt", 0L); put("dispatchRevision", 1)
                                    put("dispatchType", smartDispatchType.name)
                                    put("dispatchCenterLat", (selectedCenter?.latitude ?: 0.0))
                                    put("dispatchCenterLng", (selectedCenter?.longitude ?: 0.0))
                                    put("dispatchCenterName", (selectedCenter?.name ?: ""))
                                    put("dispatchCenterSource", (selectedCenter?.source?.name ?: ""))
                                    put("dispatchCenterRef", (selectedCenter?.reference ?: ""))
                                    if (smartDispatchType == SmartDispatchType.DISTANCE && selectedCenter != null) {
                                        put("pickupLat", selectedCenter.latitude)
                                        put("pickupLng", selectedCenter.longitude)
                                    }
                                    put("dispatchWave", ""); put("dispatchHasClaim", false); put("dispatchClaimRevealAt", 0L)
                                }

                                scope.launch {
                                    try {
                                        val createdOrder = withContext(Dispatchers.IO) {
                                            val audioBytes = try { audioFile.readBytes() } catch (_: Exception) { ByteArray(0) }
                                            if (audioBytes.isEmpty() || audioBytes.size < 500) {
                                                throw IllegalArgumentException(
                                                    com.chris.mingalarpar.utils.AppText.t(
                                                        "The audio file is invalid. Please record it again.",
                                                        "အသံဖိုင် မှားယွင်းနေပါသည်။ ကျေးဇူးပြု၍ ပြန်လည်ဖမ်းယူပါ"
                                                    )
                                                )
                                            }
                                            val audioDigest = PendingCommandKeys.digest(audioBytes)
                                            val draftIntent = "app-order:" + PendingCommandKeys.digest(
                                                JSONObject(draft).put("audio", audioDigest).toString().toByteArray()
                                            )

                                            SessionEventGate.requireCurrent(owner.epoch)
                                            val commandKey = PendingCommandKeys.acquire(draftIntent)
                                            // CREATE_ORDER checks the live wallet for new orders, but
                                            // recovers an existing intent even if the wallet later
                                            // changed. A separate preflight must not block that retry.

                                            SessionEventGate.requireCurrent(owner.epoch)
                                            // Daily numbering and reservations are server-owned. A
                                            // retained intent also survives an uncertain CREATE response.
                                            val customId = CommandArtifactIdentity.orderId(commandKey.value)
                                            // CREATE_ORDER allocates and binds its number in the same
                                            // server transaction. A separate allocation both wastes a
                                            // number and conflicts with the CREATE receipt namespace.

                                            val audioId = CommandArtifactIdentity.orderAudioId(commandKey.value)
                                            var audioDurationMs = 0L
                                            val tempAudioFile = File.createTempFile("audio", ".m4a", context.cacheDir)
                                            try {
                                                FileOutputStream(tempAudioFile).use { it.write(audioBytes) }
                                                audioDurationMs = runCatching {
                                                    val retriever = MediaMetadataRetriever()
                                                    try {
                                                        retriever.setDataSource(tempAudioFile.absolutePath)
                                                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                                                    } finally { retriever.release() }
                                                }.getOrDefault(0L).coerceIn(0L, 120_000L)
                                                SessionEventGate.requireCurrent(owner.epoch)
                                                try {
                                                    AppwriteClient.storage.createFile(AppwriteClient.BUCKET_ID, audioId, InputFile.fromFile(tempAudioFile))
                                                } catch (error: AppwriteException) {
                                                    if (error.code != 409) throw error
                                                    val existing = AppwriteClient.storage.getFile(AppwriteClient.BUCKET_ID, audioId)
                                                    check(existing.signature == audioDigest && existing.sizeOriginal == audioBytes.size.toLong()) {
                                                        "Order audio upload identity mismatch"
                                                    }
                                                }
                                            } finally {
                                                runCatching { tempAudioFile.delete() }
                                            }
                                            val audioUrl = "${AppwriteClient.ENDPOINT}/storage/buckets/${AppwriteClient.BUCKET_ID}/files/$audioId/view?project=${AppwriteClient.PROJECT_ID}"

                                            val orderCreatedAt = CommandArtifactIdentity.createdAt(commandKey.value)
                                            if (scheduledEnabled && scheduledAtValue <= orderCreatedAt) {
                                                throw IllegalArgumentException("ကြိုတင် Order အတွက် အနာဂတ် Date / Time ကိုရွေးပါ။")
                                            }
                                            val orderData = draft.toMutableMap().apply {
                                                put("customId", customId); put("audioBase64", audioUrl)
                                                put("timestamp", orderCreatedAt); put("alertRequestedAt", orderCreatedAt)
                                                put("alertExpiresAt", orderCreatedAt + OrderAlertPolicy.TTL_MS)
                                                put("dispatchStartedAt", orderCreatedAt); put("audioDurationMs", audioDurationMs)
                                            }
                                            SessionEventGate.requireCurrent(owner.epoch)
                                            val response = V39BusinessApi.call(
                                                action = "CREATE_ORDER",
                                                payload = JSONObject()
                                                    .put("orderDocumentId", customId)
                                                    .put("operationKey", "app-order:$customId")
                                                    .put("orderData", JSONObject(orderData.toMap())),
                                                expectedSessionEpoch = owner.epoch
                                            ).also { response ->
                                                val authoritativeDisplayId = response.optString("displayId").trim()
                                                require(authoritativeDisplayId.isNotBlank()) { "Order number is unavailable." }
                                            }
                                            PendingCommandKeys.complete(commandKey)
                                            SessionEventGate.requireCurrent(owner.epoch)
                                            ScheduledOrderDraftState.reset()
                                            runCatching { audioFile.delete() }

                                            // New-order wave targeting is server-authoritative.
                                            AppSyncCoordinator.requestOrderRefresh(customId, "LOCAL_CREATE")
                                            response
                                        }

                                        isUploading = false
                                        SessionEventGate.requireCurrent(owner.epoch)
                                        val shownId = createdOrder.getString("displayId")
                                        Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("New order created (ID: $shownId)", "အော်ဒါ အသစ် တင်ပြီးပါပြီ (ID: $shownId)"), Toast.LENGTH_LONG).show()
                                        customerPhone = ""; pickupAddress = ""; dropoffAddress = ""; mapLink = ""; dongPriceStr = ""; isDongOrder = false; hasRecordedAudio = false; serviceFee = 1000
                                        smartDispatchType = SmartDispatchType.GLOBAL
                                        smartDispatchCenter = null
                                        if (onBack != null) onBack()
                                    } catch (e: Exception) {
                                        isUploading = false
                                        Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Error creating order: ${e.message}", "အော်ဒါ တင်ရာတွင် အမှားရှိပါသည်: ${e.message}"), Toast.LENGTH_SHORT).show()
                                    }
                                }
                            } else {
                                Toast.makeText(context, "Phone Number နှင့် အသံဖမ်းယူမှု မဖြစ်မနေ လိုအပ်ပါသည်", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape,
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                        enabled = !isUploading
                    ) {
                        Text(if (isUploading) com.chris.mingalarpar.utils.AppText.t("Creating order...", "Order တင်နေပါသည်...") else com.chris.mingalarpar.utils.AppText.t("Create taxi order", "ကားငှားရန် Order တင်မည်"), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = if (isUploading) Color.White else SecondaryColor)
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
