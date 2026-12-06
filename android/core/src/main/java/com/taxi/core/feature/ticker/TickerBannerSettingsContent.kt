package com.taxi.core.feature.ticker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.core.concurrency.rememberGuardedCoroutineScope
import kotlinx.coroutines.launch

/** Result of saving from the Admin Ticker Settings screen (unit-testable on JVM). */
sealed class TickerSaveOutcome {
    data class Saved(val state: TickerBannerState, val statusMessage: String) : TickerSaveOutcome()
    data class ConflictReloaded(val latestState: TickerBannerState, val statusMessage: String) : TickerSaveOutcome()
    data class ValidationError(val message: String) : TickerSaveOutcome()
    data class Failure(val message: String) : TickerSaveOutcome()
}

/**
 * Pure suspend helper for Admin Save + 409 conflict reload so both apps share identical logic
 * and can verify 409 conflict handling directly in JVM unit tests.
 */
object TickerBannerAdminSaveHelper {
    suspend fun saveWithConflictReload(
        enabled: Boolean,
        rawText: String,
        expectedVersion: Long,
        saveRemote: suspend (enabled: Boolean, text: String, expectedVersion: Long) -> TickerBannerState,
        reloadRemote: suspend () -> TickerBannerState
    ): TickerSaveOutcome {
        val validationError = TickerBannerPolicy.validateForSave(enabled, rawText)
        if (validationError != null) {
            return TickerSaveOutcome.ValidationError(validationError)
        }
        val normalized = TickerBannerPolicy.normalizeForSubmit(rawText)
        return try {
            val updated = saveRemote(enabled, normalized, expectedVersion)
            val status = if (updated.enabled) {
                "Ticker စာတန်း ဖွင့်ပြီး သိမ်းဆည်းပြီးပါပြီ (v${updated.version})"
            } else {
                "Ticker စာတန်း ပိတ်ပြီး သိမ်းဆည်းပြီးပါပြီ (v${updated.version})"
            }
            TickerSaveOutcome.Saved(updated, status)
        } catch (error: Throwable) {
            if (TickerBannerPolicy.isVersionConflict(error)) {
                val reloaded = runCatching { reloadRemote() }.getOrNull()
                    ?: TickerBannerState(enabled = enabled, text = normalized, version = expectedVersion)
                TickerSaveOutcome.ConflictReloaded(
                    latestState = reloaded,
                    statusMessage = TickerBannerPolicy.CONFLICT_MESSAGE
                )
            } else {
                TickerSaveOutcome.Failure(
                    error.message?.takeIf { it.isNotBlank() } ?: "သိမ်းဆည်း၍မရပါ။ ပြန်လည်ကြိုးစားပါ။"
                )
            }
        }
    }
}

/**
 * Shared Admin / SuperAdmin "Ticker စာတန်း" settings screen content used by both apps.
 * Only Admin and SuperAdmin roles may view/edit. Uses the exact same `:core` [TickerBanner]
 * composable for live preview.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TickerBannerSettingsScreenContent(
    currentRole: String?,
    initialState: TickerBannerState,
    onRefresh: suspend () -> TickerBannerState,
    onSave: suspend (enabled: Boolean, text: String, expectedVersion: Long) -> TickerBannerState,
    onBack: () -> Unit,
    bannerContainerColor: Color,
    bannerContentColor: Color,
    bannerAccentColor: Color,
    screenContainerColor: Color = MaterialTheme.colorScheme.background,
    topBarColors: TopAppBarColors = TopAppBarDefaults.topAppBarColors(),
    topBarTitleColor: Color = Color.Unspecified,
    navigationIcon: @Composable () -> Unit,
    saveButtonContainerColor: Color = MaterialTheme.colorScheme.primary,
    saveButtonContentColor: Color = MaterialTheme.colorScheme.onPrimary
) {
    val allowed = TickerBannerPolicy.canEditTicker(currentRole)
    val scope = rememberGuardedCoroutineScope()

    var enabled by remember { mutableStateOf(initialState.enabled) }
    var text by remember { mutableStateOf(initialState.text) }
    var loadedVersion by remember { mutableLongStateOf(initialState.version) }
    var updatedBy by remember { mutableStateOf(initialState.updatedBy) }
    var updatedAt by remember { mutableStateOf(initialState.updatedAt) }

    var loading by remember { mutableStateOf(allowed) }
    var saving by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf("") }
    var isErrorMessage by remember { mutableStateOf(false) }

    fun applyLoaded(state: TickerBannerState) {
        enabled = state.enabled
        text = state.text
        loadedVersion = state.version
        updatedBy = state.updatedBy
        updatedAt = state.updatedAt
    }

    LaunchedEffect(allowed) {
        if (!allowed) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        runCatching { onRefresh() }
            .onSuccess { applyLoaded(it) }
            .onFailure {
                statusMessage = "နောက်ဆုံးအခြေအနေ ဖတ်မရပါ (Cache ပြသထားသည်)"
                isErrorMessage = true
            }
        loading = false
    }

    Scaffold(
        containerColor = screenContainerColor,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Ticker စာတန်း",
                        fontWeight = FontWeight.Bold,
                        color = topBarTitleColor
                    )
                },
                navigationIcon = navigationIcon,
                colors = topBarColors
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (!allowed) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                ) {
                    Text(
                        text = "Admin / SuperAdmin များသာ Ticker စာတန်း ပြင်ဆင်နိုင်ပါသည်။",
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(16.dp),
                        fontWeight = FontWeight.SemiBold
                    )
                }
                return@Column
            }

            if (loading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
                return@Column
            }

            // Live preview card using the exact same :core TickerBanner composable.
            Text(
                text = "အစမ်းကြည့်ရန် (Live Preview)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            val previewNormalized = TickerBannerPolicy.normalizeForSubmit(text)
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (enabled && previewNormalized.isNotBlank()) {
                        TickerBanner(
                            text = previewNormalized,
                            modifier = Modifier.clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
                            containerColor = bannerContainerColor,
                            contentColor = bannerContentColor,
                            accentColor = bannerAccentColor,
                            applyStatusBarPadding = false
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(34.dp)
                                .padding(horizontal = 12.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Text(
                                text = if (!enabled) {
                                    "ပိတ်ထားသည် — App ထိပ်တွင် မပြသပါ"
                                } else {
                                    "စာသားထည့်လိုက်ပါက ဤနေရာတွင် အစမ်းပြသမည်"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // On / Off switch
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Ticker စာတန်း ဖွင့် / ပိတ်", fontWeight = FontWeight.Bold)
                        Text(
                            text = if (enabled) {
                                "ON — App မျက်နှာပြင်တိုင်း၏ အပေါ်ဆုံးတွင် ပြသမည် (Login မဝင်သေးသူများပါ မြင်ရမည်)"
                            } else {
                                "OFF — Ticker စာတန်း မပြသပါ"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = {
                            enabled = it
                            statusMessage = ""
                        }
                    )
                }
            }

            // Single-line text input with live Unicode code-point counter
            val codePointCount = TickerBannerPolicy.codePointLength(text)
            OutlinedTextField(
                value = text,
                onValueChange = { incoming ->
                    text = TickerBannerPolicy.sanitizeSingleLineInput(incoming)
                    statusMessage = ""
                },
                label = { Text("Ticker စာသား (တစ်ကြောင်းတည်း)") },
                placeholder = { Text("ဥပမာ - ဒီနေ့ည Update လုပ်ရန်ရှိပါသည်") },
                singleLine = true,
                maxLines = 1,
                supportingText = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("အများဆုံး စာလုံး ${TickerBannerPolicy.MAX_CODE_POINTS}")
                        Text(
                            text = "$codePointCount / ${TickerBannerPolicy.MAX_CODE_POINTS}",
                            fontWeight = FontWeight.SemiBold,
                            color = if (codePointCount >= TickerBannerPolicy.MAX_CODE_POINTS) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            // Last updated metadata (who + when + version)
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "နောက်ဆုံး ပြင်ဆင်မှု မှတ်တမ်း",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "ပြင်ဆင်သူ: ${updatedBy.ifBlank { "-" }}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = "အချိန်: ${TickerBannerPolicy.formatUpdatedAtDisplay(updatedAt)}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = "Version: v$loadedVersion",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (statusMessage.isNotBlank()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isErrorMessage) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        }
                    )
                ) {
                    Text(
                        text = statusMessage,
                        color = if (isErrorMessage) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    enabled = !saving,
                    onClick = {
                        scope.launch {
                            saving = true
                            statusMessage = ""
                            runCatching { onRefresh() }
                                .onSuccess {
                                    applyLoaded(it)
                                    statusMessage = "နောက်ဆုံးအခြေအနေ ပြန်ဖတ်ပြီးပါပြီ (v${it.version})"
                                    isErrorMessage = false
                                }
                                .onFailure {
                                    statusMessage = it.message ?: "ပြန်ဖတ်၍မရပါ။"
                                    isErrorMessage = true
                                }
                            saving = false
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("ပြန်စစ်မည်")
                }

                Button(
                    enabled = !saving,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = saveButtonContainerColor,
                        contentColor = saveButtonContentColor
                    ),
                    onClick = {
                        scope.launch {
                            saving = true
                            statusMessage = ""
                            val outcome = TickerBannerAdminSaveHelper.saveWithConflictReload(
                                enabled = enabled,
                                rawText = text,
                                expectedVersion = loadedVersion,
                                saveRemote = onSave,
                                reloadRemote = onRefresh
                            )
                            when (outcome) {
                                is TickerSaveOutcome.Saved -> {
                                    applyLoaded(outcome.state)
                                    statusMessage = outcome.statusMessage
                                    isErrorMessage = false
                                }
                                is TickerSaveOutcome.ConflictReloaded -> {
                                    applyLoaded(outcome.latestState)
                                    statusMessage = outcome.statusMessage
                                    isErrorMessage = true
                                }
                                is TickerSaveOutcome.ValidationError -> {
                                    statusMessage = outcome.message
                                    isErrorMessage = true
                                }
                                is TickerSaveOutcome.Failure -> {
                                    statusMessage = outcome.message
                                    isErrorMessage = true
                                }
                            }
                            saving = false
                        }
                    },
                    modifier = Modifier.weight(1.4f)
                ) {
                    if (saving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = saveButtonContentColor
                        )
                    } else {
                        Text("သိမ်းမည် (Save)", fontWeight = FontWeight.Bold)
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}
