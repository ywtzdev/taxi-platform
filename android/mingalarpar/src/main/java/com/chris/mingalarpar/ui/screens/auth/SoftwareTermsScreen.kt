package com.chris.mingalarpar.ui.screens.auth

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.taxi.core.feature.content.GuideTermsRepository
import com.taxi.core.feature.content.GuideContentSection
import com.taxi.core.feature.content.PublishedGuideContent
import com.chris.mingalarpar.utils.SessionEventGate
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.ui.theme.MPBrand

private val softwareTerms = listOf(
    "ခရီးစဉ်တိုင်းတွင် လေအေးပေးစက် (AC) ဖွင့်ပေးရမည်။",
    "KPay (သို့မဟုတ်) WavePay ဖြင့် ငွေပေးချေမှုကို လက်ခံနိုင်ရမည်။",
    "ကားအတွင်းခန်းကို သန့်ရှင်းသပ်ရပ်စွာ ထားရှိရမည်။",
    "သတ်မှတ်ထားသော နှုန်းထားအတိုင်း မောင်းနှင်ပေးရမည်။ (စက်သုံးဆီဈေးနှုန်းအပေါ် မူတည်၍ ပြောင်းလဲနိုင်သည်။)",
    "ခရီးစဉ်တိုင်းအတွက် အတိုဆုံးလမ်းကြောင်းကို ရွေးချယ်မောင်းနှင်ရမည်။",
    "မိမိတင်ထားသည့် အော်ဒါအတွက် မိမိကိုယ်တိုင် တာဝန်ယူရမည်။",
    "အငြင်းပွားဖွယ်ရာတစ်စုံတစ်ရာ ဖြစ်ပေါ်လာပါက တာဝန်ရှိသူများ၏ ဆုံးဖြတ်ချက်သာလျှင် အတည်ဖြစ်သည်။"
)

@Composable
fun SoftwareTermsScreen(
    requireAcceptance: Boolean,
    onAccept: () -> Unit = {},
    onDecline: () -> Unit = {},
    canEdit: Boolean = true,
    onBack: () -> Unit
) {
    val scrollState = rememberScrollState()
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val role = context.getSharedPreferences("MingalarParTaxiPrefs", android.content.Context.MODE_PRIVATE)
        .getString("USER_ROLE", "").orEmpty().replace("_", "").replace(" ", "").lowercase()
    val allowEdit = canEdit && !requireAcceptance && SessionEventGate.isActive() && role in setOf("admin", "superadmin")
    var published by remember { mutableStateOf<PublishedGuideContent?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf("") }
    var refreshKey by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var saveError by remember { mutableStateOf("") }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        // The first ON_RESUME arrives as soon as the observer is added; the initial load already runs, so a
        // refresh then would cancel it halfway (see the load below). Only later resumes refresh.
        var firstResumeSeen = false
        val observer = LifecycleEventObserver { _, event ->
            if (event != Lifecycle.Event.ON_RESUME) return@LifecycleEventObserver
            if (!firstResumeSeen) { firstResumeSeen = true; return@LifecycleEventObserver }
            if (!editing && !saving) refreshKey++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(refreshKey) {
        loading = true
        loadError = ""
        val result = GuideTermsRepository.loadPublished()
        // A load replaced by a newer refresh comes back as a failure (its cancellation); it must not write its
        // error over the newer result — that left "Accept" disabled until the user pressed Refresh.
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        result.onSuccess { published = it.terms; loadError = "" }
            .onFailure { loadError = "စည်းကမ်းချက်များ နောက်ဆုံးပြင်ဆင်မှု မရရှိပါ။ ထပ်စမ်းပါ။" }
        loading = false
    }
    // MINGALARPAR_TERMS_REACHED_END_V2: on some phones the list stopped a few pixels short of the exact
    // bottom (or the bottom moved after layout), so "Accept" never enabled. The end now counts within
    // 48 dp, and once reached it stays reached for this terms version.
    val endSlackPx = with(androidx.compose.ui.platform.LocalDensity.current) { 48.dp.roundToPx() }
    var reachedEnd by remember { mutableStateOf(false) }
    LaunchedEffect(published?.version) {
        scrollState.scrollTo(0)
        reachedEnd = false
        androidx.compose.runtime.snapshotFlow {
            scrollState.maxValue != Int.MAX_VALUE && scrollState.value >= scrollState.maxValue - endSlackPx
        }.collect { atEnd -> if (atEnd) reachedEnd = true }
    }
    val visibleTerms = published?.content?.let(TermsTextPolicy::paragraphs) ?: softwareTerms

    val canAccept = published != null && !loading && loadError.isBlank() && reachedEnd

    BackHandler { if (editing && !saving) editing = false else if (!saving) { if (requireAcceptance) onDecline() else onBack() } }
    if (editing) {
        AlertDialog(
            onDismissRequest = { if (!saving) editing = false },
            title = { Text("စည်းကမ်းချက်များ ပြင်ဆင် / ထပ်ထည့်ရန်") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("စည်းကမ်းချက် တစ်ခုနှင့်တစ်ခုကြား စာကြောင်းအလွတ်တစ်ကြောင်း ခြားပါ။")
                    OutlinedTextField(value = draft, onValueChange = { if (it.length <= GuideTermsRepository.MAX_CONTENT_CHARS) draft = it },
                        enabled = !saving, modifier = Modifier.fillMaxWidth().height(320.dp), label = { Text("စည်းကမ်းချက်များ") })
                    if (saveError.isNotBlank()) Text(saveError, color = MPBrand.Danger)
                    if (saving) CircularProgressIndicator()
                }
            },
            confirmButton = { TextButton(enabled = !saving && draft.isNotBlank() && published != null,
                onClick = {
                    val version = published?.version ?: return@TextButton
                    saving = true
                    saveError = ""
                    scope.launch {
                        GuideTermsRepository.update(GuideContentSection.Terms, draft, version)
                            .onSuccess { published = it; editing = false; loadError = "" }
                            .onFailure { saveError = it.message.orEmpty().ifBlank { "သိမ်းဆည်း၍ မရပါ။" } }
                        saving = false
                    }
                }) { Text("သိမ်းမည်") } },
            dismissButton = { TextButton(enabled = !saving, onClick = { editing = false }) { Text("ပယ်ဖျက်မည်") } }
        )
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MPBrand.Background
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.linearGradient(
                            colors = listOf(MPBrand.Navy, MPBrand.RedDark, MPBrand.Red)
                        )
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { if (requireAcceptance) onDecline() else onBack() }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "နောက်သို့",
                            tint = Color.White
                        )
                    }
                    Text(
                        text = "စည်းကမ်းချက်များ",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                Text(
                    text = "ဆော့ဖ်ဝဲ အသုံးပြုသူများအတွက်\nစည်းကမ်းချက်များ",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    color = MPBrand.Gold,
                    fontSize = 24.sp,
                    lineHeight = 35.sp,
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp, vertical = 18.dp)
                    .then(
                        if (requireAcceptance) Modifier
                        else Modifier.navigationBarsPadding()
                    ),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = if (requireAcceptance) {
                        "Mingalar Par Taxi တွင် ယာဉ်မောင်းအဖြစ် စာရင်းမသွင်းမီ အောက်ပါစည်းကမ်းချက်များကို သေချာစွာ ဖတ်ရှုပါ။"
                    } else {
                        "Mingalar Par Taxi ဆော့ဖ်ဝဲ အသုံးပြုသူများ လိုက်နာရမည့် စည်းကမ်းချက်များ"
                    },
                    color = MPBrand.Navy,
                    fontSize = 16.sp,
                    lineHeight = 25.sp,
                    fontWeight = FontWeight.Bold
                )

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    IconButton(onClick = { refreshKey++ }, enabled = !loading && !saving) { Icon(Icons.Default.Refresh, "ပြန်ဖတ်မည်") }
                    if (allowEdit) {
                        IconButton(enabled = published != null && !loading && !saving, onClick = {
                            draft = published?.content.orEmpty(); saveError = ""; editing = true
                        }) { Icon(Icons.Default.Edit, "ပြင်မည်") }
                        IconButton(enabled = published != null && !loading && !saving, onClick = {
                            draft = published?.content.orEmpty().trimEnd() + "\n\n"; saveError = ""; editing = true
                        }) { Icon(Icons.Default.Add, "ထပ်ထည့်မည်") }
                    }
                }
                if (loading) CircularProgressIndicator()
                if (loadError.isNotBlank()) Text(loadError, color = MPBrand.Danger)
                visibleTerms.forEachIndexed { index, term ->
                    TermCard(number = index + 1, text = term)
                }

                if (requireAcceptance) {
                    Text(
                        text = "အောက်ပါ “လက်ခံပြီး ဆက်သွားမည်” ခလုတ်ကို နှိပ်ခြင်းဖြင့် အထက်ပါ စည်းကမ်းချက်များကို ဖတ်ရှု၊ နားလည်ပြီး လိုက်နာရန် သဘောတူပါသည်။",
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                        color = MPBrand.Muted,
                        fontSize = 14.sp,
                        lineHeight = 23.sp,
                        textAlign = TextAlign.Center
                    )
                }
                Spacer(Modifier.height(4.dp))
            }

            if (requireAcceptance) {
                HorizontalDivider(color = MPBrand.Divider)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MPBrand.Surface)
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (loadError.isNotBlank()) {
                        // The error used to show only at the top of the list, out of sight at the bottom.
                        Text(
                            text = loadError,
                            modifier = Modifier.fillMaxWidth(),
                            color = MPBrand.Danger,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center
                        )
                        OutlinedButton(
                            onClick = { refreshKey++ },
                            enabled = !loading,
                            modifier = Modifier.fillMaxWidth(),
                            shape = MPBrand.ButtonShape
                        ) { Text("ပြန်ဖတ်မည်") }
                    } else if (loading) {
                        Text(
                            text = "စည်းကမ်းချက်များ ဖတ်နေပါသည်…",
                            modifier = Modifier.fillMaxWidth(),
                            color = MPBrand.Muted,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center
                        )
                    } else if (!canAccept) {
                        Text(
                            text = "စည်းကမ်းချက်များအား အောက်ဆုံးအထိ ဖတ်ရှုပြီးမှ ဆက်သွားနိုင်ပါမည်။",
                            modifier = Modifier.fillMaxWidth(),
                            color = MPBrand.Muted,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                    Button(
                        onClick = onAccept,
                        enabled = canAccept,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(MPBrand.MainButtonHeight),
                        shape = MPBrand.ButtonShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MPBrand.Gold,
                            contentColor = MPBrand.Navy,
                            disabledContainerColor = MPBrand.Divider,
                            disabledContentColor = MPBrand.Muted
                        )
                    ) {
                        Text("လက်ခံပြီး ဆက်သွားမည်", fontWeight = FontWeight.ExtraBold)
                    }
                    OutlinedButton(
                        onClick = onDecline,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(MPBrand.MainButtonHeight),
                        shape = MPBrand.ButtonShape,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MPBrand.Danger)
                    ) {
                        Text("လက်မခံပါ", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun TermCard(number: Int, text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MPBrand.Surface, MPBrand.CardShape)
            .border(1.dp, MPBrand.Divider, MPBrand.CardShape)
            .padding(14.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .background(MPBrand.Red, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = number.toString(),
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.ExtraBold
            )
        }
        Spacer(Modifier.size(12.dp))
        Text(
            text = text,
            modifier = Modifier.weight(1f),
            color = MPBrand.Navy,
            fontSize = 16.sp,
            lineHeight = 26.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}
