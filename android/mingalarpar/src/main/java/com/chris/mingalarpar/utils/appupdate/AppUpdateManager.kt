package com.chris.mingalarpar.utils.appupdate

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.chris.mingalarpar.BuildConfig
import com.chris.mingalarpar.utils.AppwriteClient
import io.appwrite.ID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import com.taxi.core.utils.appupdate.AppUpdatePolicy
import com.taxi.core.utils.appupdate.AppUpdateSettings
import com.taxi.core.utils.appupdate.UpdateEvaluation
import com.taxi.core.utils.appupdate.UpdateState

const val TAG_UPDATE = "APP_UPDATE"

class AppUpdateManager(private val context: Context) {

    private val _updateState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val updateState: StateFlow<UpdateState> = _updateState.asStateFlow()

    private val _storeLinkError = MutableStateFlow<String?>(null)
    val storeLinkError: StateFlow<String?> = _storeLinkError.asStateFlow()

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard
    )
    private val publicHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }
    private val prefs: SharedPreferences = context.getSharedPreferences("AppUpdatePrefs", Context.MODE_PRIVATE)
    @Volatile private var downloadId: Long = -1L
    private var downloadJob: Job? = null
    @Volatile private var checkJob: Job? = null
    @Volatile private var lastCheckSucceeded: Boolean = false
    @Volatile private var currentSettings: AppUpdateSettings? = null
    @Volatile private var targetApkFile: File? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val downloadReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val id = intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
            if (id == downloadId) {
                com.taxi.core.core.concurrency.CrashGuard.run("AppUpdate") { handleDownloadCompletion() }
            }
        }
    }

    init {
        registerReceiver()
        restoreCachedMandatoryUpdate()
        registerNetworkReconnectCheck()
        scope.launch {
            runCatching { detectInstallationSuccess() }
            cleanupOldApks(forceAll = false)
            runCatching { resumeActiveDownloads() }
        }
    }

    private fun registerReceiver() {
        runCatching {
            ContextCompat.registerReceiver(
                context,
                downloadReceiver,
                IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }.onFailure {
            Log.w(TAG_UPDATE, "Unable to register download receiver", it)
        }
    }

    private fun registerNetworkReconnectCheck() {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (!lastCheckSucceeded) {
                        checkForUpdates(isManual = true)
                    }
                }
            }
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, callback)
            networkCallback = callback
        }.onFailure {
            Log.w(TAG_UPDATE, "Network reconnect observer unavailable", it)
        }
    }

    private fun loadCachedSettings(): AppUpdateSettings? {
        if (!prefs.getBoolean(KEY_CACHED_ENABLED, false)) return null
        val latestCode = prefs.getInt(KEY_CACHED_LATEST_CODE, 0)
        val minCode = prefs.getInt(KEY_CACHED_MIN_CODE, 0)
        if (latestCode <= 0 && minCode <= 0) return null
        return AppUpdateSettings(
            latestVersionCode = latestCode,
            latestVersionName = prefs.getString(KEY_CACHED_LATEST_NAME, "").orEmpty(),
            minimumSupportedVersionCode = minCode,
            apkUrl = prefs.getString(KEY_CACHED_STORE_URL, "").orEmpty(),
            forceUpdate = prefs.getBoolean(KEY_CACHED_FORCE, true),
            releaseNotes = prefs.getString(KEY_CACHED_NOTES, "").orEmpty(),
            updatesEnabled = true,
            maintenanceMode = false
        )
    }

    private fun persistCachedSettings(settings: AppUpdateSettings) {
        prefs.edit()
            .putBoolean(KEY_CACHED_ENABLED, settings.updatesEnabled)
            .putInt(KEY_CACHED_LATEST_CODE, settings.latestVersionCode)
            .putString(KEY_CACHED_LATEST_NAME, settings.latestVersionName)
            .putInt(KEY_CACHED_MIN_CODE, settings.minimumSupportedVersionCode)
            .putString(KEY_CACHED_STORE_URL, settings.apkUrl)
            .putBoolean(KEY_CACHED_FORCE, settings.forceUpdate)
            .putString(KEY_CACHED_NOTES, settings.releaseNotes)
            .apply()
    }

    private fun clearCachedSettings() {
        prefs.edit()
            .remove(KEY_CACHED_ENABLED)
            .remove(KEY_CACHED_LATEST_CODE)
            .remove(KEY_CACHED_LATEST_NAME)
            .remove(KEY_CACHED_MIN_CODE)
            .remove(KEY_CACHED_STORE_URL)
            .remove(KEY_CACHED_FORCE)
            .remove(KEY_CACHED_NOTES)
            .apply()
    }

    private fun restoreCachedMandatoryUpdate() {
        if (_updateState.value is UpdateState.UpdateSuccess) return
        val cached = loadCachedSettings() ?: return
        val currentVersionCode = getAppVersionCode()
        when (val evaluation = AppUpdatePolicy.evaluate(cached, currentVersionCode)) {
            is UpdateEvaluation.Required -> {
                currentSettings = evaluation.settings
                _updateState.value = UpdateState.UpdateAvailable(evaluation.settings, evaluation.isHardForce)
            }
            else -> clearCachedSettings()
        }
    }

    private fun restoreKnownMandatoryOrIdle() {
        val known = currentSettings ?: loadCachedSettings()
        val currentVersionCode = getAppVersionCode()
        if (known != null) {
            when (val evaluation = AppUpdatePolicy.evaluate(known, currentVersionCode)) {
                is UpdateEvaluation.Required -> {
                    _updateState.value = UpdateState.UpdateAvailable(evaluation.settings, evaluation.isHardForce)
                    return
                }
                is UpdateEvaluation.Maintenance -> {
                    _updateState.value = UpdateState.Maintenance(evaluation.message)
                    return
                }
                UpdateEvaluation.UpToDate -> clearCachedSettings()
            }
        }
        _updateState.value = UpdateState.Idle
    }

    private fun fetchPublicUpdateSettings(targetChannel: String): AppUpdateSettings? {
        val endpoint = AppwriteClient.ENDPOINT.ifBlank { BuildConfig.APPWRITE_ENDPOINT }.trimEnd('/')
        val projectId = AppwriteClient.PROJECT_ID.ifBlank { BuildConfig.APPWRITE_PROJECT_ID }
        val url = "$endpoint/databases/${AppwriteClient.DATABASE_ID}/collections/${AppwriteClient.COL_APP_UPDATE}/documents"
        val request = Request.Builder()
            .url(url)
            .get()
            .header("X-Appwrite-Project", projectId)
            .header("Accept", "application/json")
            .build()
        publicHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("AppUpdateSettings HTTP ${response.code}")
            }
            val body = response.body?.string().orEmpty()
            return AppUpdatePolicy.parseSettingsFromDocumentsJson(body, targetChannel)
        }
    }

    fun checkForUpdates(isManual: Boolean = false, targetChannel: String = "stable") {
        if (_updateState.value is UpdateState.UpdateSuccess) return
        if (checkJob?.isActive == true) return

        val lastCheck = prefs.getLong("lastUpdateCheckMillis", 0L)
        val currentTime = System.currentTimeMillis()
        if (!isManual && lastCheckSucceeded && (currentTime - lastCheck < 10 * 60 * 1000)) return

        if (_updateState.value !is UpdateState.UpdateAvailable && _updateState.value !is UpdateState.Maintenance) {
            _updateState.value = UpdateState.Checking
        }

        checkJob = scope.launch {
            var fetched: AppUpdateSettings? = null
            var succeeded = false
            val retryDelaysMs = longArrayOf(0L, 1_500L, 3_000L)
            for (delayMs in retryDelaysMs) {
                if (delayMs > 0L) delay(delayMs)
                val attempt = runCatching { fetchPublicUpdateSettings(targetChannel) }
                if (attempt.isSuccess) {
                    fetched = attempt.getOrNull()
                    succeeded = true
                    break
                } else {
                    Log.w(TAG_UPDATE, "Update check attempt failed: ${attempt.exceptionOrNull()?.message}")
                }
            }

            if (!succeeded) {
                withContext(Dispatchers.Main) { restoreKnownMandatoryOrIdle() }
                return@launch
            }

            lastCheckSucceeded = true
            prefs.edit().putLong("lastUpdateCheckMillis", System.currentTimeMillis()).apply()

            val settings = fetched
            if (settings == null) {
                clearCachedSettings()
                withContext(Dispatchers.Main) { _updateState.value = UpdateState.Idle }
                return@launch
            }

            currentSettings = settings
            val currentVersionCode = getAppVersionCode()
            val evaluation = AppUpdatePolicy.evaluate(settings, currentVersionCode)

            when (evaluation) {
                is UpdateEvaluation.Required -> persistCachedSettings(evaluation.settings)
                is UpdateEvaluation.UpToDate -> clearCachedSettings()
                is UpdateEvaluation.Maintenance -> Unit
            }

            withContext(Dispatchers.Main) {
                when (evaluation) {
                    is UpdateEvaluation.Maintenance -> {
                        _updateState.value = UpdateState.Maintenance(evaluation.message)
                    }
                    is UpdateEvaluation.Required -> {
                        logUpdateEvent("CHECKED", currentVersionCode, evaluation.settings.latestVersionCode)
                        _updateState.value = UpdateState.UpdateAvailable(evaluation.settings, evaluation.isHardForce)
                    }
                    UpdateEvaluation.UpToDate -> {
                        _storeLinkError.value = null
                        _updateState.value = UpdateState.Idle
                    }
                }
            }
        }
    }

    private fun openPlayStoreOrBrowser(settings: AppUpdateSettings) {
        val attempts = AppUpdatePolicy.buildPlayStoreLaunchAttempts(
            configuredUrl = settings.apkUrl,
            packageName = context.packageName,
            playStoreInstalled = isPlayStoreEnabled()
        )

        val opened = attempts.any { attempt ->
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(attempt.uri)).apply {
                    attempt.targetPackage?.let { setPackage(it) }
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                true
            }.getOrDefault(false)
        }

        if (opened) {
            // Keep UpdateState.UpdateAvailable active if user returns without updating.
            _storeLinkError.value = null
        } else {
            _storeLinkError.value = "Google Play Store update link ကို ဖွင့်၍မရပါ။"
        }
    }

    private fun isPlayStoreEnabled(): Boolean = runCatching {
        context.packageManager.getApplicationInfo(AppUpdatePolicy.GOOGLE_PLAY_STORE_PACKAGE, 0).enabled
    }.getOrDefault(false)

    fun currentAppVersionName(): String = getAppVersionName()

    fun promptDownload(settings: AppUpdateSettings) {
        openPlayStoreOrBrowser(settings)
    }

    fun executeDownload(settings: AppUpdateSettings, wifiOnly: Boolean) {
        if (AppUpdatePolicy.isPlayStoreWebUrl(settings.apkUrl) || settings.apkUrl.trim().startsWith("market://", ignoreCase = true) || settings.apkUrl.isBlank()) {
            openPlayStoreOrBrowser(settings)
            return
        }
        if (_updateState.value is UpdateState.Downloading) return

        _updateState.value = UpdateState.Downloading(0)
        logUpdateEvent("DOWNLOAD_STARTED", getAppVersionCode(), settings.latestVersionCode)

        scope.launch {
            try {
                val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                    ?: error("DownloadManager unavailable")
                val uri = Uri.parse(settings.apkUrl)
                val fileName = "mingalarpar_update_${settings.latestVersionCode}.apk"

                val existingFile = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), fileName)
                if (existingFile.exists()) runCatching { existingFile.delete() }

                val request = DownloadManager.Request(uri).apply {
                    setTitle("Mingalar Par Taxi Update")
                    setDescription("Downloading ${settings.latestVersionName}")
                    setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, fileName)
                    setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                    setAllowedNetworkTypes(if (wifiOnly) DownloadManager.Request.NETWORK_WIFI else DownloadManager.Request.NETWORK_WIFI or DownloadManager.Request.NETWORK_MOBILE)
                }

                downloadId = downloadManager.enqueue(request)
                prefs.edit().putLong("activeDownloadId", downloadId).apply()
                trackDownloadProgress()
            } catch (e: Exception) {
                logUpdateEvent("FAILED", getAppVersionCode(), settings.latestVersionCode)
                withContext(Dispatchers.Main) {
                    _updateState.value = UpdateState.Error("ဒေါင်းလုဒ်မအောင်မြင်ပါ။", settings.forceUpdate)
                }
            }
        }
    }

    private fun resumeActiveDownloads() {
        val activeId = prefs.getLong("activeDownloadId", -1L)
        if (activeId != -1L) {
            val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager ?: return
            val cursor = downloadManager.query(DownloadManager.Query().setFilterById(activeId))

            if (cursor != null && cursor.moveToFirst()) {
                val statusIndex = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                if (statusIndex >= 0) {
                    when (cursor.getInt(statusIndex)) {
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            downloadId = activeId
                            handleDownloadCompletion()
                        }
                        DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED, DownloadManager.STATUS_PENDING -> {
                            downloadId = activeId
                            _updateState.value = UpdateState.Downloading(0)
                            trackDownloadProgress()
                        }
                        else -> prefs.edit().remove("activeDownloadId").apply()
                    }
                }
            } else {
                prefs.edit().remove("activeDownloadId").apply()
            }
            cursor?.close()
        }
    }

    private fun trackDownloadProgress() {
        downloadJob?.cancel()
        downloadJob = scope.launch {
            val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager ?: return@launch
            var isDownloading = true
            var isWaitingForReceiver = false

            while (isDownloading && isActive) {
                val cursor = downloadManager.query(DownloadManager.Query().setFilterById(downloadId))
                if (cursor != null && cursor.moveToFirst()) {
                    val bytesDownloadedIndex = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                    val bytesTotalIndex = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                    val statusIndex = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)

                    if (bytesDownloadedIndex >= 0 && bytesTotalIndex >= 0 && statusIndex >= 0) {
                        val bytesDownloaded = cursor.getInt(bytesDownloadedIndex)
                        val bytesTotal = cursor.getInt(bytesTotalIndex)
                        val status = cursor.getInt(statusIndex)

                        if (status == DownloadManager.STATUS_SUCCESSFUL) {
                            if (!isWaitingForReceiver) {
                                isWaitingForReceiver = true
                                delay(2000)
                                if (_updateState.value !is UpdateState.Preparing) {
                                    isDownloading = false
                                    handleDownloadCompletion()
                                } else {
                                    isDownloading = false
                                }
                            }
                        } else if (status == DownloadManager.STATUS_FAILED) {
                            isDownloading = false
                            withContext(Dispatchers.Main) {
                                prefs.edit().remove("activeDownloadId").apply()
                                _updateState.value = UpdateState.Error("ဒေါင်းလုဒ်မအောင်မြင်ပါ။", currentSettings?.forceUpdate ?: false)
                                downloadId = -1L
                                targetApkFile = null
                                currentSettings = null
                            }
                        } else if (bytesTotal > 0) {
                            val progress = ((bytesDownloaded * 100L) / bytesTotal).toInt()
                            withContext(Dispatchers.Main) {
                                val displayProgress = if (progress >= 100 && status != DownloadManager.STATUS_SUCCESSFUL) 99 else progress
                                if (_updateState.value is UpdateState.Downloading) {
                                    _updateState.value = UpdateState.Downloading(displayProgress)
                                }
                            }
                        }
                    }
                }
                cursor?.close()
                delay(1000)
            }
        }
    }

    private fun handleDownloadCompletion() {
        if (_updateState.value is UpdateState.Preparing) return

        downloadJob?.cancel()
        prefs.edit().remove("activeDownloadId").apply()
        _updateState.value = UpdateState.Preparing

        scope.launch {
            delay(2000)

            if (currentSettings == null) recoverSettingsFromCache()

            val settings = currentSettings
            if (settings == null) {
                withContext(Dispatchers.Main) { _updateState.value = UpdateState.Error("Update data lost. Please check again.", false) }
                return@launch
            }

            logUpdateEvent("DOWNLOAD_COMPLETED", getAppVersionCode(), settings.latestVersionCode)

            val downloadsDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            val primaryFile = File(downloadsDir, "mingalarpar_update_${settings.latestVersionCode}.apk")
            val legacyFile = File(downloadsDir, "pickuptaxi_update_${settings.latestVersionCode}.apk")
            val file = if (primaryFile.exists()) primaryFile else legacyFile
            targetApkFile = file

            if (!file.exists() || file.length() == 0L) {
                withContext(Dispatchers.Main) { _updateState.value = UpdateState.Error("ဖိုင်ရှာမတွေ့ပါ (သို့) ဖိုင်ပျက်စီးနေပါသည်။", settings.forceUpdate) }
                return@launch
            }

            if (settings.apkChecksum.isNotEmpty()) {
                val checksum = calculateSHA256(file)
                if (!checksum.equals(settings.apkChecksum, ignoreCase = true)) {
                    file.delete()
                    withContext(Dispatchers.Main) { _updateState.value = UpdateState.Error("ဖိုင်ပျက်စီးနေပါသည်။ ပြန်ဒေါင်းပါ။", settings.forceUpdate) }
                    return@launch
                }
            }

            val identityError = validateDownloadedApk(
                file,
                settings.latestVersionCode
            )
            if (identityError != null) {
                file.delete()
                withContext(Dispatchers.Main) {
                    _updateState.value = UpdateState.Error(
                        identityError,
                        settings.forceUpdate
                    )
                }
                return@launch
            }

            withContext(Dispatchers.Main) { checkPermissionAndInstall() }
        }
    }

    private suspend fun recoverSettingsFromCache() {
        try {
            currentSettings = loadCachedSettings() ?: fetchPublicUpdateSettings("stable")
        } catch (e: Exception) {
            Log.e(TAG_UPDATE, "Failed to recover settings: ${e.message}")
        }
    }

    fun checkPermissionAndInstall() {
        val settings = currentSettings ?: return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
            }
            _updateState.value = UpdateState.PermissionRequired(intent, settings)
        } else {
            targetApkFile?.let { installApk(it) }
        }
    }

    private fun installApk(file: File) {
        val settings = currentSettings ?: return

        if (settings.latestVersionCode <= getAppVersionCode()) {
            scope.launch { runCatching { file.delete() } }
            _updateState.value = UpdateState.Error("Downgrade မလုပ်နိုင်ပါ။", false)
            return
        }

        try {
            logUpdateEvent("INSTALL_STARTED", getAppVersionCode(), settings.latestVersionCode)
            prefs.edit().putBoolean("awaitingInstallVerification", true).apply()

            val authority = "${context.packageName}.fileprovider"
            val apkUri = FileProvider.getUriForFile(context, authority, file)

            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            context.startActivity(intent)

            val isHardForce = getAppVersionCode() < settings.minimumSupportedVersionCode
            if (!settings.forceUpdate && !isHardForce) {
                scope.launch(Dispatchers.Main) {
                    delay(500)
                    _updateState.value = UpdateState.Idle
                }
            }
        } catch (e: Exception) {
            _updateState.value = UpdateState.Error("Install လုပ်၍မရပါ။", settings.forceUpdate)
            prefs.edit().putBoolean("awaitingInstallVerification", false).apply()
        }
    }

    private fun detectInstallationSuccess() {
        val lastInstalled = prefs.getInt("lastInstalledVersionCode", -1)
        val current = getAppVersionCode()
        val wasAwaitingVerification = prefs.getBoolean("awaitingInstallVerification", false)

        if (lastInstalled != -1 && current > lastInstalled) {
            logUpdateEvent("INSTALL_SUCCESS", lastInstalled, current)
            cleanupOldApks(forceAll = true)

            prefs.edit()
                .remove("activeDownloadId")
                .putInt("lastInstalledVersionCode", current)
                .putBoolean("awaitingInstallVerification", false)
                .apply()

            if (wasAwaitingVerification) {
                _updateState.value = UpdateState.UpdateSuccess(getAppVersionName())
            }
        } else {
            if (lastInstalled == -1 || current != lastInstalled) {
                prefs.edit().putInt("lastInstalledVersionCode", current).apply()
            }
            if (wasAwaitingVerification) {
                prefs.edit().putBoolean("awaitingInstallVerification", false).apply()
            }
        }
    }

    private fun getAppVersionName(): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "Unknown"
        } catch (e: Exception) {
            "Unknown"
        }
    }

    fun cleanupOldApks(forceAll: Boolean = false) {
        scope.launch {
            try {
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.listFiles()?.forEach { file ->
                    val isUpdateApk = (file.name.startsWith("mingalarpar_update") ||
                        file.name.startsWith("pickuptaxi_update")) &&
                        file.name.endsWith(".apk")
                    if (isUpdateApk) {
                        val isOld = (System.currentTimeMillis() - file.lastModified()) > (24 * 60 * 60 * 1000L)
                        if (forceAll || isOld) file.delete()
                    }
                }
            } catch (e: Exception) { }
        }
    }

    private fun logUpdateEvent(status: String, versionFrom: Int, versionTo: Int) {
        scope.launch {
            try {
                val deviceId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
                val appPrefs = context.getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE)
                val userId = appPrefs.getString("USER_ID", "guest")

                AppwriteClient.databases.createDocument(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = "UpdateLogs",
                    documentId = ID.unique(),
                    data = mapOf(
                        "userId" to (userId ?: "guest"),
                        "deviceId" to (deviceId ?: "unknown"),
                        "versionFrom" to versionFrom,
                        "versionTo" to versionTo,
                        "status" to status,
                        "timestamp" to System.currentTimeMillis()
                    )
                )
            } catch (e: Exception) { }
        }
    }

    private fun getAppVersionCode(): Int {
        return try {
            val pInfo: PackageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(pInfo).toInt()
        } catch (e: PackageManager.NameNotFoundException) { 0 }
    }

    @Suppress("DEPRECATION")
    private fun validateDownloadedApk(
        file: File,
        expectedVersionCode: Int
    ): String? {
        return try {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }
            val archive = context.packageManager.getPackageArchiveInfo(
                file.absolutePath,
                flags
            ) ?: return "APK ဖိုင်ကို Android package အဖြစ် ဖတ်၍မရပါ။"

            if (archive.packageName != context.packageName) {
                return "APK package name မကိုက်ညီပါ။ Install မလုပ်ပါ။"
            }
            val archiveVersion = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                archive.longVersionCode.toInt()
            } else {
                archive.versionCode
            }
            if (archiveVersion != expectedVersionCode) {
                return "APK versionCode သည် server metadata နှင့် မကိုက်ညီပါ။"
            }

            val installed = context.packageManager.getPackageInfo(
                context.packageName,
                flags
            )
            val archiveSigners = signerDigests(archive)
            val installedSigners = signerDigests(installed)
            if (
                archiveSigners.isEmpty() ||
                installedSigners.isEmpty() ||
                archiveSigners.intersect(installedSigners).isEmpty()
            ) {
                return "APK signing key မကိုက်ညီပါ။ Install မလုပ်ပါ။"
            }
            null
        } catch (exception: Exception) {
            "APK လုံခြုံရေးစစ်ဆေးမှု မအောင်မြင်ပါ။"
        }
    }

    @Suppress("DEPRECATION")
    private fun signerDigests(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptySet()
            if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners?.toList().orEmpty()
            } else {
                signingInfo.signingCertificateHistory?.toList().orEmpty()
            }
        } else {
            info.signatures?.toList().orEmpty()
        }
        return signatures.map { signature ->
            MessageDigest.getInstance("SHA-256")
                .digest(signature.toByteArray())
                .joinToString("") { byte -> "%02x".format(byte) }
        }.toSet()
    }

    private fun calculateSHA256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (input.read(buffer).also { bytesRead = it } != -1) {
                digest.update(buffer, 0, bytesRead)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun resetState() { _updateState.value = UpdateState.Idle }

    fun unregister() {
        checkJob?.cancel()
        downloadJob?.cancel()
        networkCallback?.let { cb ->
            runCatching {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(cb)
            }
        }
        networkCallback = null
        try { context.unregisterReceiver(downloadReceiver) } catch (e: Exception) { }
    }

    companion object {
        private const val KEY_CACHED_ENABLED = "cachedUpdatesEnabled"
        private const val KEY_CACHED_LATEST_CODE = "cachedLatestVersionCode"
        private const val KEY_CACHED_LATEST_NAME = "cachedLatestVersionName"
        private const val KEY_CACHED_MIN_CODE = "cachedMinVersionCode"
        private const val KEY_CACHED_STORE_URL = "cachedStoreUrl"
        private const val KEY_CACHED_FORCE = "cachedForceUpdate"
        private const val KEY_CACHED_NOTES = "cachedReleaseNotes"
    }
}
