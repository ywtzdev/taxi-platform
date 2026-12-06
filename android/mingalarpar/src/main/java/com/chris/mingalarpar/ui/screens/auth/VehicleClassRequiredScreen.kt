package com.chris.mingalarpar.ui.screens.auth

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.chris.mingalarpar.repository.ProfileVehicleRepository
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.utils.VehicleChoicePolicy
import kotlinx.coroutines.launch

@Composable
fun VehicleClassRequiredScreen(onCompleted: () -> Unit) {
    BackHandler(enabled = true) { }

    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var selected by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableStateOf(0) }
    var conflict by remember { mutableStateOf(false) }

    LaunchedEffect(reloadKey) {
        loading = true
        errorText = null
        conflict = false
        runCatching { ProfileVehicleRepository.vehicleState() }
            .onSuccess { state ->
                if (!state.promptRequired || (state.locked && state.vehicleClass.isNotBlank() && !state.conflict)) {
                    onCompleted()
                } else {
                    conflict = state.conflict
                    if (state.conflict) {
                        errorText = "Vehicle Class အချက်အလက် မကိုက်ညီပါ။ Admin ဖြင့် data ကို စစ်ဆေးပြီး ပြန်စမ်းပါ။"
                    }
                }
            }
            .onFailure {
                errorText = it.message ?: "Vehicle Class status ဖတ်၍မရပါ။"
            }
        loading = false
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = "Vehicle Class လိုအပ်ပါသည်",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "EV / Fielder / Others တစ်ခုရွေးပြီးမှ App ကို ဆက်သုံးနိုင်ပါမည်။ ရွေးပြီးနောက် Edit Profile တွင် ပြန်ပြောင်းနိုင်ပါသည်။",
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(22.dp))

            if (loading) {
                CircularProgressIndicator()
            } else if (!conflict) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VehicleChoicePolicy.choices.forEach { choice ->
                        Button(
                            onClick = { selected = choice; errorText = null },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (selected == choice) PrimaryColor else MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = if (selected == choice) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        ) {
                            Text(
                                text = VehicleChoicePolicy.label(choice),
                                maxLines = 1,
                                softWrap = false,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
                Button(
                    onClick = {
                        val chosen = VehicleChoicePolicy.normalize(selected)
                        if (chosen == null) {
                            errorText = "EV, Fielder သို့မဟုတ် Others တစ်ခုရွေးပါ။"
                        } else if (!saving) {
                            saving = true
                            errorText = null
                            scope.launch {
                                runCatching { ProfileVehicleRepository.setVehicleClassOnce(chosen) }
                                    .onSuccess { state ->
                                        if (state.locked && state.vehicleClass == chosen && !state.conflict) {
                                            onCompleted()
                                        } else {
                                            errorText = "Vehicle Class အတည်ပြုမှု မပြီးသေးပါ။ ပြန်စမ်းပါ။"
                                        }
                                    }
                                    .onFailure { errorText = it.message ?: "Vehicle Class သိမ်း၍မရပါ။" }
                                saving = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !saving
                ) {
                    Text(if (saving) "သိမ်းနေသည်..." else "ရွေးချယ်မှု သိမ်းမည်")
                }
            }

            errorText?.let { message ->
                Spacer(Modifier.height(14.dp))
                Text(message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                Spacer(Modifier.height(10.dp))
                Button(onClick = { reloadKey += 1 }, enabled = !saving) { Text("ပြန်စမ်းမည်") }
            }
        }
    }
}
