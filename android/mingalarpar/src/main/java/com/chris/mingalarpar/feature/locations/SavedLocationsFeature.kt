package com.chris.mingalarpar.feature.locations

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.Marker
import com.google.maps.android.compose.MarkerState
import com.google.maps.android.compose.rememberCameraPositionState
import java.text.Collator
import java.util.Locale
import kotlinx.coroutines.launch
import org.json.JSONObject

data class SavedLocation(
    val id: String,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val mapLink: String
)

object SavedLocationRepository {
    private val collator: Collator
        get() = Collator.getInstance(Locale.getDefault()).apply { strength = Collator.PRIMARY }

    suspend fun list(): Result<List<SavedLocation>> = runCatching {
        val result = V39BusinessApi.call("SAVED_LOCATION_SNAPSHOT")
        check(result.optBoolean("complete")) { "Saved location snapshot incomplete" }
        val rows = result.optJSONArray("locations")
        buildList {
            if (rows != null) for (i in 0 until rows.length()) {
                rows.optJSONObject(i)?.let { add(parse(it)) }
            }
        }.sortedWith { a, b -> collator.compare(a.name, b.name) }
    }

    suspend fun create(name: String, point: LatLng): Result<SavedLocation> = runCatching {
        parse(V39BusinessApi.call(
            "SAVED_LOCATION_CREATE",
            JSONObject().put("name", name.trim())
                .put("latitude", point.latitude).put("longitude", point.longitude)
        ))
    }

    suspend fun update(id: String, name: String, point: LatLng): Result<SavedLocation> = runCatching {
        val fresh = list().getOrThrow()
        if (fresh.none { it.id == id }) {
            throw IllegalStateException("Saved Location server မှာ မရှိတော့ပါ။")
        }
        try {
            parse(V39BusinessApi.call(
                "SAVED_LOCATION_UPDATE",
                JSONObject().put("locationId", id).put("name", name.trim())
                    .put("latitude", point.latitude).put("longitude", point.longitude)
            ))
        } catch (t: Throwable) {
            if (isDocumentNotFound(t)) {
                throw IllegalStateException("Saved Location server မှာ မရှိတော့ပါ။", t)
            }
            throw t
        }
    }

    suspend fun delete(id: String): Result<Unit> = runCatching {
        val fresh = list().getOrThrow()
        if (fresh.none { it.id == id }) {
            return@runCatching Unit
        }
        try {
            V39BusinessApi.call("SAVED_LOCATION_DELETE", JSONObject().put("locationId", id))
        } catch (t: Throwable) {
            if (!isDocumentNotFound(t)) throw t
        }
        Unit
    }

    private fun isDocumentNotFound(t: Throwable): Boolean {
        val message = t.message.orEmpty()
        return message.contains("Document with the requested ID", ignoreCase = true) &&
            message.contains("could not be found", ignoreCase = true)
    }
    private fun parse(json: JSONObject) = SavedLocation(
        id = json.optString("id").ifBlank { json.optString("\$id") },
        name = json.optString("name"),
        latitude = json.optDouble("latitude"),
        longitude = json.optDouble("longitude"),
        mapLink = json.optString("mapLink")
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedLocationsScreen(currentRole: String?, onBack: () -> Unit) {
    val role = currentRole.orEmpty().replace(" ", "").replace("_", "").lowercase()
    val allowed = role == "admin" || role == "superadmin" || role == "monitor"
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var locations by remember { mutableStateOf<List<SavedLocation>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf("") }
    var googleMapsLink by remember { mutableStateOf("") }
    var resolvingGoogleMapsLink by remember { mutableStateOf(false) }
    var point by remember { mutableStateOf<LatLng?>(null) }
    val context = LocalContext.current
    var editing by remember { mutableStateOf<SavedLocation?>(null) }
    var deleting by remember { mutableStateOf<SavedLocation?>(null) }
    val camera = rememberCameraPositionState()

    fun reload() {
        scope.launch {
            loading = true
            SavedLocationRepository.list()
                .onSuccess { locations = it; error = null }
                .onFailure { error = it.message ?: "Saved locations load မရပါ" }
            loading = false
        }
    }

    LaunchedEffect(allowed) {
        if (allowed) {
            SavedLocationRepository.list()
                .onSuccess { locations = it; error = null }
                .onFailure { error = it.message ?: "Saved locations load မရပါ" }
        }
        loading = false
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(com.chris.mingalarpar.utils.AppText.t("Saved Locations", "သိမ်းထားသော နေရာများ")) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.Default.ArrowBack, contentDescription = com.chris.mingalarpar.utils.AppText.t("Back", "နောက်သို့"))
                }
            },
            colors = com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors()
        )
    },
        containerColor = com.chris.mingalarpar.ui.theme.BackgroundColor) { padding ->
        if (!allowed) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text("Admin / SuperAdmin / Monitor only")
            }
        } else {
            Column(
                Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(com.chris.mingalarpar.utils.AppText.t("Tap the map to set a pin.", "မြေပုံကိုနှိပ်ပြီး နေရာအမှတ် သတ်မှတ်ပါ။"), style = MaterialTheme.typography.bodySmall)
                GoogleMap(
                    modifier = Modifier.fillMaxWidth().height(230.dp),
                    cameraPositionState = camera,
                    onMapClick = {
                        point = it
                        googleMapsLink = ""
                    }
                ) {
                    point?.let {
                        Marker(state = MarkerState(position = it), title = name.ifBlank { com.chris.mingalarpar.utils.AppText.t("Selected Location", "ရွေးထားသောနေရာ") })
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(128) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(com.chris.mingalarpar.utils.AppText.t("Location Name", "နေရာအမည်")) },
                    singleLine = true,
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape
                )
                OutlinedTextField(
                    value = googleMapsLink,
                    onValueChange = {
                        googleMapsLink = it.take(1200)
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(com.chris.mingalarpar.utils.AppText.t("Google Maps Link (Optional)", "Google Maps လင့်ခ် (ရွေးချယ်နိုင်)")) },
                    placeholder = { Text("https://maps.app.goo.gl/...") },
                    singleLine = true,
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape
                )
                point?.let {
                    Text(
                        "${"%.6f".format(Locale.US, it.latitude)}, ${"%.6f".format(Locale.US, it.longitude)}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !loading && name.isNotBlank() && (
                            googleMapsLink.isNotBlank() ||
                                (name.isNotBlank() && point != null)
                            ),
                        onClick = {
                            val current = editing
                            val linkInput = googleMapsLink.trim()

                            scope.launch {
                                loading = true
                                error = null

                                var selected = point
                                var saveName = name.trim()

                                if (linkInput.isNotBlank()) {
                                    resolvingGoogleMapsLink = true
                                    val resolvedResult =
                                        GoogleMapsSavedLocationResolver.resolve(
                                            context = context,
                                            rawLink = linkInput,
                                            manualNameFallback = saveName
                                        )
                                    resolvingGoogleMapsLink = false

                                    val resolved = resolvedResult.getOrElse { throwable ->
                                        error = throwable.message
                                            ?: "Google Maps Link resolve မရပါ။"
                                        loading = false
                                        return@launch
                                    }

                                    selected = resolved.point
                                    point = resolved.point
                                    try {
                                        camera.animate(
                                            CameraUpdateFactory.newLatLngZoom(
                                                resolved.point,
                                                17f
                                            )
                                        )
                                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                        throw cancelled
                                    } catch (_: Throwable) {
                                        // Saving does not depend on camera animation.
                                    }
                                }

                                val finalPoint = selected
                                if (finalPoint == null) {
                                    error =
                                        "Map မှာနေရာရွေးပါ သို့မဟုတ် Google Maps Link ထည့်ပါ။"
                                    loading = false
                                    return@launch
                                }

                                if (saveName.isBlank()) {
                                    error = "Location Name ထည့်ပါ။"
                                    loading = false
                                    return@launch
                                }

                                val result = if (current == null) {
                                    SavedLocationRepository.create(
                                        saveName,
                                        finalPoint
                                    )
                                } else {
                                    SavedLocationRepository.update(
                                        current.id,
                                        saveName,
                                        finalPoint
                                    )
                                }

                                result.onSuccess {
                                    name = ""
                                    googleMapsLink = ""
                                    point = null
                                    editing = null
                                    error = null
                                    reload()
                                }.onFailure { throwable ->
                                    val message = throwable.message.orEmpty()
                                    if (message.contains("Saved Location server မှာ မရှိတော့ပါ။")) {
                                        editing = null
                                        googleMapsLink = ""
                                        point = null
                                        SavedLocationRepository.list()
                                            .onSuccess { locations = it }
                                        error = message
                                        loading = false
                                    } else {
                                        error = message.ifBlank { "Save မရပါ" }
                                        loading = false
                                    }
                                }
                            }
                        },
                        shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                    ) {
                        Text(
                            when {
                                resolvingGoogleMapsLink -> "Resolving..."
                                editing == null -> "Save Location"
                                else -> "Update Location"
                            }
                        )
                    }
                    if (editing != null) {
                        OutlinedButton(
                            onClick = {
                                editing = null
                                name = ""
                                googleMapsLink = ""
                                point = null
                                error = null
                            },
                            shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                        ) {
                            Text(com.chris.mingalarpar.utils.AppText.t("Cancel", "ဖျက်မည်"))
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                when {
                    loading && locations.isEmpty() ->
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    locations.isEmpty() -> Text("Saved location မရှိသေးပါ။")
                    else -> LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(locations, key = { it.id }) { location ->
                            Card(Modifier.fillMaxWidth(),
    shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
            elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)) {
                                Row(
                                    Modifier.fillMaxWidth().padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.LocationOn, contentDescription = null)
                                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                                        Text(location.name, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            "${"%.6f".format(Locale.US, location.latitude)}, ${"%.6f".format(Locale.US, location.longitude)}",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                    IconButton(onClick = {
                                        editing = location
                                        name = location.name
                                        googleMapsLink = ""
                                        val targetPoint = LatLng(location.latitude, location.longitude)
                                        point = targetPoint
                                        scope.launch {
                                            try {
                                                camera.animate(CameraUpdateFactory.newLatLngZoom(targetPoint, 16f))
                                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                                throw cancelled
                                            } catch (_: Throwable) {}
                                        }
                                    }) { Icon(Icons.Default.Edit, contentDescription = com.chris.mingalarpar.utils.AppText.t("Edit", "ပြင်မည်")) }
                                    IconButton(onClick = { deleting = location }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    deleting?.let { location ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(com.chris.mingalarpar.utils.AppText.t("Delete Location", "နေရာကို ဖျက်မည်")) },
            text = { Text("${location.name} ကိုဖျက်မလား?") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch {
                        loading = true
                        SavedLocationRepository.delete(location.id)
                            .onSuccess { reload() }
                            .onFailure { error = it.message ?: "Delete မရပါ"; loading = false }
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(com.chris.mingalarpar.utils.AppText.t("Cancel", "ဖျက်မည်")) } },
            shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
            containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
        )
    }
}

@Composable
fun SavedLocationPickerDialog(
    title: String,
    onDismiss: () -> Unit,
    onSelect: (SavedLocation) -> Unit
) {
    var locations by remember { mutableStateOf<List<SavedLocation>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    val filteredLocations = remember(locations, searchQuery) {
        val needle = searchQuery.trim()
        if (needle.isBlank()) locations
        else locations.filter { it.name.contains(needle, ignoreCase = true) }
    }

    LaunchedEffect(Unit) {
        SavedLocationRepository.list()
            .onSuccess { locations = it; error = null }
            .onFailure { error = it.message ?: "Saved locations load မရပါ" }
        loading = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it.take(128) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(com.chris.mingalarpar.utils.AppText.t("Search saved locations", "သိမ်းထားသောနေရာ ရှာရန်")) },
                    placeholder = { Text(com.chris.mingalarpar.utils.AppText.t("Myanmar / English", "မြန်မာ / အင်္ဂလိပ်")) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape
                )
                Spacer(Modifier.height(8.dp))
                when {
                    loading -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    error != null -> Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                    locations.isEmpty() -> Text(com.chris.mingalarpar.utils.AppText.t("No saved locations yet.", "သိမ်းထားသောနေရာ မရှိသေးပါ။"))
                    filteredLocations.isEmpty() -> Text(com.chris.mingalarpar.utils.AppText.t("No matching saved location found.", "ရှာသော သိမ်းထားသောနေရာ မတွေ့ပါ။"))
                    else -> LazyColumn(Modifier.fillMaxWidth().height(360.dp)) {
                        items(filteredLocations, key = { it.id }) { location ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onSelect(location) }
                                .padding(vertical = 12.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.LocationOn, contentDescription = null)
                            Text(location.name, Modifier.padding(start = 10.dp))
                        }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(com.chris.mingalarpar.utils.AppText.t("Close", "ပိတ်မည်")) } },
        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
        containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
    )
}
