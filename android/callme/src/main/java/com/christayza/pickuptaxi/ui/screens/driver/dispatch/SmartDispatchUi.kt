package com.christayza.pickuptaxi.ui.screens.driver.dispatch

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.christayza.pickuptaxi.feature.locations.GoogleMapsSavedLocationResolver
import com.christayza.pickuptaxi.feature.locations.SavedLocationPickerDialog
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.Marker
import com.google.maps.android.compose.MarkerState
import com.google.maps.android.compose.rememberCameraPositionState
import kotlinx.coroutines.launch
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.ui.platform.LocalConfiguration

enum class SmartDispatchType { GLOBAL, DISTANCE }
enum class SmartDispatchCenterSource { SAVED_LOCATION, GOOGLE_MAPS_LINK, MAP_PIN }

data class SmartDispatchCenter(
    val latitude: Double,
    val longitude: Double,
    val name: String,
    val source: SmartDispatchCenterSource,
    val reference: String = ""
)

@Composable
fun SmartDispatchControls(
    dispatchType: SmartDispatchType,
    onDispatchTypeChange: (SmartDispatchType) -> Unit,
    center: SmartDispatchCenter?,
    onCenterChange: (SmartDispatchCenter?) -> Unit
) {
    var saved by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf(false) }
    var map by remember { mutableStateOf(false) }

    Text("Order ဖြန့်ဝေမည့်ပုံစံ", style = MaterialTheme.typography.titleMedium)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = dispatchType == SmartDispatchType.GLOBAL,
            onClick = { onDispatchTypeChange(SmartDispatchType.GLOBAL); onCenterChange(null) },
            label = { Text("🌐 Global Order") }
        )
        FilterChip(
            selected = dispatchType == SmartDispatchType.DISTANCE,
            onClick = { onDispatchTypeChange(SmartDispatchType.DISTANCE) },
            label = { Text("📍 Distance Order") }
        )
    }

    if (dispatchType == SmartDispatchType.DISTANCE) {
        Spacer(Modifier.height(8.dp))
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(onClick = { saved = true }, modifier = Modifier.fillMaxWidth()) { Text("Saved") }
            OutlinedButton(onClick = { link = true }, modifier = Modifier.fillMaxWidth()) { Text("Google Link") }
            OutlinedButton(onClick = { map = true }, modifier = Modifier.fillMaxWidth()) { Text("Map Pin") }
        }
        center?.let {
            Text("Center: ${it.name.ifBlank { "%.6f, %.6f".format(it.latitude, it.longitude) }}",
                style = MaterialTheme.typography.bodySmall)
        } ?: Text("Distance Order အတွက် Center Location ကိုရွေးပါ။",
            style = MaterialTheme.typography.bodySmall)
    }

    if (saved) {
        SavedLocationPickerDialog(
            title = "Distance Center Saved Location",
            onDismiss = { saved = false },
            onSelect = {
                onCenterChange(SmartDispatchCenter(
                    it.latitude,it.longitude,it.name,
                    SmartDispatchCenterSource.SAVED_LOCATION,it.id
                ))
                saved = false
            }
        )
    }
    if (link) SmartDispatchGoogleLinkDialog(
        onDismiss = { link = false },
        onResolved = { onCenterChange(it); link = false }
    )
    if (map) SmartDispatchMapPinDialog(
        initial = center,
        onDismiss = { map = false },
        onSelected = { onCenterChange(it); map = false }
    )
}

@Composable
private fun SmartDispatchGoogleLinkDialog(
    onDismiss: () -> Unit,
    onResolved: (SmartDispatchCenter) -> Unit
) {
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var value by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Google Maps Link") },
        text = {
            Column {
                OutlinedTextField(
                    value=value,
                    onValueChange={ value=it.take(1200); error="" },
                    label={ Text("Google Maps Link") },
                    singleLine=true
                )
                if (error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            Button(enabled=!busy && value.isNotBlank(), onClick={
                scope.launch {
                    busy=true
                    GoogleMapsSavedLocationResolver.resolve(context,value.trim())
                        .onSuccess {
                            onResolved(SmartDispatchCenter(
                                it.point.latitude,it.point.longitude,it.name,
                                SmartDispatchCenterSource.GOOGLE_MAPS_LINK,
                                it.resolvedUrl.take(1000)
                            ))
                        }
                        .onFailure { error=it.message ?: "Location resolve မရပါ" }
                    busy=false
                }
            }) { Text(if (busy) "Resolving..." else "Use Location") }
        },
        dismissButton={ TextButton(onClick=onDismiss){ Text("Cancel") } }
    )
}

@Composable
private fun SmartDispatchMapPinDialog(
    initial: SmartDispatchCenter?,
    onDismiss: () -> Unit,
    onSelected: (SmartDispatchCenter) -> Unit
) {
    val smartMapConfiguration = LocalConfiguration.current
    val smartMapHeight = when {
        smartMapConfiguration.screenHeightDp < 560 -> 180.dp
        smartMapConfiguration.screenHeightDp < 640 -> 220.dp
        smartMapConfiguration.screenWidthDp < 360 -> 220.dp
        smartMapConfiguration.screenWidthDp < 400 -> 260.dp
        else -> 320.dp
    }

    var point by remember { mutableStateOf(initial?.let { LatLng(it.latitude,it.longitude) }) }
    val camera = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(point ?: LatLng(16.8053,96.1561), if(point==null) 12f else 16f)
    }
    AlertDialog(
        onDismissRequest=onDismiss,
        title={ Text("Map ပေါ်တွင် Center Pin ချပါ") },
        text={
            GoogleMap(
                modifier=Modifier.fillMaxWidth().height(smartMapHeight),
                cameraPositionState=camera,
                onMapClick={ point=it }
            ) {
                point?.let { Marker(state=MarkerState(it),title="Dispatch Center") }
            }
        },
        confirmButton={
            Button(enabled=point!=null,onClick={
                point?.let {
                    onSelected(SmartDispatchCenter(
                        it.latitude,it.longitude,"Pinned Location",
                        SmartDispatchCenterSource.MAP_PIN,""
                    ))
                }
            }) { Text("ဒီနေရာကို အသုံးပြုမည်") }
        },
        dismissButton={ TextButton(onClick=onDismiss){ Text("Cancel") } }
    )
}

object SmartDispatchOfferStore {
    private const val PREFS = "callmetaxi_smart_dispatch_offer_sd1"
    private val _visibilityRevision = MutableStateFlow(0L)
    val visibilityRevision: StateFlow<Long> = _visibilityRevision

    private val sequentialWaves = setOf("D1S", "D2S", "D3S", "D4S")
    private val expiryHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val expiryCallbacks = mutableMapOf<String, Runnable>()

    private fun reviseVisibility() { _visibilityRevision.value = _visibilityRevision.value + 1L }

    @Synchronized
    private fun scheduleExpiry(context: Context, orderId: String, expiry: Long) {
        if (expiry == 0L) {
            expiryCallbacks.remove(orderId)?.let { expiryHandler.removeCallbacks(it) }
            return
        }
        // Keep an already due callback queued when an identical late FCM arrives.
        if (expiry <= com.christayza.pickuptaxi.utils.ServerClock.now()) return
        expiryCallbacks.remove(orderId)?.let { expiryHandler.removeCallbacks(it) }
        val app = context.applicationContext
        val callback = Runnable {
            synchronized(this) {
                expiryCallbacks.remove(orderId)
                if (expiresAt(app, orderId) == expiry) reviseVisibility()
            }
        }
        expiryCallbacks[orderId] = callback
        expiryHandler.postDelayed(callback, expiry - com.christayza.pickuptaxi.utils.ServerClock.now())
    }

    @Synchronized
    fun record(
        context: Context,
        orderId: String,
        dispatchType: String,
        acceptNotBefore: Long,
        isVip: Boolean = false,
        wave: String = "",
        offerExpiresAt: Long = 0L
    ) {
        if (orderId.isBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val normalizedWave = wave.uppercase()
        val oldWave = prefs.getString("${orderId}_wave", "").orEmpty()
        val oldNotBefore = prefs.getLong("${orderId}_not_before", 0L)
        if (normalizedWave in sequentialWaves &&
            (oldWave == "GLOBAL" || (oldWave in sequentialWaves && oldWave > normalizedWave))) return
        // A withdrawn offer stays withdrawn; delayed FCM cannot resurrect this exact turn.
        if (normalizedWave in sequentialWaves && oldWave == normalizedWave && oldNotBefore > 0L &&
            (acceptNotBefore < oldNotBefore || (!prefs.contains("${orderId}_type") && acceptNotBefore == oldNotBefore))) return
        val offeredAt = acceptNotBefore
        val changed = !prefs.contains("${orderId}_type") || oldWave != normalizedWave ||
            oldNotBefore != offeredAt || prefs.getString("${orderId}_type", "") != dispatchType.uppercase() ||
            prefs.getBoolean("${orderId}_vip", false) != isVip
        val audioDone = prefs.getBoolean("${orderId}_audio_done", false)
        val localUnlockAt = prefs.getLong("${orderId}_local_unlock_at", 0L)
        prefs.edit()
            .putString("${orderId}_type", dispatchType.uppercase())
            .putLong("${orderId}_not_before", offeredAt)
            .putLong("${orderId}_expires_at", if (offerExpiresAt > offeredAt) offerExpiresAt else if (normalizedWave in sequentialWaves) offeredAt + 5_000L else 0L)
            .putBoolean("${orderId}_vip", isVip)
            .putString("${orderId}_wave", normalizedWave)
            .putBoolean("${orderId}_audio_done", audioDone)
            .putLong("${orderId}_local_unlock_at", localUnlockAt)
            .apply()
        scheduleExpiry(context, orderId, expiresAt(context, orderId))
        if (changed) reviseVisibility()
    }

    fun isSmart(context: Context, orderId: String): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .contains("${orderId}_type")

    fun wave(context: Context, orderId: String): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("${orderId}_wave", "").orEmpty()

    fun isSequential(context: Context, orderId: String): Boolean = wave(context, orderId) in sequentialWaves

    fun isSequentialWave(wave: String): Boolean = wave.uppercase() in sequentialWaves

    fun expiresAt(context: Context, orderId: String): Long {
        val acceptNotBefore = acceptNotBefore(context, orderId)
        return if (isSequential(context, orderId)) {
            val serverDeadline = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("${orderId}_expires_at", 0L)
            if (serverDeadline > 0L) serverDeadline else if (acceptNotBefore > 0L) acceptNotBefore + 5_000L else 1L
        } else 0L
    }

    // Renew only the new sequential DISTANCE flow; legacy/repeat alert policy stays intact.
    fun alertExpiresAt(context: Context, orderId: String, legacyExpiresAt: Long): Long {
        if (isSequential(context, orderId)) return expiresAt(context, orderId)
        val type = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("${orderId}_type", "").orEmpty()
        return if (type == "DISTANCE" && wave(context, orderId) == "GLOBAL") {
            val offerWindow = if (acceptNotBefore(context, orderId) > 3_000L)
                acceptNotBefore(context, orderId) - 3_000L + 120_000L else 1L
            maxOf(offerWindow, legacyExpiresAt)
        } else legacyExpiresAt
    }

    fun isOffered(context: Context, orderId: String, now: Long = com.christayza.pickuptaxi.utils.ServerClock.now()): Boolean {
        if (!isSmart(context, orderId)) return false
        val expiry = expiresAt(context, orderId)
        val visible = expiry == 0L || now < expiry
        // Restore the deadline callback after a process restart as well as after FCM.
        if (visible && expiry > 0L) scheduleExpiry(context, orderId, expiry)
        return visible
    }

    fun isOfferedForOrder(context: Context, order: com.taxi.core.models.RideOrder,
        now: Long = com.christayza.pickuptaxi.utils.ServerClock.now()): Boolean {
        if (!isOffered(context, order.id, now)) return false
        if (!isSequential(context, order.id)) return true
        return com.christayza.pickuptaxi.utils.SequentialOfferVisibility.matches(
            wave(context, order.id), acceptNotBefore(context, order.id), order.dispatchWave, order.dispatchStartedAt)
    }

    @Synchronized
    private fun revokeSequential(context: Context, orderId: String) {
        if (!isSequential(context, orderId) || !isSmart(context, orderId)) return
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove("${orderId}_type").apply()
        expiryCallbacks.remove(orderId)?.let { expiryHandler.removeCallbacks(it) }
        // Keep wave + timestamp as a tombstone against a late push for this wave.
        reviseVisibility()
    }

    fun acceptNotBefore(context: Context, orderId: String): Long =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong("${orderId}_not_before", 0L)

    fun localUnlockAt(context: Context, orderId: String): Long =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong("${orderId}_local_unlock_at", 0L)

    fun markAudioCompleted(context: Context, orderId: String, now: Long = com.christayza.pickuptaxi.utils.ServerClock.now()) {
        if (!isSmart(context, orderId)) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val type = prefs.getString("${orderId}_type", "").orEmpty().uppercase()
        val vip = prefs.getBoolean("${orderId}_vip", false)
        // The first full play sets the unlock; a replay must not lock the order again.
        if (prefs.getBoolean("${orderId}_audio_done", false)) return
        // GLOBAL VIP: actual full audio completion unlocks immediately.
        // GLOBAL normal + every DISTANCE order: actual full audio completion +3s.
        val extraMs = if (type == "GLOBAL" && vip) 0L else 3_000L
        prefs.edit()
            .putBoolean("${orderId}_audio_done", true)
            .putLong("${orderId}_local_unlock_at", now + extraMs)
            .apply()
        reviseVisibility()
    }

    /** A GLOBAL VIP offer: accept is never locked. */
    fun isVip(context: Context, orderId: String): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getBoolean("${orderId}_vip", false) && prefs.getString("${orderId}_type", "").orEmpty().uppercase() == "GLOBAL"
    }

    fun audioCompleted(context: Context, orderId: String): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("${orderId}_audio_done", false)

    suspend fun refreshFromBackend(context: Context, orderIds: List<String>) {
        val wanted = orderIds.map { it.trim() }.filter { it.isNotBlank() }.distinct().take(100)
        if (wanted.isEmpty()) return

        var lastFailure: Throwable? = null
        repeat(3) { attempt ->
            val outcome = runCatching {
                val payload = JSONObject().put("orderIds", JSONArray(wanted))
                val result = V39BusinessApi.call("DISPATCH_MY_OFFERS", payload)
                val offers = result.optJSONArray("offers") ?: JSONArray()
                val returned = mutableSetOf<String>()
                for (i in 0 until offers.length()) {
                    val offer = offers.optJSONObject(i) ?: continue
                    val orderId = offer.optString("orderId")
                    if (orderId !in wanted) continue
                    returned.add(orderId)
                    record(
                        context = context,
                        orderId = offer.optString("orderId"),
                        dispatchType = offer.optString("dispatchType"),
                        acceptNotBefore = offer.optLong("acceptNotBefore", 0L),
                        isVip = offer.optBoolean("isVip", false),
                        wave = offer.optString("wave"),
                        offerExpiresAt = offer.optLong("offerExpiresAt", 0L)
                    )
                }
                wanted.filterNot { it in returned }.forEach { orderId -> revokeSequential(context, orderId) }
            }
            if (outcome.isSuccess) return
            lastFailure = outcome.exceptionOrNull()
            android.util.Log.w(
                "SmartDispatchOfferStore",
                "DISPATCH_MY_OFFERS recovery attempt ${attempt + 1}/3 failed",
                lastFailure
            )
            if (attempt < 2) kotlinx.coroutines.delay(if (attempt == 0) 500L else 1_000L)
        }
        android.util.Log.e("SmartDispatchOfferStore", "DISPATCH_MY_OFFERS recovery exhausted", lastFailure)
    }
}
