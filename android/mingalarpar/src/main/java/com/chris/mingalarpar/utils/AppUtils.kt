package com.chris.mingalarpar.utils

import android.Manifest
import android.content.Context
import android.content.Intent
import com.chris.mingalarpar.R
import com.taxi.core.core.security.protectOnLockScreen
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.LocationManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import java.io.ByteArrayOutputStream
import android.util.Base64
import androidx.core.content.ContextCompat
import com.chris.mingalarpar.services.AppRunningService
import com.taxi.core.models.AppSettings
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import android.util.Log
import java.util.*
import kotlin.math.*
import java.security.MessageDigest
import android.location.Location
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

object LocationTracker {
    private val _currentLocation = MutableStateFlow<Location?>(null)
    val currentLocation: StateFlow<Location?> = _currentLocation.asStateFlow()

    // UI may stay conflated; active Meter receives every queued Fused fix.
    private val _meterLocationEvents = Channel<Location>(Channel.UNLIMITED)
    val meterLocationEvents: Flow<Location> = _meterLocationEvents.receiveAsFlow()

    fun emitMeterLocation(location: Location) {
        val accepted = _meterLocationEvents.trySend(Location(location))
        if (accepted.isFailure) android.util.Log.e("LOCATION_FLOW", "MINGALARPAR_METER_EVENT_ENQUEUE_FAILED")
    }

    fun clearPendingMeterLocations() {
        while (_meterLocationEvents.tryReceive().isSuccess) { }
    }

    @Volatile private var tripCapturePaused: Boolean = false
    fun pauseTripCapture() { tripCapturePaused = true }
    fun resumeTripCapture() { tripCapturePaused = false }
    fun isTripCapturePaused(): Boolean = tripCapturePaused

    fun drainPendingMeterLocations(): List<Location> {
        val drained = mutableListOf<Location>()
        while (true) {
            val next = _meterLocationEvents.tryReceive().getOrNull() ?: break
            drained.add(next)
        }
        return drained
    }
    fun updateLocation(location: Location) {
        val lastLoc = _currentLocation.value
        if (lastLoc == null) {
            _currentLocation.value = location
            return
        }

        val distance = lastLoc.distanceTo(location)
        val bearingChange = Math.abs(lastLoc.bearing - location.bearing)
        val accuracyImproved = location.hasAccuracy() &&
            (!lastLoc.hasAccuracy() || location.accuracy + 20f < lastLoc.accuracy)
        val newerFix = location.time > 0L && lastLoc.time > 0L &&
            location.time - lastLoc.time >= 120_000L

        if (distance > 3.0f || bearingChange > 5.0f || accuracyImproved || newerFix) {
            _currentLocation.value = location
        }
    }

    fun resetLocation() {
        _currentLocation.value = null
    }
}

fun startAppRunningServiceSafely(context: Context) {
    AppRunningService.requestStart(context)
}

fun stopAppRunningServiceSafely(context: Context) {
    AppRunningService.requestStop(context)
}

fun checkGpsEnabled(context: Context): Boolean {
    val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
    return runCatching {
        locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
            locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }.getOrDefault(false)
}

fun isNightTime(settings: AppSettings): Boolean {
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val start = settings.nightStartTime
    val end = settings.nightEndTime
    return if (start < end) hour in start until end else hour >= start || hour < end
}

fun calculateDistance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6371.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2) * sin(dLat / 2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
    return r * (2 * atan2(sqrt(a), sqrt(1 - a)))
}

fun decodeBase64ToBitmap(base64Str: String): Bitmap? = try { val decodedBytes = Base64.decode(base64Str, Base64.DEFAULT); BitmapFactory.decodeByteArray(decodedBytes, 0, decodedBytes.size) } catch (e: Exception) { null }

fun createCarBitmap(state: Int = 0): BitmapDescriptor? {
    val scale = 0.8f
    val width = (70 * scale).toInt()
    val height = (140 * scale).toInt()
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    canvas.scale(scale, scale)

    val paint = android.graphics.Paint().apply { isAntiAlias = true }

    // 0=free/yellow, 1=tracking/green, 2=explicit offline/red, 3=idle15m+/gray.
    paint.color = when (state) {
        1 -> android.graphics.Color.parseColor("#4CAF50") // Green - driving
        2 -> android.graphics.Color.parseColor("#F44336") // Red - explicit Offline only
        3 -> android.graphics.Color.parseColor("#9E9E9E") // Gray - idle 15m+
        else -> android.graphics.Color.parseColor("#FFC107") // Yellow - free/normal
    }
    canvas.drawRoundRect(android.graphics.RectF(10f, 10f, 60f, 130f), 15f, 15f, paint)

    paint.color = android.graphics.Color.parseColor("#424242")
    canvas.drawRoundRect(android.graphics.RectF(15f, 40f, 55f, 100f), 8f, 8f, paint)

    paint.color = android.graphics.Color.parseColor("#111111")
    canvas.drawRect(18f, 45f, 52f, 55f, paint)
    canvas.drawRect(18f, 85f, 52f, 95f, paint)

    paint.color = android.graphics.Color.WHITE
    canvas.drawRect(25f, 65f, 45f, 75f, paint)

    paint.color = android.graphics.Color.BLACK
    paint.textSize = 9f
    paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
    paint.textAlign = android.graphics.Paint.Align.CENTER
    canvas.drawText("TAXI", 35f, 73f, paint)

    // If Google Play services cannot initialize, keep the map alive with its
    // default/null marker instead of terminating the entire application.
    return runCatching { BitmapDescriptorFactory.fromBitmap(bitmap) }
        .onFailure { exception ->
            Log.e("MapMarker", "Taxi marker creation skipped because Maps SDK is unavailable", exception)
        }
        .getOrNull()
}

fun playNotificationSound(context: Context, isChat: Boolean = false) {
    runCatching {
        val soundRes = if (isChat) R.raw.message_sound else R.raw.noti_sound
        AppAudioRegistry.playRaw(context, soundRes)
    }
}

fun triggerSystemNotificationAndWakeLock(context: Context, title: String, message: String) {
    try {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
        val channelId = "pickup_channel_id"
        if (notificationManager != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = android.app.NotificationChannel(channelId, "Mingalar Par Alerts", android.app.NotificationManager.IMPORTANCE_HIGH)
                notificationManager.createNotificationChannel(channel)
            }
            val builder = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(message)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .protectOnLockScreen(context, channelId, R.mipmap.ic_launcher)
                .setAutoCancel(true)
            if (
                Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                notificationManager.notify(System.currentTimeMillis().toInt(), builder.build())
            }
        }

        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val isScreenInteractive = pm.isInteractive

        if (!isScreenInteractive) {
            val wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "MingalarParTaxi::OrderProcessingWakeLock"
            )
            wakeLock.acquire(15000)
        }
    } catch (e: Exception) {}
}

fun cleanAddressDisplay(address: String): String {
    if (address.isBlank() || address == "ရှာဖွေနေဆဲ...") return "အမည်မသိနေရာ"
    if (address.matches(Regex("^[+-]?\\d+(\\.\\d+)?\\s*,\\s*[+-]?\\d+(\\.\\d+)?$"))) return "အမည်မသိနေရာ"
    return address
}

fun openDialerApp(context: Context, phone: String) {
    // Customer-contact callers keep their existing server authorization gate.
    // ACTION_DIAL opens the phone app; it never places a call automatically.
    val number = phone.trim()
    val launch: () -> Unit = {
        if (number.isBlank()) {
            android.util.Log.w("MPPhoneProof", "dialer=empty_phone")
            android.widget.Toast.makeText(context, AppText.t("Customer phone number is unavailable.", "ခရီးသည် ဖုန်းနံပါတ် မရှိပါ။"), android.widget.Toast.LENGTH_LONG).show()
        } else {
            try {
                val intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))
                // The coordinator may provide Application/ContextWrapper rather than Activity.
                if (context !is android.app.Activity) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                android.util.Log.i("MPPhoneProof", "dialer=opened")
            } catch (_: android.content.ActivityNotFoundException) {
                android.util.Log.w("MPPhoneProof", "dialer=no_handler")
                android.widget.Toast.makeText(context, AppText.t("No phone app is available. Check your default Phone app.", "ဖုန်းခေါ်ရန် App မတွေ့ပါ။ Default Phone App ကို စစ်ပေးပါ။"), android.widget.Toast.LENGTH_LONG).show()
            } catch (_: SecurityException) {
                android.util.Log.w("MPPhoneProof", "dialer=security_blocked")
                android.widget.Toast.makeText(context, AppText.t("Android blocked opening the Phone app. Check the Phone app settings.", "Android က Phone App ဖွင့်ခြင်းကို တားထားပါသည်။ Phone App settings ကို စစ်ပေးပါ။"), android.widget.Toast.LENGTH_LONG).show()
            } catch (_: Exception) {
                android.util.Log.w("MPPhoneProof", "dialer=launch_failed")
                android.widget.Toast.makeText(context, AppText.t("The Phone app could not be opened. Please try again.", "Phone App ကို ဖွင့်မရပါ။ ပြန်လည်ကြိုးစားပေးပါ။"), android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
        launch()
    } else {
        android.os.Handler(android.os.Looper.getMainLooper()).post { launch() }
    }
}

@Volatile
private var isAlarmTriggered = false
var activeAlarmPlayer: MediaPlayer? = null

@Synchronized
fun playAlarmSoundAndVibrate(context: Context) {
    if (isAlarmTriggered) return
    isAlarmTriggered = true

    try {
        activeAlarmPlayer?.release()
        activeAlarmPlayer = null

        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? android.os.VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
        }

        if (vibrator != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(android.os.VibrationEffect.createOneShot(1500, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(1500)
            }
        }

        activeAlarmPlayer = MediaPlayer.create(context.applicationContext, R.raw.alarm_sound)?.apply {
            isLooping = true
            setOnErrorListener { mp, _, _ ->
                runCatching { mp.release() }
                if (activeAlarmPlayer === mp) {
                    activeAlarmPlayer = null
                    isAlarmTriggered = false
                }
                true
            }
            start()
        }
    } catch (e: Exception) {
        com.taxi.core.core.logging.AppLog.w("AppUtils", "Handled exception: " + e.javaClass.simpleName, e)
    }
}

@Synchronized
fun stopAlarmSound() {
    try {
        activeAlarmPlayer?.let {
            if (it.isPlaying) it.stop()
            it.release()
        }
    } catch (e: Exception) {
        com.taxi.core.core.logging.AppLog.w("AppUtils", "Handled exception: " + e.javaClass.simpleName, e)
    } finally {
        activeAlarmPlayer = null
        isAlarmTriggered = false
    }
}

fun hashPasscode(passcode: String): String {
    return try {
        val cleanPasscode = passcode.trim()
        val digest = MessageDigest.getInstance("SHA-256")
        val hashBytes = digest.digest(cleanPasscode.toByteArray(Charsets.UTF_8))
        val hexString = StringBuilder()
        for (byte in hashBytes) {
            val hex = Integer.toHexString(0xff and byte.toInt())
            if (hex.length == 1) hexString.append('0')
            hexString.append(hex)
        }
        hexString.toString()
    } catch (e: Exception) {
        passcode.trim()
    }
}

fun compressImageForProfile(bitmap: Bitmap): String {
    val scaledBitmap = Bitmap.createScaledBitmap(bitmap, 200, 200, true)
    val outputStream = ByteArrayOutputStream()
    scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 30, outputStream)
    return Base64.encodeToString(outputStream.toByteArray(), Base64.DEFAULT)
}

