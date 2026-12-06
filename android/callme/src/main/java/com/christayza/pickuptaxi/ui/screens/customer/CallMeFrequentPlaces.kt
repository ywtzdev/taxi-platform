package com.christayza.pickuptaxi.ui.screens.customer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.christayza.pickuptaxi.utils.SessionEventGate

// Confirmed location selections, scoped to signed-in account; not GPS surveillance.
@Composable
internal fun CallMeFrequentPlaces(modifier: Modifier = Modifier, onSelected: (CustomerPlace) -> Unit) {
    val context = LocalContext.current
    val epoch = SessionEventGate.snapshot()?.epoch.orEmpty()
    var open by remember(epoch) { mutableStateOf(false) }
    var places by remember(epoch) { mutableStateOf(emptyList<CustomerPlace>()) }
    TextButton(onClick = { places = CustomerPlaceSearch.frequent(context); open = true }, modifier = modifier, contentPadding = PaddingValues(horizontal = 2.dp, vertical = 8.dp)) {
        Text("သွားနေကျ နေရာများ", style = MaterialTheme.typography.labelSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("သွားနေကျ နေရာများ • Top 5") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                Text("အတည်ပြုရွေးချယ်မှု အများဆုံးနေရာများ", style = MaterialTheme.typography.bodySmall)
                if (places.isEmpty()) Text("နေရာရွေးပြီး အတည်ပြုလိုက်တိုင်း ဒီစာရင်းမှာ မှတ်ထားပေးပါမယ်။", Modifier.padding(vertical = 16.dp))
                places.forEach { place ->
                    Column(Modifier.fillMaxWidth().clickable {
                        if (SessionEventGate.isCurrent(epoch)) { open = false; onSelected(place) }
                    }.padding(vertical = 12.dp)) {
                        Text(place.name, style = MaterialTheme.typography.titleSmall)
                        if (place.subtitle.isNotBlank()) Text(place.subtitle, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("ပိတ်မည်") } }
    )
}
