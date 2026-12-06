package com.chris.mingalarpar.ui.screens.driver.dispatch

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.chris.mingalarpar.feature.locations.GoogleMapsSavedLocationResolver
import com.chris.mingalarpar.feature.locations.SavedLocationPickerDialog
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.Marker
import com.google.maps.android.compose.MarkerState
import com.google.maps.android.compose.rememberCameraPositionState
import kotlinx.coroutines.launch
import com.chris.mingalarpar.core.backend.V39BusinessApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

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

    Text(com.chris.mingalarpar.utils.AppText.t("Dispatch mode", "Order ဖြန့်ဝေမည့်ပုံစံ"), style = MaterialTheme.typography.titleMedium)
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
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { saved = true }, modifier = Modifier.weight(1f),
    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text(com.chris.mingalarpar.utils.AppText.t("Saved", "သိမ်းထားသည်")) }
            OutlinedButton(onClick = { link = true }, modifier = Modifier.weight(1f),
    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text(com.chris.mingalarpar.utils.AppText.t("Google Link", "Google လင့်ခ်")) }
            OutlinedButton(onClick = { map = true }, modifier = Modifier.weight(1f),
    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text(com.chris.mingalarpar.utils.AppText.t("Map Pin", "မြေပုံ ပင်")) }
        }
        center?.let {
            Text(com.chris.mingalarpar.utils.AppText.t("Center: ${it.name.ifBlank { "%.6f, %.6f".format(it.latitude, it.longitude) }}", "ဗဟို: ${it.name.ifBlank { "%.6f, %.6f".format(it.latitude, it.longitude) }}"),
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
        title = { Text(com.chris.mingalarpar.utils.AppText.t("Google Maps Link", "Google Maps လင့်ခ်")) },
        text = {
            Column {
                OutlinedTextField(
                    value=value,
                    onValueChange={ value=it.take(1200); error="" },
                    label={ Text(com.chris.mingalarpar.utils.AppText.t("Google Maps Link", "Google Maps လင့်ခ်")) },
                    singleLine=true,
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape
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
            },
                shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text(if (busy) com.chris.mingalarpar.utils.AppText.t("Resolving...", "ရှာဖွေနေသည်...") else com.chris.mingalarpar.utils.AppText.t("Use Location", "ဤနေရာကို သုံးမည်")) }
        },
        dismissButton={ TextButton(onClick=onDismiss){ Text(com.chris.mingalarpar.utils.AppText.t("Cancel", "ဖျက်မည်")) } },
        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
    )
}

@Composable
private fun SmartDispatchMapPinDialog(
    initial: SmartDispatchCenter?,
    onDismiss: () -> Unit,
    onSelected: (SmartDispatchCenter) -> Unit
) {
    var point by remember { mutableStateOf(initial?.let { LatLng(it.latitude,it.longitude) }) }
    val camera = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(point ?: LatLng(16.8053,96.1561), if(point==null) 12f else 16f)
    }
    AlertDialog(
        onDismissRequest=onDismiss,
        title={ Text(com.chris.mingalarpar.utils.AppText.t("Place the center pin on the map", "မြေပုံ ပေါ်တွင် ဗဟိုပင် ချပါ")) },
        text={
            GoogleMap(
                modifier=Modifier.fillMaxWidth().height(360.dp),
                cameraPositionState=camera,
                onMapClick={ point=it }
            ) {
                point?.let { Marker(state=MarkerState(it),title=com.chris.mingalarpar.utils.AppText.t("Dispatch Center", "အော်ဒါဖြန့်ဝေဗဟိုနေရာ")) }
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
            },
                shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text("ဒီနေရာကို အသုံးပြုမည်") }
        },
        dismissButton={ TextButton(onClick=onDismiss){ Text(com.chris.mingalarpar.utils.AppText.t("Cancel", "ဖျက်မည်")) } },
        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
    )
}

object SmartDispatchOfferStore {
    private const val PREFS = "mingalarpar_smart_dispatch_offer_sd1"
    private val _visibilityRevision = MutableStateFlow(0L)
    val visibilityRevision: StateFlow<Long> = _visibilityRevision

    private fun reviseVisibility() { _visibilityRevision.value = _visibilityRevision.value + 1L }

    @Synchronized
    fun record(
        context: Context,
        orderId: String,
        dispatchType: String,
        acceptNotBefore: Long,
        wave: String = "",
        expiresAt: Long = 0L,
        completedAt: Long = 0L,
        serverNow: Long = 0L
    ) {
        if (orderId.isBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val owner = com.chris.mingalarpar.utils.SessionEventGate.snapshot()?.let { "${it.userId}:${it.phone}" }.orEmpty()
        val sameOwner = wave.uppercase() != "D1S" || prefs.getString("${orderId}_presentation_owner", "") == owner
        val audioDone = sameOwner && prefs.getBoolean("${orderId}_audio_done", false)
        val localUnlockAt = if (sameOwner) prefs.getLong("${orderId}_local_unlock_at", 0L) else 0L
        prefs.edit()
            .putString("${orderId}_presentation_owner", owner)
            .putString("${orderId}_type", dispatchType.uppercase())
            .putLong("${orderId}_not_before", acceptNotBefore)
            .remove("${orderId}_vip")
            .putString("${orderId}_wave", wave.uppercase())
            .putBoolean("${orderId}_audio_done", audioDone)
            .putLong("${orderId}_local_unlock_at", localUnlockAt)
            .apply()
        if (wave.uppercase() == "D1S") {
            com.chris.mingalarpar.core.orders.CustomerOfferWindow.observe(context, orderId, acceptNotBefore, expiresAt, completedAt, serverNow)
            if (audioDone) com.chris.mingalarpar.core.orders.CustomerOfferWindow.completePresentation(context, orderId)
        }
        reviseVisibility()
    }

    fun isSmart(context: Context, orderId: String): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .contains("${orderId}_type")

    fun isOffered(context: Context, orderId: String): Boolean = isSmart(context, orderId) &&
        (wave(context, orderId) != "D1S" || com.chris.mingalarpar.core.orders.CustomerOfferWindow.visible(context, orderId))

    fun revoke(context: Context, orderId: String) {
        if (wave(context, orderId) != "D1S") return
        com.chris.mingalarpar.core.orders.CustomerOfferWindow.revoke(context, orderId)
        reviseVisibility()
    }

    fun wave(context: Context, orderId: String): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("${orderId}_wave", "")
            .orEmpty()
            .uppercase()

    fun acceptNotBefore(context: Context, orderId: String): Long =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong("${orderId}_not_before", 0L)

    fun localUnlockAt(context: Context, orderId: String): Long =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong("${orderId}_local_unlock_at", 0L)

    fun markAudioCompleted(context: Context, orderId: String, now: Long = System.currentTimeMillis()) {
        if (!isSmart(context, orderId)) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean("${orderId}_audio_done", false)) {
            if (wave(context, orderId) == "D1S") com.chris.mingalarpar.core.orders.CustomerOfferWindow.completePresentation(context, orderId)
            return
        }
        // Universal Call Me rule: every order unlocks three seconds after its
        // first actual audio completion. Replays cannot re-lock the order and
        // there is no GLOBAL/VIP exception.
        prefs.edit()
            .putBoolean("${orderId}_audio_done", true)
            .putLong("${orderId}_local_unlock_at", now + 3_000L)
            .apply()
        if (wave(context, orderId) == "D1S") com.chris.mingalarpar.core.orders.CustomerOfferWindow.completePresentation(context, orderId)
        reviseVisibility()
    }

    fun audioCompleted(context: Context, orderId: String): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("${orderId}_audio_done", false)

    suspend fun refreshFromBackend(context: Context, orderIds: List<String>) {
        val wanted = orderIds.map { it.trim() }.filter { it.isNotBlank() }.distinct().take(100)
        if (wanted.isEmpty()) return
        runCatching {
            val payload = JSONObject().put("orderIds", JSONArray(wanted))
            val result = V39BusinessApi.call("DISPATCH_MY_OFFERS", payload)
            val offers = result.optJSONArray("offers") ?: JSONArray()
            val returned = (0 until offers.length()).mapNotNull { offers.optJSONObject(it)?.optString("orderId") }.toSet()
            wanted.filterNot { it in returned }.forEach { revoke(context, it) }
            for (i in 0 until offers.length()) {
                val offer = offers.optJSONObject(i) ?: continue
                record(
                    context = context,
                    orderId = offer.optString("orderId"),
                    dispatchType = offer.optString("dispatchType"),
                    acceptNotBefore = offer.optLong("acceptNotBefore", 0L),
                    wave = offer.optString("wave"),
                    expiresAt = offer.optLong("expiresAt", 0L),
                    completedAt = offer.optLong("customerAudioCompletedAt", 0L),
                    serverNow = offer.optLong("serverNow", 0L)
                )
            }
        }
    }
}
