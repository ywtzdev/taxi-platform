package com.taxi.core.utils.appupdate

import android.content.Intent

data class AppUpdateSettings(
    val latestVersionCode: Int = 0,
    val latestVersionName: String = "",
    val minimumSupportedVersionCode: Int = 0,
    val apkUrl: String = "",
    val forceUpdate: Boolean = false,
    val releaseNotes: String = "",
    val apkFileSize: String = "",
    val apkChecksum: String = "",
    val updatesEnabled: Boolean = true,
    val maintenanceMode: Boolean = false,
    val updateChannel: String = "stable"
)

sealed class UpdateState {
    object Idle : UpdateState()
    object Checking : UpdateState()
    data class Maintenance(val message: String) : UpdateState()
    data class NetworkPrompt(val settings: AppUpdateSettings) : UpdateState()
    data class UpdateAvailable(val settings: AppUpdateSettings, val isHardForce: Boolean) : UpdateState()
    data class Downloading(val progress: Int) : UpdateState()
    object Preparing : UpdateState()
    data class PermissionRequired(val intent: Intent, val settings: AppUpdateSettings) : UpdateState()
    data class Error(val message: String, val isForceUpdate: Boolean = false) : UpdateState()
    data class UpdateSuccess(val version: String) : UpdateState()
}